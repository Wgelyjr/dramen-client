package rs.lostcity.client377.shell.game

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import kotlin.math.hypot
import rs.lostcity.client377.shell.data.RightClickMode

/**
 * Touch → game input adapter (plan K10): translates raw touches into the same
 * semantic events the ported interface layer will consume (left click, right
 * click, camera drag, pinch zoom). Right-click is long-press by default;
 * two-finger tap is the alternative (plan §5.1).
 *
 * Today the events feed the shell's debug counters; from phase 5 they drive
 * the ported mouse state exactly like the TS client's `mouseClickX` path.
 * All coordinates arrive in view pixels; the consumer maps to the logical
 * 765x503 frame.
 */
class InputAdapter(
    private val onLeftClick: (x: Float, y: Float) -> Unit,
    private val onRightClick: (x: Float, y: Float) -> Unit,
    private val onDrag: (dx: Float, dy: Float) -> Unit,
    private val onPinch: (scale: Float) -> Unit,
    private val rightClickMode: () -> RightClickMode,
    private val onDragStart: (x: Float, y: Float) -> Unit = { _, _ -> },
    private val onPinchStart: () -> Unit = {},
    /**
     * Finger lift at (x,y) of the gesture that opened a context menu via
     * long-press. [moved] is true when the finger slid beyond the tap slop
     * after the long-press opened the menu: only then may the consumer
     * SELECT the row under the release point (slide-to-choose, user ask).
     * A plain in-place lift (moved=false) must leave the menu OPEN —
     * "removing the finger should not close the context menu" (user) —
     * and the menu is anchored AT the press point, so treating it as a
     * selection would always fire row 0.
     */
    private val onLongPressUp: (x: Float, y: Float, moved: Boolean) -> Unit = { _, _, _ -> },
    /** Finger moves AFTER a long-press opened a context menu (row hover). */
    private val onLongPressMove: (x: Float, y: Float) -> Unit = { _, _ -> },
) {

    var longPressMs: Long = DEFAULT_LONG_PRESS_MS
    var tapSlopPx: Float = DEFAULT_TAP_SLOP_PX
    var twoFingerMaxMs: Long = DEFAULT_TWO_FINGER_MS

    private val handler = Handler(Looper.getMainLooper())

    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var pointers = 0
    private var twoFingerDownTime = 0L
    private var twoFingerBaseDist = -1f

    private var pinched = false

    /**
     * Any second finger during this gesture sequence (v0.31.26): lifting
     * the second finger drops `pointers` to 1, so ACTION_UP could not see
     * the gesture had been multi-touch — a pinch ending in a quick lift
     * landed in the single-tap branch and fired a ghost tap.
     */
    private var sawMulti = false
    private var dragged = false
    private var longPressFired = false
    // Did the finger slide past tap slop AFTER the long-press opened the
    // menu? Only then does lifting the finger select a row (v0.31.23).
    private var longPressMoved = false

    /**
     * Pointer ids of the two fingers that started the current pinch (v0.31.9).
     * The Pixel panel produces GHOST contacts — a phantom second pointer at
     * 1300-1600 px from the real finger (live logcat `pinch base=346
     * dist=1644`), and single events where a contact teleports. Pinch zoom
     * therefore only ever reads the distance between the pair recorded at
     * POINTER_DOWN, and drops any event where that pair's spread jumps more
     * than [MAX_SPREAD_JUMP_PX] in one step (fingers cannot; ghosts do).
     * Everything else (camera, taps) keeps following real fingers, so a
     * pinch can still flow into a one-finger orbit.
     */
    private var pinchId0 = -1
    private var pinchId1 = -1
    private var lastPinchDist = -1f

    /** v0.31.8's blanket camera lock after a pinch — it punished the wrong
     * thing (a ghost "pinch" disabled a legitimate camera drag). Removed:
     * ghosts are now filtered at the source instead. */

    private val longPressRunnable = Runnable {
        if (pointers == 1 && !dragged && !longPressFired &&
            rightClickMode() == RightClickMode.LONG_PRESS
        ) {
            longPressFired = true
            onRightClick(downX, downY)
        }
    }

    fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pointers = 1
                sawMulti = false
                downX = e.x; downY = e.y; lastX = e.x; lastY = e.y
                downTime = SystemClock.uptimeMillis()
                dragged = false; longPressFired = false; pinched = false
                longPressMoved = false
                handler.removeCallbacks(longPressRunnable)
                if (rightClickMode() == RightClickMode.LONG_PRESS) {
                    handler.postDelayed(longPressRunnable, longPressMs)
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                pointers = e.pointerCount
                if (pointers >= 2) {
                    sawMulti = true
                    twoFingerDownTime = SystemClock.uptimeMillis()
                    twoFingerBaseDist = pointerDistance(e)
                    pinched = false
                    onPinchStart()
                    // A second finger cancels a pending long-press.
                    handler.removeCallbacks(longPressRunnable)
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (pointers >= 2 && e.pointerCount >= 2) {
                    // Pinch reads ONLY the recorded pointer pair (v0.31.9).
                    // Index 0/1 shuffle between events and the panel emits
                    // ghost contacts, so "distance of the first two pointers"
                    // was a lottery — that is the pinch-stop/camera-turn
                    // report. Establish (or re-establish) the pair from the
                    // first two live ids, then track that pair only.
                    var i0 = if (pinchId0 >= 0) e.findPointerIndex(pinchId0) else -1
                    var i1 = if (pinchId1 >= 0) e.findPointerIndex(pinchId1) else -1
                    if (i0 < 0 || i1 < 0) {
                        pinchId0 = e.getPointerId(0)
                        pinchId1 = e.getPointerId(1)
                        i0 = 0; i1 = 1
                        twoFingerBaseDist = pointerDistance(e)
                        lastPinchDist = twoFingerBaseDist
                        android.util.Log.i(
                            "LC377DBG",
                            "pinch pair ${pinchId0}+$pinchId1 base=$twoFingerBaseDist",
                        )
                    } else {
                        val dxP = e.getX(i0) - e.getX(i1)
                        val dyP = e.getY(i0) - e.getY(i1)
                        val dist = hypot(dxP, dyP)
                        // Ghost contacts teleport a pointer 1000+ px in one
                        // event; fingers cannot. Drop impossible steps and
                        // keep the last plausible spread as the reference.
                        if (lastPinchDist > 0f &&
                            kotlin.math.abs(dist - lastPinchDist) > MAX_SPREAD_JUMP_PX
                        ) {
                            android.util.Log.i(
                                "LC377DBG",
                                "pinch ghost: spread $lastPinchDist -> $dist dropped",
                            )
                        } else {
                            lastPinchDist = dist
                            if (twoFingerBaseDist > 24f) {
                                // v0.31.10: NO per-event clamp anymore (the
                                // old 0.8..1.25 "responsive" cap made every
                                // gesture a 25 % at most — ghost-era relic;
                                // ghosts are filtered above, and GameEngine
                                // clamps renderZoom to 0.8..4). Deadband 2 %
                                // so the first ~10 px of travel already zooms.
                                val scale = dist / twoFingerBaseDist
                                if (kotlin.math.abs(scale - 1f) > 0.02f) {
                                    pinched = true
                                    onPinch(scale)
                                }
                            }
                        }
                    }
                    // keep the drag anchor fresh while two-fingering: when one
                    // finger lifts, the single-pointer delta below is relative
                    // to this, not to the pre-pinch touch — without this the
                    // camera "spun" after every pinch (v0.31.6)
                    lastX = e.getX(i0); lastY = e.getY(i0)
                } else if (pointers == 1) {
                    val dx = e.x - lastX
                    val dy = e.y - lastY
                    lastX = e.x; lastY = e.y
                    if (!longPressFired && distance(e.x, e.y, downX, downY) > tapSlopPx) {
                        val wasDragging = dragged
                        dragged = true
                        if (!wasDragging) onDragStart(downX, downY)
                        handler.removeCallbacks(longPressRunnable)
                    }
                    if (longPressFired) {
                        // slide after the menu opened? past slop makes the
                        // eventual lift a selection (v0.31.23)
                        if (!longPressMoved && distance(e.x, e.y, downX, downY) > tapSlopPx) {
                            longPressMoved = true
                        }
                        onLongPressMove(e.x, e.y)
                    }
                    if (dragged && (dx != 0f || dy != 0f)) onDrag(dx, dy)
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                pointers = e.pointerCount - 1
                val liftedId = e.getPointerId(e.actionIndex)
                if (liftedId == pinchId0 || liftedId == pinchId1) {
                    // one of the pinch fingers left: the gesture is over; a
                    // later two-finger touch re-pairs from scratch
                    pinchId0 = -1; pinchId1 = -1
                    lastPinchDist = -1f; twoFingerBaseDist = -1f
                }
                if (pointers == 1) {
                    // re-anchor the drag on the finger that stayed down
                    val keep = if (e.actionIndex == 0) 1 else 0
                    lastX = e.getX(keep); lastY = e.getY(keep)
                    downX = lastX; downY = lastY
                }
            }

            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPressRunnable)
                pinchId0 = -1; pinchId1 = -1
                lastPinchDist = -1f; twoFingerBaseDist = -1f
                val upX = e.x
                val upY = e.y
                val heldMs = SystemClock.uptimeMillis() - downTime
                val wasMulti = sawMulti
                sawMulti = false
                pointers = 0

                when {
                    // long-press already opened the context menu: report the
                    // release so a slide-to-row can select it (v0.31.20);
                    // v0.31.23: only a SLIDE selects — an in-place lift
                    // leaves the menu open
                    !wasMulti && longPressFired -> onLongPressUp(upX, upY, longPressMoved)

                    wasMulti && rightClickMode() == RightClickMode.TWO_FINGER &&
                        !pinched && heldMs - twoFingerDownTime <= twoFingerMaxMs &&
                        distance(upX, upY, downX, downY) <= tapSlopPx * 2 ->
                        onRightClick(upX, upY)

                    !wasMulti && !dragged && !longPressFired &&
                        heldMs < longPressMs &&
                        distance(upX, upY, downX, downY) <= tapSlopPx ->
                        onLeftClick(upX, upY)
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressRunnable)
                pointers = 0
                sawMulti = false
                pinchId0 = -1; pinchId1 = -1
                lastPinchDist = -1f; twoFingerBaseDist = -1f
            }
        }
        return true
    }

    private fun pointerDistance(e: MotionEvent): Float {
        val dx = e.getX(0) - e.getX(1)
        val dy = e.getY(0) - e.getY(1)
        return hypot(dx, dy)
    }

    private fun distance(x0: Float, y0: Float, x1: Float, y1: Float): Float =
        hypot(x0 - x1, y0 - y1)

    companion object {
        const val DEFAULT_LONG_PRESS_MS = 450L
        const val DEFAULT_TAP_SLOP_PX = 60f
        const val DEFAULT_TWO_FINGER_MS = 400L

        /** Max plausible one-event change of the pinch finger spread (px).
         * A fast pinch moves ~10 px/event at 120 Hz; panel ghosts jump
         * 1000+. Events beyond this are dropped, not re-based (v0.31.9). */
        const val MAX_SPREAD_JUMP_PX = 150f
    }
}
