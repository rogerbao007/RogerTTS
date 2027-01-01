package app.rogertts.voice

import java.io.File

/**
 * One speaker of the local ZONOS3-Mini voice. What fixes who is speaking is the 896-byte
 * speaker embedding (`voice.npy`, a float32[192] vector) that the model reads as one
 * prompt row; a pack may also carry the reference clip's ZAC-1 codes (`codes.npy`, int32
 * [frames, 10]) which condition the model on the reference itself when the voice is in
 * reference mode — like the official ZONOS3 voices, which ship both.
 *
 * [cfgScale] is the speaker-CFG strength the pack measured for this voice (1 = off) and
 * [seed] a per-voice sampling-seed offset (0 = none). The built-in eight ship inside the
 * APK; any others arrive as a `rogertts/1` voice pack (see [VoicePack]).
 */
data class TtsVoice(
    /** The code in pack.json and the folder name; also the id the system TTS framework sees. */
    val id: String,
    val name: String,
    val locale: String,
    /** 0 female, 1 male — same convention as MultiTTS. */
    val gender: Int = 0,
    val desc: String = "",
    val embedding: File,
    /** Reference codes (`codes.npy`), null when the pack carried none. */
    val codes: File? = null,
    val avatar: File? = null,
    val builtin: Boolean = false,
    /** [VoicePack.MODE_EMBEDDING] (default) or [VoicePack.MODE_REFERENCE]. */
    val mode: String = VoicePack.MODE_EMBEDDING,
    /** Speaker-CFG strength; 1 disables the twin (no extra compute). */
    val cfgScale: Float = 1f,
    /** Sampling-seed offset mixed into the content-addressed seed; 0 leaves it unchanged. */
    val seed: Long = 0L,
) {
    val language: Language get() = Language.fromTag(locale) ?: Language.ZH

    /** The name the system shows: the pack's name, else the id. */
    val label: String get() = name.ifBlank { id }

    /** Reference mode needs the codes file; without it the embedding row is used instead. */
    val usesCodes: Boolean get() = mode == VoicePack.MODE_REFERENCE && codes != null && codes.isFile
}
