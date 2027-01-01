package app.rogertts.service

import androidx.activity.ComponentActivity
import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech
import app.rogertts.voice.Language
import app.rogertts.voice.VoiceStore
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Answers the system Settings page's "which languages does this engine speak?" check.
 * Without this activity Settings never learns our available languages (zho-CHN, eng-USA),
 * leaves the language picker empty and disables the play button.
 */
@AndroidEntryPoint
class CheckVoiceDataActivity : ComponentActivity() {
    @Inject lateinit var voices: VoiceStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val languages = voices.voices.map { it.language }.toSet()
        val available = ArrayList<String>()
        if (Language.ZH in languages) available += "zho-CHN"
        if (Language.EN in languages) available += "eng-USA"
        val data = Intent()
            .putStringArrayListExtra(TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES, available)
            .putStringArrayListExtra(TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES, ArrayList<String>())
        setResult(TextToSpeech.Engine.CHECK_VOICE_DATA_PASS, data)
        finish()
    }
}
