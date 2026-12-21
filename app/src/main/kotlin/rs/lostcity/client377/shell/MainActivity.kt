package rs.lostcity.client377.shell

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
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
        // v0.31.24 (user: taps near the notch + status icons did nothing):
        // edge-to-edge alone keeps the bars VISIBLE, and the system consumes
        // every touch in the status-bar strip. Go fully immersive — bars are
        // hidden (swipe shows them transiently, then they hide again) and the
        // surface is allowed into the cutout, so the whole screen is game
        // input surface. The GameSurfaceView inset listener keeps the canvas
        // HUD clear of the notch regardless.
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        settings = SettingsRepository(applicationContext)
        // v1.1.4 (bug #44): the world keep-alive service needs app context;
        // and on 13+ the ongoing notification needs POST_NOTIFICATIONS — an
        // ungranted permission is harmless (service still runs, just unseen).
        engine.appContext = applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 37)
        }
        // Audio: load the bundled soundfont off the main thread (a few MB of
        // assets + SF2 parse); idempotent, and the game queue tolerates it
        // arriving after the first packets (song fetch replays on arm).
        Thread({
            rs.lostcity.client377.game.sound.AudioEngine.initMusic(applicationContext)
        }, "lc377-audio-init").apply { isDaemon = true; start() }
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
