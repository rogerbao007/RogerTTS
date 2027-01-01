package app.rogertts

import android.app.Application
import app.rogertts.speech.SpeechEngine
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class RogerApp : Application() {

    /**
     * The one engine instance (the service gets the same one injected). Taking it here as well
     * is what lets the memory-pressure callback reach the model with no service running.
     */
    @Inject lateinit var engine: SpeechEngine

    override fun onCreate() {
        super.onCreate()
        // Same SharedPreferences file Prefs uses; the service reads this flag without DI.
        app.rogertts.device.DiagLog.enabled =
            getSharedPreferences("tts", MODE_PRIVATE).getBoolean("debug_log", false)
    }

    /**
     * The system asks every process for memory here, and a loaded voice model is 1.1 GB of it.
     * Whether this level costs us the model is [SpeechEngine.onTrimMemory]'s call (the rule is
     * [app.rogertts.speech.TrimPolicy]); the free itself runs on the idle-release thread,
     * so this callback never blocks the main thread and never cuts a sentence short.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        engine.onTrimMemory(level)
    }
}
