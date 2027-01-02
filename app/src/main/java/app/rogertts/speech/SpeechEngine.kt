package app.rogertts.speech

import android.content.Context
import android.os.SystemClock
import app.rogertts.device.DeviceProfile
import app.rogertts.device.DiagLog
import app.rogertts.device.Npu
import app.rogertts.model.ModelFile
import app.rogertts.model.ModelStore
import app.rogertts.util.AppException
import app.rogertts.util.ErrorCode
import app.rogertts.voice.Language
import app.rogertts.voice.TtsVoice
import app.rogertts.voice.Prefs
import app.rogertts.voice.ResolvedTune
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.ArrayDeque
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The loaded ZONOS3-Mini model: open it, speak with it, close it. The part that thinks
 * runs on the CPU, the part that turns it into sound on the [Npu] where there is one.
 *
 * The model speaks one passage at a time, and this class owns that fact instead of trusting
 * its callers: [beginUtterance] takes the engine for a system reading, [beginPreview] for the
 * settings page's audition, and the two can never overlap. Every use of the native handle is
 * taken under [useLock], which the release path also takes, so the ~1.1 GB can no longer be
 * freed from under a passage that is still speaking.
 *
 * The idle release lives here too, so every way of speaking — framework, preview, and anything
 * added later — gives the memory back the same way, and on a background thread: unmapping the
 * model used to run on the main thread.
 */
@Singleton
class SpeechEngine @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val models: ModelStore,
    private val npu: Npu,
    private val prefs: Prefs,
) {
    /** Set while one voice owns the engine: a system reading or a preview, never both. */
    private val session = Semaphore(1, true)

    /** Held around every use of the native model, and by the release that frees it. */
    private val useLock = ReentrantLock()

    /** Guards [ownerToken] and [ownerKind]; short sections only. */
    private val gate = Any()
    private var ownerToken: Any? = null
    private var ownerKind = Owner.NONE

    /**
     * Runs the idle release. Freeing the model unmaps about a gigabyte, so it must not happen
     * on the main thread (which is where the old idle timer was posted).
     */
    private val scheduler = ScheduledThreadPoolExecutor(1) { runnable ->
        Thread(runnable, "tts-idle-release").apply { isDaemon = true }
    }.apply {
        setKeepAliveTime(IDLE_THREAD_KEEP_ALIVE_S, TimeUnit.SECONDS)
        allowCoreThreadTimeOut(true)
    }
    private var idleTask: ScheduledFuture<*>? = null

    @Volatile private var handle = 0L
    private var askedNpu = false

    /** What this utterance has cost so far; published once, in [flushStats]. */
    private var pendingBackboneMs = 0.0
    private var pendingCodecMs = 0.0
    private var pendingNpu = false
    private var pendingPieces = 0

    /** Where the last passage's time went: the backbone steps on the CPU, the codec on the NPU or CPU. */
    data class Timing(val backboneMs: Double, val codecMs: Double, val npu: Boolean)

    // ── who speaks, and when ─────────────────────────────────────────────────

    /**
     * A system request takes the engine for the whole utterance. A preview playing on the
     * speaker is stopped first: the reading must not wait out a sample sentence, and the
     * framework wants its synthesis thread back.
     */
    fun beginUtterance(token: Any) {
        cancelPreview()
        session.acquire()
        begin(token, Owner.SERVICE)
    }

    /**
     * Takes the engine for one audition in the settings page. False when a reading already
     * holds it: better to say the sample could not be played than to speak over the caller.
     */
    fun beginPreview(token: Any, timeoutMs: Long = PREVIEW_WAIT_MS): Boolean {
        if (!session.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS)) return false
        begin(token, Owner.PREVIEW)
        return true
    }

    /**
     * Gives the engine back and arms the idle release. Called by every caller that has
     * finished speaking, a preview included: a preview used to leave the model resident.
     */
    fun endUtterance() {
        synchronized(gate) {
            ownerToken = null
            ownerKind = Owner.NONE
        }
        session.release()
        val keep = runCatching { prefs.keepModel }.getOrDefault(false)
        if (keep) cancelIdleRelease() else scheduleIdleRelease()
    }

    private fun begin(token: Any, kind: Owner) {
        synchronized(gate) {
            ownerToken = token
            ownerKind = kind
        }
        cancelIdleRelease()
    }

    // ── speaking ─────────────────────────────────────────────────────────────

    /**
     * True when finished, false when cancelled. Throws when the user has to be told something.
     * [tune] is the voice's resolved overrides for this request (sampler, CFG, silence, loudness
     * and reference/embedding mode); a continuation ([lead] == [Lead.NONE]) keeps its join at
     * zero frames — only a passage opening gets the voice's lead-silence setting.
     */
    fun synthesize(
        text: String,
        voice: TtsVoice,
        language: Language,
        seed: Long,
        lead: Lead,
        tune: ResolvedTune,
        sink: PcmSink,
    ): Boolean {
        useLock.lock()
        try {
            val h = openLocked()
            val leadFrames = if (lead == Lead.NONE) 0 else tune.leadFrames
            val status = NativeTts.synthesize(
                h, text, voice.embedding.path,
                if (tune.useReference) voice.codes!!.path else "",
                language.code, seed, maxFrames(text), leadFrames, tune.cfgScale,
                tune.temperature, tune.topK, tune.topP, tune.minP, tune.repPenalty,
                tune.repWindow, tune.repCodebooks, tune.greedy, tune.tailFrames,
                tune.loudnessLufs, tune.fmaxHz, sink,
            )
            runCatching {
                // One native call for what this piece cost. The dashboard numbers are published
                // once per utterance in flushStats(), not once per piece.
                val s = NativeTts.lastStats(h)
                pendingBackboneMs += s.getOrElse(0) { 0.0 }
                pendingCodecMs += s.getOrElse(1) { 0.0 }
                pendingNpu = s.getOrElse(2) { 0.0 } != 0.0
                pendingPieces++
            }
            return when (status) {
                NativeTts.STATUS_OK -> true
                NativeTts.STATUS_CANCELLED -> false
                else -> throw AppException(ErrorCode.TTS_FAILED, "status $status")
            }
        } finally {
            useLock.unlock()
        }
    }

    /**
     * Publishes what the utterance cost: one prefs write and one native-log drain per passage
     * instead of one per piece (a twenty-piece paragraph wrote prefs twenty times, and each
     * `apply()` queues the whole prefs file behind the last one).
     */
    fun flushStats() {
        val timing: Timing?
        useLock.lock()
        try {
            timing = if (pendingPieces > 0) Timing(pendingBackboneMs, pendingCodecMs, pendingNpu) else null
            pendingBackboneMs = 0.0
            pendingCodecMs = 0.0
            pendingNpu = false
            pendingPieces = 0
        } finally {
            useLock.unlock()
        }
        runCatching {
            NativeTts.takeNativeLog().forEach { DiagLog.add("native: $it") }
        }
        if (timing != null) {
            recordTiming(timing)
            save(context, timing)
        }
    }

    /**
     * Stops the passage [token] owns, and only that one: a system request ending must not cut
     * a preview short, nor a preview stop a reading. The framework's `onStop` arrives without
     * saying which request it means, so the caller passes the token of the request it owns.
     */
    fun cancel(token: Any? = null) {
        if (token == null) return
        synchronized(gate) { if (ownerToken !== token) return }
        synchronized(stateLock) {
            val h = handle
            if (h != 0L) NativeTts.cancel(h)
        }
    }

    /** Stops a preview that is playing on the speaker, if one is. */
    fun cancelPreview() {
        val token = synchronized(gate) { if (ownerKind == Owner.PREVIEW) ownerToken else null }
        cancel(token)
    }

    // ── the model's life ─────────────────────────────────────────────────────

    /** Gives back the ~1.1 GB the model holds. The next [synthesize] opens it again. */
    fun release() = releaseWhenFree()

    /** The same, off the caller's thread: `onDestroy` must not wait for a gigabyte to unmap. */
    fun releaseAsync() {
        runCatching { scheduler.execute { releaseWhenFree() } }
    }

    /**
     * The system is short of memory. [TrimPolicy] decides whether this level costs us the model;
     * the free goes through [releaseAsync], so it waits for the passage that is speaking (via
     * [session]) instead of cutting it, and never unmaps on the main thread. The preference is
     * only read, never changed: the next [synthesize] opens the model again.
     */
    fun onTrimMemory(level: Int) {
        val keep = runCatching { prefs.keepModel }.getOrDefault(false)
        if (!TrimPolicy.shouldRelease(level, keep)) return
        DiagLog.w(TAG, "trim level=%d keep=%b -> release", level, keep)
        releaseAsync()
    }

    private fun releaseWhenFree() {
        // Wait for whoever is speaking: a preview may still be playing, and the framework may
        // still be in the middle of a passage.
        session.acquire()
        try {
            useLock.lock()
            try {
                releaseLocked()
            } finally {
                useLock.unlock()
            }
        } finally {
            session.release()
        }
    }

    private fun releaseLocked() {
        val h: Long
        synchronized(stateLock) {
            h = handle
            handle = 0L
            if (activeHandle == h) activeHandle = 0L
        }
        // Outside the monitor on purpose: freeing the model takes tens of milliseconds, while
        // npuBusyMs() is sampled from the settings page and must only wait for the swap.
        if (h != 0L) NativeTts.free(h)
    }

    private fun openLocked(): Long {
        val wanted = npu.wanted()
        if (handle != 0L && wanted == askedNpu) return handle
        releaseLocked()
        if (!DeviceProfile.supportsLocalModels) throw AppException(ErrorCode.ENGINE_UNSUPPORTED)
        val backbone = models.path(ModelFile.BACKBONE) ?: throw AppException(ErrorCode.MODEL_MISSING)
        val codec = models.path(ModelFile.CODEC) ?: throw AppException(ErrorCode.MODEL_MISSING)
        val threads = DeviceProfile.inferenceThreads
        val started = SystemClock.elapsedRealtime()
        val h = NativeTts.init(backbone.path, codec.path, threads, wanted)
        if (h == 0L) throw AppException(ErrorCode.TTS_FAILED, "init failed")
        // Warning level: some phones (MIUI) drop an app's info logs.
        DiagLog.w(TAG, "opened in ${SystemClock.elapsedRealtime() - started} ms, $threads threads")
        askedNpu = wanted
        npu.opened(wanted, NativeTts.onNpu(h))
        synchronized(stateLock) {
            handle = h
            activeHandle = h
        }
        return h
    }

    // ── idle release ─────────────────────────────────────────────────────────

    private fun scheduleIdleRelease() {
        synchronized(gate) {
            idleTask?.cancel(false)
            idleTask = scheduler.schedule({ releaseIfIdle() }, IDLE_RELEASE_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun cancelIdleRelease() {
        synchronized(gate) {
            idleTask?.cancel(false)
            idleTask = null
        }
    }

    private fun releaseIfIdle() {
        // Take the engine before touching it, the same way release() does: a request or a
        // preview that started just after the timer fired holds the permit, and freeing the
        // model under it is the very race this class exists to prevent (P1). No re-arm when
        // the permit is taken: whoever holds it arms the timer again when it ends.
        if (session.tryAcquire()) {
            try {
                useLock.lock()
                try {
                    releaseLocked()
                } finally {
                    useLock.unlock()
                }
            } finally {
                session.release()
            }
        }
        synchronized(gate) { idleTask = null }
    }

    private enum class Owner { NONE, SERVICE, PREVIEW }

    companion object {
        private const val TAG = "SpeechEngine"

        /** How long the model stays loaded after the last passage, unless `keepModel` is on. */
        private const val IDLE_RELEASE_MS = 60_000L
        private const val IDLE_THREAD_KEEP_ALIVE_S = 30L
        /** How long an audition waits for a reading to let go of the engine. */
        private const val PREVIEW_WAIT_MS = 1_500L

        /** The last completed synthesis (any instance), for the settings dashboard. */
        @Volatile
        var lastTiming: Timing? = null
            private set

        /** The last 12 completed syntheses, oldest first, for the pixel chart. */
        @Volatile
        var timingHistory: List<Timing> = emptyList()
            private set

        /** Handle of the currently open model, 0 when none; read by the live utilization sampler. */
        @Volatile
        private var activeHandle = 0L

        /**
         * Guards [activeHandle] and every change of the instance's handle. The sampler reads
         * it from the settings page while the engine may be releasing, so the read and the
         * JNI call that follows it have to exclude the release.
         */
        private val stateLock = Any()

        /** The last twelve timings, newest last; a ring, so pushing one allocates nothing. */
        private val history = ArrayDeque<Timing>()
        private const val HISTORY_SIZE = 12

        /** Cumulative milliseconds the codec spent on the NPU; 0 when no model is open. */
        fun npuBusyMs(): Double {
            synchronized(stateLock) {
                val h = activeHandle
                if (h == 0L) return 0.0
                return runCatching { NativeTts.npuBusyMs(h) }.getOrDefault(0.0)
            }
        }

        internal fun recordTiming(timing: Timing) {
            lastTiming = timing
            synchronized(history) {
                history.addLast(timing)
                while (history.size > HISTORY_SIZE) history.removeFirst()
                timingHistory = history.toList()
            }
        }

        private const val PREFS = "diag"
        private const val KEY_BACKBONE = "lastBackboneMs"
        private const val KEY_CODEC = "lastCodecMs"
        private const val KEY_NPU = "lastNpu"
        private const val KEY_AT = "lastAt"

        /** Saves the last timing so the dashboard still shows it after the process restarts. */
        internal fun save(context: Context, timing: Timing) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putLong(KEY_BACKBONE, (timing.backboneMs * 1000).toLong())
                .putLong(KEY_CODEC, (timing.codecMs * 1000).toLong())
                .putBoolean(KEY_NPU, timing.npu)
                .putLong(KEY_AT, System.currentTimeMillis())
                .apply()
        }

        /** [Timing] and the wall-clock time it happened, or null before the first synthesis. */
        fun savedTiming(context: Context): Pair<Timing, Long>? {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val at = p.getLong(KEY_AT, 0L)
            if (at == 0L) return null
            return Timing(
                p.getLong(KEY_BACKBONE, 0L) / 1000.0,
                p.getLong(KEY_CODEC, 0L) / 1000.0,
                p.getBoolean(KEY_NPU, false),
            ) to at
        }
    }
}
