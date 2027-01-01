package app.rogertts.service

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * The last few requests the system TTS framework sent us and how each one ended, so a
 * sentence that gets skipped on a phone can be traced without logcat (there is no adb
 * on the user's device). One plain line per request in filesDir, newest kept last;
 * shown under Settings > Speech log.
 *
 * The newest lines live in memory, so reading them (the settings page, the diagnostics
 * report) costs nothing, and a new line is appended to the file instead of reading the
 * whole file back and rewriting it: that rewrite happened once per request while the
 * debug log was on, on the thread that synthesizes.
 */
object TtsLog {
    private const val NAME = "tts_log.txt"
    private const val MAX_LINES = 40

    /** Newest last, capped at [MAX_LINES]; mirrors the tail of the file. */
    private val recent = ArrayDeque<String>()
    private var loaded = false
    /** Lines appended since the last full rewrite; bounds the growth of the file. */
    private var appended = 0
    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)

    @Synchronized
    fun add(context: Context, line: String) {
        if (!app.rogertts.device.DiagLog.enabled) return
        runCatching {
            ensureLoaded(context)
            val text = "${stamp.format(Date())} $line"
            recent.addLast(text)
            while (recent.size > MAX_LINES) recent.removeFirst()
            val file = File(context.filesDir, NAME)
            if (appended >= MAX_LINES) {
                file.writeText(recent.joinToString("\n") + "\n")
                appended = 0
            } else {
                file.appendText(text + "\n")
                appended++
            }
        }
    }

    /** Newest first. */
    @Synchronized
    fun lines(context: Context): List<String> = runCatching<List<String>> {
        ensureLoaded(context)
        // asReversed, not reversed(): java.util.ArrayDeque has its own Java 21 `reversed()`
        // that returns a Deque view, which Kotlin resolves before its own extension.
        recent.toList().asReversed()
    }.getOrDefault(emptyList())

    @Synchronized
    fun clear(context: Context) {
        runCatching { File(context.filesDir, NAME).delete() }
        recent.clear()
        loaded = true
        appended = 0
    }

    /** Called under the object's monitor. */
    private fun ensureLoaded(context: Context) {
        if (loaded) return
        val file = File(context.filesDir, NAME)
        if (file.exists()) file.readLines().forEach { if (it.isNotBlank()) recent.addLast(it) }
        while (recent.size > MAX_LINES) recent.removeFirst()
        loaded = true
    }
}
