package app.rogertts.voice

import android.content.Context
import android.util.Log
import app.rogertts.voice.Language
import app.rogertts.voice.TtsVoice
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The voices: the built-in eight (shipped as `assets/voices/<id>.npy`) plus any imported
 * from a voice pack. Everything lives in `filesDir/voice/` in the MultiTTS voice-pack
 * layout (see [VoicePack]); only our engine (`zonos3`) can actually speak, speakers of
 * other engines in an imported pack (Microsoft, bytedance, ...) are reported as skipped.
 */
@Singleton
class VoiceStore @Inject constructor(@param:ApplicationContext private val context: Context) {

    val root: File = File(context.filesDir, "voice")

    @Volatile
    private var loaded: List<TtsVoice>? = null
    private val lock = Any()

    /**
     * The voices, parsed on first use. Deliberately not loaded from the constructor: Hilt builds
     * ViewModels (and the TTS service calls it) on the main thread, and the first load copies eight
     * assets and parses a YAML of up to ~10k lines. Callers on a background thread should use
     * [ensureLoaded]; a plain read here loads synchronously for the callers we do not own.
     */
    val voices: List<TtsVoice>
        get() = loaded ?: synchronized(lock) { loaded ?: loadBlocking().also { loaded = it } }

    /** Loads (if needed) off the main thread; returns the parsed list. */
    suspend fun ensureLoaded(): List<TtsVoice> = withContext(Dispatchers.IO) {
        loaded ?: synchronized(lock) { loaded ?: loadBlocking().also { loaded = it } }
    }

    fun reload() {
        loaded = loadBlocking()
    }

    private fun loadBlocking(): List<TtsVoice> = runCatching {
        ensureBuiltins()
        VoicePack.parse(root, BUILTIN_IDS).voices
    }.onFailure { Log.w(TAG, "voice load failed", it) }.getOrDefault(emptyList())

    fun find(id: String): TtsVoice? = voices.firstOrNull { it.id == id }

    /** The voice a system request gets when it did not name a usable one. */
    fun default(language: Language, preferredId: String): TtsVoice? =
        find(preferredId)?.takeIf { it.language == language }
            ?: voices.firstOrNull { it.language == language }
            ?: voices.firstOrNull()

    private fun ensureBuiltins() {
        root.mkdirs()
        if (!File(root, "config.yaml").exists()) {
            val dir = File(root, VoicePack.ENGINE)
            dir.mkdirs()
            for (b in BUILTINS) {
                val target = File(dir, "${b.id}/voice.npy")
                target.parentFile?.mkdirs()
                context.assets.open("voices/${b.id}.npy").use { input ->
                    target.outputStream().use { input.copyTo(it) }
                }
            }
            VoicePack.writeConfig(
                root,
                BUILTINS.map {
                    VoicePack.SpeakerRow(code = it.id, name = it.name, locale = it.locale, gender = it.gender, desc = it.desc)
                },
            )
            VoicePack.writeEngines(root)
        }
    }

    /** Copies a pack into `filesDir` and reloads: file IO, so call it from a background thread. */
    fun importZip(input: InputStream): VoicePack.ImportResult {
        val result = VoicePack.importZip(input, root, File(context.cacheDir, "voice-import"), BUILTIN_IDS)
        if (result.error != null) Log.w(TAG, "import failed: ${result.error}")
        if (result.added > 0) reload()
        return result
    }

    fun exportZip(out: OutputStream, selected: List<TtsVoice>) = VoicePack.exportZip(out, selected)

    /** Deletes one imported voice and its config row: file IO, so call it on a background thread. */
    fun delete(voice: TtsVoice): Boolean {
        val ok = VoicePack.deleteVoice(root, voice, BUILTIN_IDS)
        if (ok) reload()
        return ok
    }

    /** Deletes several imported voices in one pass; built-in ones are left alone. File IO. */
    fun deleteMany(targets: List<TtsVoice>): Int {
        val n = VoicePack.deleteVoices(root, targets, BUILTIN_IDS)
        if (n > 0) reload()
        return n
    }

    private class Builtin(
        val id: String, val name: String, val locale: String, val gender: Int, val desc: String,
    )

    private companion object {
        const val TAG = "VoiceStore"

        private val BUILTINS = listOf(
            Builtin("zh_male_1", "中文·男声一", "zh-CN", 1, "ZONOS3-Mini 中文男声"),
            Builtin("zh_male_2", "中文·男声二", "zh-CN", 1, "ZONOS3-Mini 中文男声"),
            Builtin("zh_female_1", "中文·女声一", "zh-CN", 0, "ZONOS3-Mini 中文女声"),
            Builtin("zh_female_2", "中文·女声二", "zh-CN", 0, "ZONOS3-Mini 中文女声"),
            Builtin("en_rupert", "Rupert", "en-US", 1, "ZONOS3-Mini English male"),
            Builtin("en_wyatt", "Wyatt", "en-US", 1, "ZONOS3-Mini English male"),
            Builtin("en_imogen", "Imogen", "en-US", 0, "ZONOS3-Mini English female"),
            Builtin("en_savannah", "Savannah", "en-US", 0, "ZONOS3-Mini English female"),
        )
        private val BUILTIN_IDS = BUILTINS.map { it.id }.toSet()
    }
}
