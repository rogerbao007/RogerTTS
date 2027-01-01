package app.rogertts

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.rogertts.ui.SettingsScreen
import app.rogertts.ui.IosTheme
import dagger.hilt.android.AndroidEntryPoint

/** The app's one screen: the TTS engine's settings (also opened from the system's TTS page). */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            IosTheme { SettingsScreen() }
        }
    }
}
