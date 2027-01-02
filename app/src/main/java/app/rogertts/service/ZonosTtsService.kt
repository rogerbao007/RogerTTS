package app.rogertts.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.media.AudioFormat
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.os.PowerManager
import android.graphics.drawable.Icon
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import android.util.Log
import app.rogertts.MainActivity
import app.rogertts.R
import app.rogertts.device.Npu
import app.rogertts.speech.Lead
import app.rogertts.speech.NativeTts
import app.rogertts.speech.SpeechEngine
import app.rogertts.speech.cleanForTts
import app.rogertts.speech.scriptSegments
import app.rogertts.speech.seedOf
import app.rogertts.speech.speechPieces
import app.rogertts.util.AppException
import app.rogertts.voice.Language
import app.rogertts.voice.Prefs
import app.rogertts.voice.ResolvedTune
import app.rogertts.voice.Speed
import app.rogertts.voice.resolve
import app.rogertts.voice.VoiceStore
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import kotlin.random.Random
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/**
 * The app as a system text-to-speech engine: any app that asks Android to read something
 * aloud ends up here, and ZONOS3-Mini speaks it on the phone, offline.
 *
 * One request is one utterance. Its text is cleaned, cut into pieces at clause breaks,
 * synthesized piece by piece and streamed back through [SynthesisCallback] as 16-bit
 * mono PCM at [NativeTts.SAMPLE_RATE]. Speed comes from two places, as in MultiTTS: the
 * caller's `speechRate` times the user's own setting (percent of the model's speed),
 * applied by time-stretching the PCM with Sonic so the voice keeps its pitch.
 */
@AndroidEntryPoint
class ZonosTtsService : TextToSpeechService() {

    @Inject lateinit var engine: SpeechEngine
    @Inject lateinit var prefs: Prefs
    @Inject lateinit var voices: VoiceStore
    @Inject lateinit var npu: Npu

    private val main = Handler(Looper.getMainLooper())

    /** Guards [activeToken]: the request that owns the engine is set and cleared under it. */
    private val gate = Any()

    /** Set to stop the utterance in progress; replaced for each request. */
    @Volatile private var cancelled: AtomicBoolean? = null
    @Volatile private var loadedLanguage: Language? = null
    /** Identifies the request that currently owns the engine; null when none is active. */
    @Volatile private var activeToken: Any? = null
    /** [ISO3 language, ISO3 country, variant] as the framework contract requires. */
    @Volatile private var languageTriple: Array<String> = arrayOf("zho", "CHN", "")

    /** Wake lock held for the service's lifetime when "prevent system sleep" is on. */
    private var holdWake: PowerManager.WakeLock? = null
    private var foreground = false
    /** Built once: creating them per request is a binder round trip for nothing. */
    private var openAppIntent: PendingIntent? = null
    private var stopActionIntent: PendingIntent? = null
    private var channelReady = false

    override fun onCreate() {
        super.onCreate()
        // No voice lookup here: on some phones the voice list is not loaded yet, and reading it
        // for a log line made service creation wait on the voice store (see onGetVoices).
        app.rogertts.device.DiagLog.w(TAG, "engine created, npu=${npu.state()}")
        if (prefs.keepAwake) holdWake = acquireWakeLock(HOLD_WAKE_MS)
        if (prefs.keepAliveNotification) startForegroundKeepAlive(null)
    }

    override fun onDestroy() {
        releaseWakeLock(holdWake)
        holdWake = null
        if (foreground) {
            foreground = false
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        }
        main.removeCallbacksAndMessages(null)
        cancelled?.set(true)
        synchronized(gate) { activeToken }?.let { engine.cancel(it) }
        // Freeing the model unmaps ~1.1 GB: never on the main thread, which is where this runs.
        engine.releaseAsync()
        super.onDestroy()
    }

    // ── what the framework asks about languages and voices ───────────────────

    override fun onGetLanguage(): Array<String> = languageTriple.copyOf()

    override fun onIsLanguageAvailable(lang: String, country: String, variant: String): Int {
        val language = Language.fromTag(lang.lowercase())
        if (language == null) {
            app.rogertts.device.DiagLog.w(TAG, "language $lang-$country unsupported")
            return TextToSpeech.LANG_NOT_SUPPORTED
        }
        val exact = (language == Language.ZH && country.uppercase() in setOf("CN", "CHN")) ||
            (language == Language.EN && country.uppercase() in setOf("US", "USA", "GB", "GBR"))
        val result = if (exact) TextToSpeech.LANG_COUNTRY_AVAILABLE else TextToSpeech.LANG_AVAILABLE
        app.rogertts.device.DiagLog.w(TAG, "language $lang-$country-$variant -> $result")
        return result
    }

    override fun onLoadLanguage(lang: String, country: String, variant: String): Int {
        val result = onIsLanguageAvailable(lang, country, variant)
        if (result < 0) return result
        loadedLanguage = Language.fromTag(lang.lowercase())
        languageTriple = tripleOf(lang, country)
        return result
    }

    private fun tripleOf(lang: String, country: String): Array<String> {
        val l = lang.lowercase()
        val c = country.uppercase()
        val iso3Lang = when {
            l.startsWith("zh") || l == "zho" || l == "chi" -> "zho"
            l.startsWith("en") || l == "eng" -> "eng"
            else -> l
        }
        val iso3Country = when (c) {
            "CN", "CHN" -> "CHN"
            "TW", "TWN" -> "TWN"
            "HK", "HKG" -> "HKG"
            "US", "USA" -> "USA"
            "GB", "GBR" -> "GBR"
            "" -> if (iso3Lang == "zho") "CHN" else "USA"
            else -> c
        }
        return arrayOf(iso3Lang, iso3Country, "")
    }

    override fun onGetVoices(): List<Voice> {
        val all = voices.voices
        app.rogertts.device.DiagLog.w(TAG, "getVoices ${all.size}")
        val notSetLocale = if (loadedLanguage == Language.EN) Locale.US else Locale.SIMPLIFIED_CHINESE
        val out = mutableListOf(
            Voice(NOT_SET, notSetLocale, Voice.QUALITY_HIGH, Voice.LATENCY_NORMAL, false, emptySet()),
        )
        for (v in all) {
            val features = buildSet {
                add(v.label)
                add(if (v.gender == 1) "Male" else "Female")
                if (v.desc.isNotBlank()) add(v.desc)
            }
            out += Voice(v.id, Locale.forLanguageTag(v.locale), Voice.QUALITY_HIGH, Voice.LATENCY_NORMAL, false, features)
        }
        return out
    }

    override fun onIsValidVoiceName(voiceName: String): Int =
        if (voiceName == NOT_SET || voices.find(voiceName) != null) TextToSpeech.SUCCESS else TextToSpeech.ERROR

    override fun onLoadVoice(voiceName: String): Int = onIsValidVoiceName(voiceName)

    override fun onGetDefaultVoiceNameFor(language: String, country: String, variant: String): String {
        app.rogertts.device.DiagLog.w(TAG, "defaultVoiceFor $language-$country")
        // Modern clients call setLanguage() as isLanguageAvailable -> getDefaultVoiceNameFor ->
        // loadVoice -> getVoices and read the NOT_SET voice's locale back to fill the request's
        // language. So remember the language asked for here; onGetVoices uses it.
        val lang = Language.fromTag(language.lowercase())
        if (lang != null) {
            loadedLanguage = lang
            languageTriple = tripleOf(language, country)
        }
        return NOT_SET
    }

    // ── speaking ─────────────────────────────────────────────────────────────

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        app.rogertts.device.DiagLog.w(TAG, "onSynthesizeText lang=${request.language}-${request.country} voice=${request.voiceName} rate=${request.speechRate} text=${request.charSequenceText?.length}")
        val raw = request.charSequenceText?.toString().orEmpty()
        val lang = request.language.orEmpty()
        val country = request.country.orEmpty()
        val variant = request.variant.orEmpty()
        if (onIsLanguageAvailable(lang, country, variant) < 0) {
            app.rogertts.device.DiagLog.w(TAG, "language $lang-$country unsupported")
            callback.error(TextToSpeech.ERROR_SYNTHESIS)
            return
        }
        val text = cleanForTts(raw, stripEmoji = prefs.stripEmoji, dropBrackets = prefs.dropBrackets)
        val language = Language.fromTag(lang.lowercase()) ?: loadedLanguage ?: Language.ZH
        val voice = request.voiceName?.let { voices.find(it) } ?: voices.default(language, prefs.defaultVoice(language))
        if (voice == null) {
            app.rogertts.device.DiagLog.w(TAG, "no voice for ${request.language}")
            callback.error(TextToSpeech.ERROR_SYNTHESIS)
            return
        }
        // The voice's own tune-page overrides (speed, pitch, splitting, sampler...) win over
        // the global settings; without overrides this resolves to the global values.
        val tune = prefs.tunes.get(voice.id)
            .resolve(voice, prefs.speedPercent, prefs.pitchPercent, prefs.maxSentenceLength)
        val started = callback.start(NativeTts.SAMPLE_RATE, AudioFormat.ENCODING_PCM_16BIT, 1)
        if (started != TextToSpeech.SUCCESS) {
            app.rogertts.device.DiagLog.w(TAG, "callback.start refused: $started")
            return
        }
        if (text.isBlank() || text.none { it.isLetterOrDigit() }) {
            callback.done()
            return
        }
        // The framework's rate is an integer percent (100 = the voice's own speed).
        val asked = request.speechRate.coerceIn(25, 300) / 100f
        val rate = (asked * tune.speedPercent / 100f).coerceIn(0.25f, 3f)
        val pitch = (tune.pitchPercent / 100f).coerceIn(0.7f, 1.3f)
        val volume = runCatching {
            request.params.getFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f)
        }.getOrDefault(1f).coerceIn(0f, 1f)
        val stop = AtomicBoolean(false)
        val token = Any()
        // Stop the request that may still be unwinding — only ours, though: a preview the
        // settings page started keeps playing. This request's own flag and token are set
        // before it waits for the engine, because a stop aimed at it has nothing else to go
        // on: onStop only sees `cancelled` and `activeToken`.
        synchronized(gate) {
            cancelled?.set(true)
            activeToken?.let { engine.cancel(it) }
            cancelled = stop
            activeToken = token
        }
        // Take the engine for the whole utterance, in the same lock order the engine uses,
        // so the idle release can never free the model between two pieces. Held outside the
        // gate: waiting for a preview there would block onStop for as long as the sample.
        engine.beginUtterance(token)
        if (prefs.keepAwake && holdWake?.isHeld != true) holdWake = acquireWakeLock(HOLD_WAKE_MS)
        if (prefs.keepAliveNotification) startForegroundKeepAlive(text)
        val wake = acquireWakeLock(WAKE_MAX_MS)
        app.rogertts.device.DiagLog.w(TAG, "synthesize ${text.length} chars, voice=${voice.id}, lang=${language.code}, rate=$rate")

        // Must finish (done/error) before returning: TextToSpeechService calls done() itself
        // right after onSynthesizeText returns if the callback was started but not finished,
        // which cuts the audio off before any async worker could write it. So synthesis runs
        // on this thread (the framework's synthesis thread), like MultiTTS does.
        var ok = false
        var failure: String? = null
        val counts = LongArray(2) // samples delivered, pieces spoken
        val t0 = android.os.SystemClock.elapsedRealtime()
        try {
            ok = speak(text, voice, language, tune, rate, pitch, volume, stop, callback, counts)
        } catch (e: AppException) {
            failure = e.message
            app.rogertts.device.DiagLog.w(TAG, "synthesis failed: ${e.message}", e)
        } catch (e: Exception) {
            failure = e.javaClass.simpleName + ": " + e.message
            app.rogertts.device.DiagLog.w(TAG, "synthesis crashed", e)
        }
        runCatching {
            if (stop.get()) {
                callback.done()
            } else if (!ok) {
                callback.error(TextToSpeech.ERROR_SYNTHESIS)
            } else {
                callback.done()
            }
        }
        val outcome = when {
            stop.get() -> "stopped"
            !ok -> "error" + (failure?.let { "($it)" } ?: "")
            else -> "done"
        }
        TtsLog.add(
            this,
            "$outcome ${android.os.SystemClock.elapsedRealtime() - t0}ms " +
                "audio=${counts[0] * 1000 / NativeTts.SAMPLE_RATE}ms pieces=${counts[1]} " +
                "len=${text.length} voice=${voice.id} lang=${language.code} rate=$rate | ${text.take(32)}",
        )
        // One stats publish for the whole utterance (P7), then the memory can be given back
        // the same way a preview gives it back (P6). Both must run even if a log call throws,
        // or the engine's permit would stay taken forever.
        try {
            runCatching { engine.flushStats() }
            releaseWakeLock(wake)
        } finally {
            synchronized(gate) { if (activeToken === token) activeToken = null }
            engine.endUtterance()
        }
    }

    override fun onStop() {
        cancelled?.set(true)
        // The framework does not say which request it stopped, so cancel only ours: a preview
        // playing on the speaker must survive a reading that is being stopped.
        synchronized(gate) { activeToken }?.let { engine.cancel(it) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            cancelled?.set(true)
            synchronized(gate) { activeToken }?.let { engine.cancel(it) }
            if (foreground) {
                foreground = false
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            }
            stopSelf()
            return START_NOT_STICKY
        }
        return super.onStartCommand(intent, flags, startId)
    }

    /** Runs on the worker thread. Returns true when the whole text was delivered. */
    private fun speak(
        text: String,
        voice: app.rogertts.voice.TtsVoice,
        language: Language,
        tune: ResolvedTune,
        rate: Float,
        pitch: Float,
        volume: Float,
        stop: AtomicBoolean,
        callback: SynthesisCallback,
        counts: LongArray,
    ): Boolean {
        val maxBytes = callback.maxBufferSize.coerceAtLeast(2) and 1.inv()
        val bytes = ByteArray(maxBytes)
        var fill = 0

        fun flushBytes() {
            if (fill == 0) return
            // An even count: one sample is two bytes.
            val n = fill and 1.inv()
            if (n > 0) callback.audioAvailable(bytes, 0, n)
            fill = 0
        }

        val speed = Speed(rate, pitch, NativeTts.SAMPLE_RATE)
        val enVoice = if (language == Language.ZH && prefs.separateEnglish) {
            voices.default(Language.EN, prefs.defaultVoice(Language.EN))?.takeIf { it.language == Language.EN }
        } else {
            null
        }

        fun emit(pcm: ShortArray, count: Int) {
            var i = 0
            while (i < count) {
                if (fill + 2 > maxBytes) flushBytes()
                val s = (pcm[i] * volume).toInt().coerceIn(-32768, 32767)
                bytes[fill++] = (s and 0xFF).toByte()
                bytes[fill++] = ((s shr 8) and 0xFF).toByte()
                i++
                counts[0]++
            }
        }

        val pieces = speechPieces(text, tune.maxSentenceLength)
        counts[1] = pieces.size.toLong()
        app.rogertts.device.DiagLog.w(TAG, "pieces=${pieces.size} longest=${pieces.maxOfOrNull { it.length } ?: 0}")
        var first = true
        for (piece in pieces) {
            if (stop.get()) return false
            val segments = if (enVoice != null) scriptSegments(piece) else listOf(piece to false)
            for ((seg, latin) in segments) {
                if (seg.isBlank()) continue
                if (stop.get()) return false
                val segVoice = if (latin && enVoice != null) enVoice else voice
                val segLang = if (latin && enVoice != null) Language.EN else language
                // An English segment may be spoken by a different voice, so it carries that
                // voice's own overrides rather than the request voice's.
                val segTune = if (segVoice === voice) {
                    tune
                } else {
                    prefs.tunes.get(segVoice.id)
                        .resolve(segVoice, prefs.speedPercent, prefs.pitchPercent, prefs.maxSentenceLength)
                }
                val lead = if (first) Lead.SENTENCE else Lead.NONE
                first = false
                val sink = app.rogertts.speech.PcmSink { pcm, count ->
                    if (stop.get()) {
                        false
                    } else {
                        speed.feed(pcm, count) { out, n -> emit(out, n) }
                        true
                    }
                }
                val seed = (if (prefs.randomSeed) Random.nextLong() else seedOf(segVoice.id, segLang, seg)) + segTune.seedOffset
                val ok = engine.synthesize(seg, segVoice, segLang, seed, lead, segTune, sink)
                if (!ok) return false
            }
        }
        if (stop.get()) return false
        speed.flush { out, n -> emit(out, n) }
        flushBytes()
        return true
    }

    private fun acquireWakeLock(timeoutMs: Long): PowerManager.WakeLock? = runCatching {
        (getSystemService(PowerManager::class.java)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rogertts:tts").apply {
            setReferenceCounted(false)
            acquire(timeoutMs)
        }
    }.getOrNull()

    /**
     * Foreground service + ongoing notification while speaking, so the system keeps the
     * process alive during a long reading (MultiTTS's "Notify keep alive"). Failures are
     * swallowed: on Android 12+ a background-started foreground service may be refused,
     * and then we simply stay an ordinary bound service.
     */
    private fun startForegroundKeepAlive(text: String?) {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            if (!channelReady) {
                // Once per service, not once per request: the channel cannot change, and the
                // query plus the create are two binder calls in the middle of a request.
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(CHANNEL_ID, getString(R.string.notify_channel_name), NotificationManager.IMPORTANCE_LOW)
                            .apply { setShowBadge(false) },
                    )
                }
                channelReady = true
            }
            // Cached for the same reason: the activity and the stop action never change either.
            val open = openAppIntent ?: PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ).also { openAppIntent = it }
            val stopIntent = stopActionIntent ?: PendingIntent.getService(
                this, 1,
                Intent(this, ZonosTtsService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ).also { stopActionIntent = it }
            val stopAction = Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_media_pause),
                getString(R.string.notify_stop), stopIntent,
            ).build()
            val builder = Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(getString(R.string.notify_title))
                .setContentText(text?.take(80) ?: getString(R.string.notify_idle))
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setContentIntent(open)
                .addAction(stopAction)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                startForeground(NOTIFY_ID, builder.build(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIFY_ID, builder.build())
            }
            foreground = true
        }.onFailure { app.rogertts.device.DiagLog.w(TAG, "foreground keep-alive refused: ${it.message}") }
    }

    private fun releaseWakeLock(lock: PowerManager.WakeLock?) {
        runCatching { if (lock?.isHeld == true) lock.release() }
    }

    private companion object {
        const val TAG = "ZonosTtsService"
        const val NOT_SET = "NOT_SET"
        const val ACTION_STOP = "app.rogertts.action.STOP_SPEAKING"
        const val WAKE_MAX_MS = 10 * 60 * 1000L
        const val HOLD_WAKE_MS = 20 * 60 * 1000L
        const val CHANNEL_ID = "rogertts_service"
        const val NOTIFY_ID = 10
    }
}
