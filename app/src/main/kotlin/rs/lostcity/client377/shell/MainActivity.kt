package rs.lostcity.client377.shell

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import rs.lostcity.client377.shell.data.SettingsRepository
import rs.lostcity.client377.shell.game.GameEngine
import rs.lostcity.client377.shell.ui.AppRoot
import rs.lostcity.client377.shell.ui.LostTheme

/**
 * Single-activity shell (plan §6). All the interesting bits are retained in
 * [GameEngine] (a ViewModel: survives rotation/fold, cleans up when finished);
 * configuration changes must never drop the game session.
 */
class MainActivity : ComponentActivity() {

    val engine: GameEngine by viewModels()
    lateinit var settings: SettingsRepository
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        settings = SettingsRepository(applicationContext)
        setContent {
            LostTheme {
                AppRoot(activity = this, settings = settings, engine = engine)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        engine.resumeRendering()
    }

    override fun onPause() {
        engine.pauseRendering()
        super.onPause()
    }
}
