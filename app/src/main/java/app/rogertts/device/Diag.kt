package app.rogertts.device

import android.content.Context
import android.os.Build
import app.rogertts.BuildConfig
import app.rogertts.model.ModelFile
import app.rogertts.model.ModelStore
import app.rogertts.speech.SpeechEngine
import app.rogertts.service.TtsLog
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/** The engine's own log lines kept in memory for the advanced settings page (logcat is not readable there). */
object DiagLog {
    private const val MAX = 300
    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    /** Mirrors Prefs.debugLog; when off nothing is kept (the user turns it on to troubleshoot). */
    @Volatile
    var enabled: Boolean = false

    /**
     * Note: not synchronized as a whole. `android.util.Log.w` writes to liblog's socket and
     * has no business holding the ring's monitor, which the diagnostics page also takes.
     * The time stamp stays inside [add], where it is the monitor's to protect.
     */
    fun w(tag: String, message: String, vararg args: Any?) {
        val text = if (args.isEmpty()) message else runCatching { message.format(*args) }.getOrDefault(message)
        android.util.Log.w(tag, text)
        if (enabled) add("$tag: $text")
    }

    @Synchronized
    fun add(line: String) {
        if (!enabled) return
        lines.addLast("${fmt.format(Date())} $line")
        while (lines.size > MAX) lines.removeFirst()
    }

    @Synchronized
    fun lines(): List<String> = lines.toList()

    @Synchronized
    fun clear() = lines.clear()
}

/** One plain-text block with everything needed to tell what the phone did. */
object Diag {
    fun report(context: Context, models: ModelStore, npu: Npu): String = buildString {
        val cores = Runtime.getRuntime().availableProcessors()
        val soc = if (Build.VERSION.SDK_INT >= 31) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else Build.HARDWARE
        appendLine("RogerTTS ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        appendLine("device: ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) · $soc")
        // The flags come from DeviceProfile's one read of /proc/cpuinfo: this report is built
        // whenever the advanced page is refreshed, and re-reading ~100 KB of kernel text (and
        // recompiling two regexes) each time was the expensive part of it.
        appendLine(
            "cpu: $cores cores · i8mm=${DeviceProfile.hasI8mm} · dotprod=${DeviceProfile.hasDotprod}" +
                " · threads=${DeviceProfile.inferenceThreads}",
        )
        val st = npu.state()
        appendLine(
            "npu: program=${npu.program} wanted=${st.on} supported=${st.supported} failed=${st.failed}" +
                " actual=${npu.actual ?: "none"}",
        )
        val backbone = models.path(ModelFile.BACKBONE)?.length() ?: 0
        val codec = models.path(ModelFile.CODEC)?.length() ?: 0
        appendLine("model: backbone=${backbone / 1048576}MB codec=${codec / 1048576}MB")
        val timing = SpeechEngine.lastTiming
        appendLine(
            if (timing == null) "timing: none"
            else "timing: backbone=${"%.0f".format(timing.backboneMs)}ms codec=${"%.0f".format(timing.codecMs)}ms npu=${timing.npu}",
        )
        val am = context.getSystemService(android.app.ActivityManager::class.java)
        val mi = android.app.ActivityManager.MemoryInfo()
        runCatching { am?.getMemoryInfo(mi) }
        appendLine(
            "memory: pss=${runCatching { android.os.Debug.getPss() / 1024 }.getOrDefault(0)}MB" +
                " avail=${mi.availMem / 1048576}MB total=${mi.totalMem / 1048576}MB",
        )
        appendLine("--- tts log ---")
        if (!DiagLog.enabled) appendLine("(debug log off)") else {
            val log = TtsLog.lines(context)
            if (log.isEmpty()) appendLine("(empty)") else log.forEach { appendLine(it) }
        }
        appendLine("--- app log ---")
        if (!DiagLog.enabled) appendLine("(debug log off)") else {
            val app = DiagLog.lines()
            if (app.isEmpty()) appendLine("(empty)") else app.forEach { appendLine(it) }
        }
    }.trimEnd()
}
