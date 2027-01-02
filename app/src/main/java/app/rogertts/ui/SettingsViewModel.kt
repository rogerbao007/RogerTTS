package app.rogertts.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.rogertts.R
import app.rogertts.device.Npu
import app.rogertts.device.NpuState
import app.rogertts.model.DownloadState
import app.rogertts.model.ModelFile
import app.rogertts.model.ModelPack
import app.rogertts.model.ModelSource
import app.rogertts.model.ModelStore
import app.rogertts.model.measureSpeed
import app.rogertts.speech.SpeechEngine
import app.rogertts.voice.Language
import app.rogertts.voice.TtsVoice
import app.rogertts.voice.Prefs
import app.rogertts.voice.PreviewPlayer
import app.rogertts.voice.VoiceTune
import app.rogertts.voice.VoiceStore
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val models: ModelStore,
    private val voices: VoiceStore,
    private val prefs: Prefs,
    private val npu: Npu,
    private val player: PreviewPlayer,
) : ViewModel() {

    /**
     * The settings themselves. Everything that changes on its own schedule — a 1 Hz download
     * progress, a preview starting, the NPU dashboard ticking, a log line landing — is a separate
     * flow below, so those pages do not recompose the whole settings list (and its voice rows).
     */
    data class UiState(
        val model: DownloadState = DownloadState.Missing,
        val voices: List<TtsVoice> = emptyList(),
        val defaultZh: String = "",
        val defaultEn: String = "",
        val speedPercent: Int = 100,
        val pitchPercent: Int = 100,
        val maxSentenceLength: Int = 200,
        val randomSeed: Boolean = false,
        val separateEnglish: Boolean = true,
        val dropBrackets: Boolean = false,
        val stripEmoji: Boolean = true,
        val keepModel: Boolean = false,
        val debugLog: Boolean = false,
        val auditionZh: String = "",
        val auditionEn: String = "",
        val npu: NpuState = NpuState(on = false),
        val batteryExempt: Boolean = false,
        val keepAwake: Boolean = false,
        val keepAliveNotification: Boolean = false,
        val message: String? = null,
    )

    /** The numbers on the NPU dashboard; rebuilt once a second while its page is in front. */
    data class NpuStats(
        val npu: NpuState = NpuState(on = false),
        val program: Int = 0,
        val actual: Boolean? = null,
        val timing: SpeechEngine.Timing? = null,
        val timingHistory: List<SpeechEngine.Timing> = emptyList(),
        val pssMb: Long = 0,
        val availMb: Long = 0,
        val totalMb: Long = 0,
        val modelMb: Long = 0,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** True while a voice sample is playing; the voice list only redraws its buttons on a flip. */
    private val _previewing = MutableStateFlow(false)
    val previewing: StateFlow<Boolean> = _previewing.asStateFlow()

    /** Per-voice overrides of the synthesis parameters, keyed by voice id (empty = all defaults). */
    private val _tunes = MutableStateFlow<Map<String, VoiceTune>>(emptyMap())
    val tunes: StateFlow<Map<String, VoiceTune>> = _tunes.asStateFlow()

    /** Speed in bytes per second; null while still measuring. */
    private val _speeds = MutableStateFlow<Map<ModelSource, Long?>>(emptyMap())
    val speeds: StateFlow<Map<ModelSource, Long?>> = _speeds.asStateFlow()

    private val _ttsLog = MutableStateFlow<List<String>>(emptyList())
    val ttsLog: StateFlow<List<String>> = _ttsLog.asStateFlow()

    private val _debugText = MutableStateFlow("")
    val debugText: StateFlow<String> = _debugText.asStateFlow()

    private val _stats = MutableStateFlow(NpuStats())
    val stats: StateFlow<NpuStats> = _stats.asStateFlow()

    /** Live NPU utilization samples, 0..1, one per second, newest last. */
    private val _npuUtil = MutableStateFlow<List<Float>>(emptyList())
    val npuUtil: StateFlow<List<Float>> = _npuUtil.asStateFlow()

    private var auditionJob: Job? = null

    init {
        viewModelScope.launch {
            models.state.collect { map ->
                _state.update { it.copy(model = map[ModelPack.SPEECH] ?: DownloadState.Missing) }
            }
        }
        refreshLocal()
        // One small JSON file: read it up front so the tune page opens with the stored values.
        _tunes.value = prefs.tunes.all()
        // The voice folder is filesDir: parse it (and copy the built-in assets on first launch) off
        // the main thread, then publish. Pages show their empty state until this lands.
        viewModelScope.launch {
            val list = voices.ensureLoaded()
            _state.update { it.copy(voices = list) }
        }
        measureSourcesIfNeeded()
    }

    /** Re-reads the settings from [Prefs]; only for the fields that no other setter owns. */
    private fun refreshLocal() {
        _state.update {
            it.copy(
                defaultZh = prefs.defaultVoiceZh,
                defaultEn = prefs.defaultVoiceEn,
                speedPercent = prefs.speedPercent,
                pitchPercent = prefs.pitchPercent,
                maxSentenceLength = prefs.maxSentenceLength,
                randomSeed = prefs.randomSeed,
                separateEnglish = prefs.separateEnglish,
                dropBrackets = prefs.dropBrackets,
                stripEmoji = prefs.stripEmoji,
                keepModel = prefs.keepModel,
                debugLog = prefs.debugLog,
                auditionZh = prefs.auditionTextZh,
                auditionEn = prefs.auditionTextEn,
                npu = npu.state(),
                batteryExempt = isBatteryExempt(),
                keepAwake = prefs.keepAwake,
                keepAliveNotification = prefs.keepAliveNotification,
            )
        }
    }

    fun isBatteryExempt(): Boolean = runCatching {
        val pm = context.getSystemService(android.os.PowerManager::class.java)
        pm.isIgnoringBatteryOptimizations(context.packageName)
    }.getOrDefault(false)

    /** Opens the system dialog that exempts the app from battery optimization (background reading). */
    fun requestBatteryExemption() {
        runCatching {
            val intent = android.content.Intent(
                android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                android.net.Uri.parse("package:${context.packageName}"),
            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }.onFailure {
            runCatching {
                context.startActivity(
                    android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }

    fun setKeepAwake(on: Boolean) {
        prefs.keepAwake = on
        refreshLocal()
    }

    fun setKeepAliveNotification(on: Boolean) {
        prefs.keepAliveNotification = on
        refreshLocal()
    }

    fun refreshBattery() {
        _state.update { it.copy(batteryExempt = isBatteryExempt()) }
    }

    /** Takes the id, not the voice: the id is a stable value the row can remember. */
    fun setVoice(id: String) {
        val voice = _state.value.voices.firstOrNull { it.id == id } ?: return
        prefs.setDefaultVoice(voice.language, id)
        _state.update { it.copy(defaultZh = prefs.defaultVoiceZh, defaultEn = prefs.defaultVoiceEn) }
    }

    /**
     * Applies [edit] to a voice's overrides and persists the result. A field edited back to
     * "follow default" becomes null again; an all-null tune removes the voice's entry.
     * The store is small and synchronous: committing on slider release / on a valid number
     * keeps an audition right after the edit reading exactly what the page shows.
     */
    fun updateTune(voiceId: String, edit: (VoiceTune) -> VoiceTune) {
        val next = edit(_tunes.value[voiceId] ?: prefs.tunes.get(voiceId)).clamped()
        prefs.tunes.put(voiceId, next)
        _tunes.update { if (next.isEmpty()) it - voiceId else it + (voiceId to next) }
    }

    /** Drops every override of [voiceId] so it follows the global settings and model defaults again. */
    fun clearTune(voiceId: String) {
        prefs.tunes.clear(voiceId)
        _tunes.update { it - voiceId }
        _state.update { it.copy(message = context.getString(R.string.tune_reset_done)) }
    }

    fun deleteVoice(id: String) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                val voice = voices.find(id) ?: return@withContext null
                val ok = voices.delete(voice)
                if (ok) clearDefaults(setOf(id))
                Triple(ok, voice.name, voices.voices)
            } ?: return@launch
            val (ok, name, list) = result
            _state.update {
                it.copy(
                    voices = list,
                    defaultZh = prefs.defaultVoiceZh,
                    defaultEn = prefs.defaultVoiceEn,
                    message = context.getString(if (ok) R.string.voice_deleted else R.string.voice_delete_fail, name),
                )
            }
        }
    }

    /** Deletes several imported voices at once (multi-select in the voice list). */
    fun deleteVoices(ids: List<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            // Deleting walks the voice folders and rewrites a ~10k-line config.yaml: never on main.
            val result = withContext(Dispatchers.IO) {
                val targets = ids.mapNotNull { voices.find(it) }.filter { !it.builtin }
                if (targets.isEmpty()) return@withContext null
                val n = voices.deleteMany(targets)
                if (n > 0) clearDefaults(targets.map { it.id }.toSet())
                n to voices.voices
            } ?: return@launch
            val (n, list) = result
            _state.update {
                it.copy(
                    voices = list,
                    defaultZh = prefs.defaultVoiceZh,
                    defaultEn = prefs.defaultVoiceEn,
                    message = context.getString(R.string.voice_deleted_many, n),
                )
            }
        }
    }

    private fun clearDefaults(ids: Set<String>) {
        val zh = prefs.defaultVoiceZh
        if (zh in ids) prefs.defaultVoiceZh = ""
        val en = prefs.defaultVoiceEn
        if (en in ids) prefs.defaultVoiceEn = ""
    }

    // The sliders call these once, on release. The equality check keeps a drag that ends where it
    // started from rewriting the same value (and recomposing the page).

    fun setSpeed(percent: Int) {
        if (percent == _state.value.speedPercent) return
        prefs.speedPercent = percent
        _state.update { it.copy(speedPercent = prefs.speedPercent) }
    }

    fun setPitch(percent: Int) {
        if (percent == _state.value.pitchPercent) return
        prefs.pitchPercent = percent
        _state.update { it.copy(pitchPercent = prefs.pitchPercent) }
    }

    fun setMaxSentenceLength(chars: Int) {
        if (chars == _state.value.maxSentenceLength) return
        prefs.maxSentenceLength = chars
        _state.update { it.copy(maxSentenceLength = prefs.maxSentenceLength) }
    }

    fun setRandomSeed(on: Boolean) {
        prefs.randomSeed = on
        _state.update { it.copy(randomSeed = on) }
    }

    fun setSeparateEnglish(on: Boolean) {
        prefs.separateEnglish = on
        _state.update { it.copy(separateEnglish = on) }
    }

    fun setDropBrackets(on: Boolean) {
        prefs.dropBrackets = on
        _state.update { it.copy(dropBrackets = on) }
    }

    fun setStripEmoji(on: Boolean) {
        prefs.stripEmoji = on
        _state.update { it.copy(stripEmoji = on) }
    }

    fun setKeepModel(on: Boolean) {
        prefs.keepModel = on
        _state.update { it.copy(keepModel = on) }
    }

    fun setDebugLog(on: Boolean) {
        prefs.debugLog = on
        app.rogertts.device.DiagLog.enabled = on
        _state.update { it.copy(debugLog = on) }
        if (on) refreshDebug()
    }

    /** One tick for the NPU page; call it about once a second while the page is in front. */
    fun tickNpuPage() {
        // The previous tick may still be reading /proc; skipping one beat is cheaper than queueing.
        if (statsBusy) return
        statsBusy = true
        viewModelScope.launch {
            try {
                val next = withContext(Dispatchers.IO) { readStats() }
                // One equality-checked publish instead of two unconditional writes.
                _stats.update { old -> if (old == next) old else next }
                sampleNpu()
            } finally {
                statsBusy = false
            }
        }
    }

    fun refreshStats() {
        viewModelScope.launch {
            val next = withContext(Dispatchers.IO) { readStats() }
            _stats.update { old -> if (old == next) old else next }
        }
    }

    /** Reads the dashboard numbers; every one of them is a system or file read, so it runs on IO. */
    private fun readStats(): NpuStats {
        val am = context.getSystemService(android.app.ActivityManager::class.java)
        val mi = android.app.ActivityManager.MemoryInfo()
        runCatching { am?.getMemoryInfo(mi) }
        val pssKb = runCatching { android.os.Debug.getPss() }.getOrDefault(0)
        val modelBytes = (models.path(ModelFile.BACKBONE)?.length() ?: 0) +
            (models.path(ModelFile.CODEC)?.length() ?: 0)
        val live = SpeechEngine.lastTiming
        val saved = SpeechEngine.savedTiming(context)
        return NpuStats(
            npu = npu.state(),
            program = npu.program,
            actual = npu.actual,
            timing = live ?: saved?.first,
            timingHistory = SpeechEngine.timingHistory,
            pssMb = pssKb / 1024,
            availMb = mi.availMem / 1048576,
            totalMb = mi.totalMem / 1048576,
            modelMb = modelBytes / 1048576,
        )
    }

    private var statsBusy = false
    private var lastBusyMs = 0.0
    private var lastSampleAt = 0L

    /**
     * With no model open [SpeechEngine.npuBusyMs] answers 0 without touching JNI, and the chart would
     * be a column of empty cells anyway — so until something has actually run on the NPU we skip the
     * sample entirely instead of waking up once a second for a constant zero.
     */
    private var sawBusy = false

    /**
     * One sample of the live NPU utilization: the codec's NPU busy time since the last
     * sample divided by the wall time since then. Android exposes no NPU utilization
     * counter, so this is our own measure of how much of the window the NPU was working.
     */
    fun sampleNpu() {
        val now = android.os.SystemClock.elapsedRealtime()
        val busy = SpeechEngine.npuBusyMs()
        if (busy > 0.0) sawBusy = true
        val prevAt = lastSampleAt
        val prevBusy = lastBusyMs
        lastSampleAt = now
        lastBusyMs = busy
        if (!sawBusy || prevAt == 0L) return
        val dt = (now - prevAt).toFloat()
        val delta = (busy - prevBusy).coerceAtLeast(0.0).toFloat()
        val util = if (dt > 0f) (delta / dt).coerceIn(0f, 1f) else 0f
        _npuUtil.update { (it + util).takeLast(NPU_UTIL_COLUMNS) }
    }

    /** Rebuilds the debug report text shown in the advanced page. */
    fun refreshDebug() {
        viewModelScope.launch {
            _debugText.value = withContext(Dispatchers.IO) { app.rogertts.device.Diag.report(context, models, npu) }
        }
    }

    /** Copies the debug report to the clipboard. */
    fun copyDebug() {
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) { app.rogertts.device.Diag.report(context, models, npu) }
            _debugText.value = text
            runCatching {
                val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("RogerTTS debug", text))
            }
            _state.update { it.copy(message = context.getString(R.string.debug_copied)) }
        }
    }

    fun clearDebug() {
        app.rogertts.device.DiagLog.clear()
        refreshDebug()
    }

    /** The last few synthesis requests the system TTS framework sent us (newest first). */
    fun refreshLog() {
        viewModelScope.launch {
            _ttsLog.value = withContext(Dispatchers.IO) { app.rogertts.service.TtsLog.lines(context) }
        }
    }

    fun clearLog() {
        viewModelScope.launch {
            _ttsLog.value = withContext(Dispatchers.IO) {
                app.rogertts.service.TtsLog.clear(context)
                app.rogertts.service.TtsLog.lines(context)
            }
        }
    }

    /**
     * Typing must not rewrite SharedPreferences per keystroke: the text lands in memory only and
     * is persisted once typing pauses, or when the page is left ([flushAuditionText]).
     */
    fun setAuditionText(language: Language, text: String) {
        _state.update {
            if (language == Language.ZH) it.copy(auditionZh = text) else it.copy(auditionEn = text)
        }
        auditionJob?.cancel()
        auditionJob = viewModelScope.launch {
            delay(AUDITION_WRITE_MS)
            persistAuditionNow()
        }
    }

    /** Writes whatever the audition fields hold right now; the audition page calls this on exit. */
    fun flushAuditionText() {
        auditionJob?.cancel()
        persistAuditionNow()
    }

    private fun persistAuditionNow() {
        val s = _state.value
        if (prefs.auditionTextZh != s.auditionZh) prefs.auditionTextZh = s.auditionZh
        if (prefs.auditionTextEn != s.auditionEn) prefs.auditionTextEn = s.auditionEn
    }

    fun toggleNpu() {
        npu.set(!npu.state().on)
        refreshLocal()
    }

    /**
     * Measures the three sources only when the answer is on screen (the page hides speeds once the
     * model is ready) and reuses a result younger than [SPEED_TTL_MS]: the view model dies with the
     * activity, and re-probing costs up to a few MB of traffic per visit.
     */
    private fun measureSourcesIfNeeded() {
        // Read the model straight from the store: its own flow may not have reached us yet.
        val model = models.state.value[ModelPack.SPEECH] ?: DownloadState.Missing
        if (model == DownloadState.Ready) return
        val cached = speedCache
        val age = android.os.SystemClock.elapsedRealtime() - speedCacheAt
        if (cached.isNotEmpty() && age in 0 until SPEED_TTL_MS) {
            _speeds.value = cached
            return
        }
        measureSources()
    }

    fun measureSources() {
        val files = ModelSource.entries
        _speeds.value = files.associateWith { null }
        viewModelScope.launch {
            val results = coroutineScope {
                files.map { source ->
                    async {
                        val speed = measureSpeed(source.url(ModelFile.BACKBONE))
                        _speeds.update { it + (source to speed) }
                        source to speed
                    }
                }.map { it.await() }.toMap()
            }
            _speeds.value = results
            speedCache = results
            speedCacheAt = android.os.SystemClock.elapsedRealtime()
        }
    }

    fun download(source: ModelSource) {
        models.download(ModelPack.SPEECH, source)
    }

    /** Speaks the sample line in [voiceId] through the engine, on the speaker. */
    fun preview(voiceId: String) {
        if (_previewing.value) return
        // Take the voice from the published state, not the store: the store returns its list and
        // would load the whole voice folder on whatever thread asks first.
        val voice = _state.value.voices.firstOrNull { it.id == voiceId } ?: return
        _previewing.value = true
        viewModelScope.launch {
            try {
                val zh = voice.language == Language.ZH
                val custom = if (zh) _state.value.auditionZh else _state.value.auditionEn
                val sample = custom.trim().ifEmpty {
                    if (zh) "你好，我是 RogerTTS，正在为你朗读。" else "Hello, this is RogerTTS, reading aloud for you."
                }
                val error = player.speak(sample, voice)
                if (error != null) {
                    // A system reading holds the engine for its whole passage; the audition cannot
                    // queue behind it (the model speaks one passage at a time), so say why.
                    val text = when {
                        error is IllegalStateException -> context.getString(R.string.preview_busy)
                        error is app.rogertts.util.AppException &&
                            error.code == app.rogertts.util.ErrorCode.MODEL_MISSING ->
                            context.getString(R.string.preview_no_model)
                        else -> context.getString(R.string.preview_failed)
                    }
                    _state.update { it.copy(message = text) }
                }
            } finally {
                _previewing.value = false
            }
        }
    }

    fun clearMessage() {
        _state.update { it.copy(message = null) }
    }

    private companion object {
        const val NPU_UTIL_COLUMNS = 24
        const val AUDITION_WRITE_MS = 300L
        const val SPEED_TTL_MS = 10 * 60 * 1000L

        /** Source speeds survive the activity (this view model does not), within the TTL. */
        @Volatile
        private var speedCache: Map<ModelSource, Long?> = emptyMap()

        @Volatile
        private var speedCacheAt = 0L
    }

    fun importPack(uri: Uri) {
        viewModelScope.launch {
            // Reading the store's list happens inside the same IO hop: the import already reloaded it.
            val (result, list) = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { voices.importZip(it) }
                }.getOrNull() to voices.voices
            }
            reportImport(result, list)
        }
    }

    /** Reads a pack straight from a file path; only the debug intent hook (`import_zip`) uses it. */
    fun importPackFile(path: String) {
        viewModelScope.launch {
            val (result, list) = withContext(Dispatchers.IO) {
                runCatching { java.io.File(path).inputStream().use { voices.importZip(it) } }.getOrNull() to
                    voices.voices
            }
            reportImport(result, list)
        }
    }

    private fun reportImport(result: app.rogertts.voice.VoicePack.ImportResult?, list: List<TtsVoice>) {
        refreshLocal()
        val text = when {
            result == null -> context.getString(R.string.pack_import_fail, context.getString(R.string.pack_import_unreadable))
            result.error != null -> context.getString(R.string.pack_import_fail, result.error)
            result.skipped > 0 ->
                context.getString(R.string.pack_import_partial, result.added, result.skipped)
            else -> context.getString(R.string.pack_import_ok, result.added)
        }
        _state.update { it.copy(voices = list, message = text) }
    }

    fun exportPack(uri: Uri) {
        viewModelScope.launch {
            val selected = _state.value.voices
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val out = context.contentResolver.openOutputStream(uri) ?: return@runCatching false
                    out.use { voices.exportZip(it, selected) }
                    true
                }.getOrDefault(false)
            }
            val text = if (ok) context.getString(R.string.pack_export_ok, selected.size)
            else context.getString(R.string.pack_export_fail)
            _state.update { it.copy(message = text) }
        }
    }
}
