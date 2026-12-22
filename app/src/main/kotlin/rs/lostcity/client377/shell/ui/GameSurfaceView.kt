package rs.lostcity.client377.shell.ui

import android.content.Context
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import rs.lostcity.client377.shell.game.GameEngine

/**
 * SurfaceView host for the game frame. Touch is routed to the engine's input
 * adapter; the surface lifecycle drives the render thread (plan K2/K3).
 */
class GameSurfaceView(
    context: Context,
    private val engine: GameEngine,
) : SurfaceView(context) {

    init {
        holder.addCallback(
            object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    engine.attachSurface(holder.surface)
                }

                override fun surfaceChanged(
                    holder: SurfaceHolder,
                    format: Int,
                    width: Int,
                    height: Int,
                ) {
                    engine.surfaceResized(width, height)
                }

                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    engine.detachSurface()
                }
            },
        )
        isFocusable = true
        isFocusableInTouchMode = true
        // v0.28.12: the game surface is full-bleed, so canvas-drawn HUD text
        // (world status line, chat echo) needs the bar/cutout insets to stay
        // clear of the notch and gesture pill.
        // v1.2.0: all four edges — a landscape notch sits left/right, and the
        // notch-dodge option consumes these via GameEngine's safe-rect helper.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
            val type = androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout()
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                val bars = insets.getInsets(type)
                engine.contentTopInset = bars.top
                engine.contentBottomInset = bars.bottom
                engine.contentLeftInset = bars.left
                engine.contentRightInset = bars.right
            } else {
                @Suppress("DEPRECATION")
                engine.contentTopInset = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                engine.contentBottomInset = insets.systemWindowInsetBottom
                @Suppress("DEPRECATION")
                engine.contentLeftInset = insets.systemWindowInsetLeft
                @Suppress("DEPRECATION")
                engine.contentRightInset = insets.systemWindowInsetRight
            }
            insets
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        return engine.input.onTouchEvent(event)
    }
}
