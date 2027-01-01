package app.rogertts.voice

import java.io.File

/**
 * One speaker of the local ZONOS3-Mini voice: a name and the 896-byte speaker embedding
 * (a `.npy` file) that fixes who is speaking. The built-in eight ship inside the APK;
 * any others arrive as a voice pack (MultiTTS-style `config.yaml` + `<engine>/<code>/voice.npy`).
 */
data class TtsVoice(
    /** The code in config.yaml and the folder name; also the id the system TTS framework sees. */
    val id: String,
    val name: String,
    val locale: String,
    /** 0 female, 1 male — same convention as MultiTTS. */
    val gender: Int = 0,
    val desc: String = "",
    val embedding: File,
    val avatar: File? = null,
    val builtin: Boolean = false,
) {
    val language: Language get() = Language.fromTag(locale) ?: Language.ZH

    /** The name the system shows: the pack's name, else the id. */
    val label: String get() = name.ifBlank { id }
}
