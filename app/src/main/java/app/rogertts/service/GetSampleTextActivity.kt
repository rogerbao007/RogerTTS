package app.rogertts.service

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech
import app.rogertts.R

/** Gives the system Settings page the sentence it reads when the user taps "play". */
class GetSampleTextActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val lang = intent?.getStringExtra("language").orEmpty().lowercase()
        val zh = lang.isEmpty() || lang.startsWith("zh") || lang == "zho" || lang == "chi"
        val sample = getString(if (zh) R.string.sample_text_zh else R.string.sample_text_en)
        setResult(TextToSpeech.LANG_AVAILABLE, Intent().putExtra("sampleText", sample))
        finish()
    }
}
