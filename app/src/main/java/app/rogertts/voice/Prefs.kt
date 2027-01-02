package app.rogertts.voice

import android.content.Context
import androidx.core.content.edit
import app.rogertts.voice.Language
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Everything the settings page keeps. */
@Singleton
class Prefs @Inject constructor(@param:ApplicationContext context: Context) {
    private val sp = context.getSharedPreferences("tts", Context.MODE_PRIVATE)

    /**
     * Per-voice synthesis overrides (the voice list's tune page), one JSON file in filesDir
     * keyed by voice id. Exposed as a store rather than a single preference string so the
     * synthesis path can read one voice without parsing the whole map per piece.
     */
    val tunes: VoiceTuneStore = VoiceTuneStore(File(context.filesDir, "voice_tune.json"))

    /** Voice code chosen as the default for a language; empty means "first voice of the language". */
    var defaultVoiceZh: String
        get() = sp.getString("default_voice_zh", sp.getString("default_voice", "")) ?: ""
        set(value) = sp.edit { putString("default_voice_zh", value) }

    var defaultVoiceEn: String
        get() = sp.getString("default_voice_en", "") ?: ""
        set(value) = sp.edit { putString("default_voice_en", value) }

    fun defaultVoice(language: Language): String =
        if (language == Language.ZH) defaultVoiceZh else defaultVoiceEn

    fun setDefaultVoice(language: Language, id: String) {
        if (language == Language.ZH) defaultVoiceZh = id else defaultVoiceEn = id
    }

    /** Speaking rate in percent (100 = the model's own speed), like MultiTTS's voice_speed / 50. */
    var speedPercent: Int
        get() = sp.getInt("speed_percent", 100)
        set(value) = sp.edit { putInt("speed_percent", value.coerceIn(25, 300)) }

    /**
     * Longest text, in characters, handed to the model as one piece (MultiTTS's 句长限制,
     * 32..256, 200 by default like its Chinese default). Longer passages are split at
     * sentence ends and commas; smaller values start speaking sooner.
     */
    var maxSentenceLength: Int
        get() = sp.getInt("max_sentence_length", 200)
        set(value) = sp.edit { putInt("max_sentence_length", value.coerceIn(32, 256)) }

    /** Voice pitch in percent (100 = unchanged), applied by Sonic's pitch shifter. */
    var pitchPercent: Int
        get() = sp.getInt("pitch_percent", 100)
        set(value) = sp.edit { putInt("pitch_percent", value.coerceIn(70, 130)) }

    /** Every utterance gets a fresh random seed instead of the content-addressed one. */
    var randomSeed: Boolean
        get() = sp.getBoolean("random_seed", false)
        set(value) = sp.edit { putBoolean("random_seed", value) }

    /** Inside a Chinese request, runs of English words are spoken by the English voice. */
    var separateEnglish: Boolean
        get() = sp.getBoolean("separate_english", true)
        set(value) = sp.edit { putBoolean("separate_english", value) }

    /** Skip what is inside brackets: (笑声), 【注释】 — MultiTTS's 过滤不朗读内容. */
    var dropBrackets: Boolean
        get() = sp.getBoolean("drop_brackets", false)
        set(value) = sp.edit { putBoolean("drop_brackets", value) }

    /** Remove emoji before speaking — the model would otherwise try to read them. */
    var stripEmoji: Boolean
        get() = sp.getBoolean("strip_emoji", true)
        set(value) = sp.edit { putBoolean("strip_emoji", value) }

    /** Keep the model in memory after speaking (faster next sentence, more memory held). */
    var keepModel: Boolean
        get() = sp.getBoolean("keep_model", false)
        set(value) = sp.edit { putBoolean("keep_model", value) }

    var auditionTextZh: String
        get() = sp.getString("audition_text_zh", "") ?: ""
        set(value) = sp.edit { putString("audition_text_zh", value) }

    var auditionTextEn: String
        get() = sp.getString("audition_text_en", "") ?: ""
        set(value) = sp.edit { putString("audition_text_en", value) }

    /**
     * Hold a partial wake lock while the engine service lives so the CPU does not sleep
     * with the screen off (MultiTTS's "Prevent system sleep"). Re-acquired on every request.
     */
    var keepAwake: Boolean
        get() = sp.getBoolean("keep_awake", false)
        set(value) = sp.edit { putBoolean("keep_awake", value) }

    /**
     * Run as a foreground service with an ongoing notification while speaking
     * (MultiTTS's "Notify keep alive"); Android is much less likely to kill it.
     */
    var keepAliveNotification: Boolean
        get() = sp.getBoolean("keep_alive_notification", false)
        set(value) = sp.edit { putBoolean("keep_alive_notification", value) }

    /** Keep detailed debug logs (app log + speech log) for troubleshooting; off by default. */
    var debugLog: Boolean
        get() = sp.getBoolean("debug_log", false)
        set(value) = sp.edit { putBoolean("debug_log", value) }

    /** NPU preference: null = not chosen yet (default on for generation 75+). */
    var npu: Boolean?
        get() = if (sp.contains("npu")) sp.getBoolean("npu", true) else null
        set(value) = sp.edit { if (value == null) remove("npu") else putBoolean("npu", value) }
}
