package rs.lostcity.client377.shell.game

import rs.lostcity.client377.shell.GameLog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.view.Surface
import androidx.lifecycle.ViewModel
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.floor
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import rs.lostcity.client377.shell.data.RightClickMode
import rs.lostcity.client377.shell.fold.HingeAxis
import rs.lostcity.client377.shell.fold.LayoutMath
import rs.lostcity.client377.shell.fold.LayoutProfile
import rs.lostcity.client377.shell.fold.PostureInfo
import rs.lostcity.client377.shell.fold.toLayout
import rs.lostcity.client377.shell.net.ProbeResult
import rs.lostcity.client377.shell.net.WorldProbe

enum class EngineStatus { DISCONNECTED, CONNECTING, CONNECTED, FAILED }

/** Input debug counters; replaced by real mouse-state plumbing in phase 5. */
data class InputStats(
    val taps: Int = 0,
    val presses: Int = 0,
    val drags: Int = 0,
    val pinches: Int = 0,
    val fps: Int = 0,
)

/**
 * The retained game engine (plan §6): owns the render surface, the world
 * WebSocket and the input pipeline, and survives configuration changes
 * (fold/unfold) so a posture change never drops the session.
 *
 * Shell rule: no game logic here — this is lifecycle, plumbing and the
 * placeholder frame. Ported client code arrives in `:core` modules.
 */
class GameEngine : ViewModel() {

    val status = MutableStateFlow(EngineStatus.DISCONNECTED)
    val probe = MutableStateFlow<ProbeResult?>(null)

    /**
     * v1.2.0: why the last login did not work (rejected code text from
     * `LoginResult.describeCode`, connect failure, …). Surfaced ON the login
     * screen (TS client's red `loginMes1`) instead of vanishing with the
     * debug canvas label. Cleared when a new attempt starts / on success.
     */
    val lastLoginFailure = MutableStateFlow<String?>(null)

    /** v1.2.0: current login/connect step for the form's progress row. */
    val loginStep = MutableStateFlow<String?>(null)

    /**
     * v1.2.0 classic login: the 765×503 title backdrop (title.dat + titlebox
     * through the ported Pix2D pipeline) + the `titlebutton` sprite, prepared
     * by [warmUp] when the classic screen is enabled. Null until ready — the
     * shell keeps showing the modern form and flips over instantly.
     */
    val classicTitle = MutableStateFlow<Bitmap?>(null)
    val classicTitleButton = MutableStateFlow<Bitmap?>(null)
    val classicTitleJag = MutableStateFlow<rs.lostcity.client377.game.io.JagFile?>(null)
    val stats = MutableStateFlow(InputStats())
    val profile = MutableStateFlow(LayoutProfile.PHONE_PORTRAIT)
    val posture = MutableStateFlow(PostureInfo())

    /** Set from the UI; consumed by exclusion rects. Volatile: read on render thread. */
    @Volatile var hingeRect: Rect? = null
    @Volatile var keepAwake = true
    @Volatile var showFps = false

    /** v1.2.0: HUD keeps clear of bars/cutout (settings mirror). When off the
     * canvas HUD uses the raw viewport (edge-to-edge chrome, user's call). */
    @Volatile var notchDodge = true

    /** v1.2.0: floating minimap dock side (settings mirror). */
    @Volatile var minimapSide: rs.lostcity.client377.shell.data.MinimapSide =
        rs.lostcity.client377.shell.data.MinimapSide.RIGHT

    /** v0.32.8: mirrors the hidden "debug tools" setting; gates the zone
     * readout + the placeholder's engineering readout (off by default). */
    @Volatile var showDebugOverlay = false

    /** Settings mirror; applied live to the running world loop (v0.31.1). */
    @Volatile var hideRoofs = false
        set(value) {
            field = value
            worldLoop?.hideRoofs = value
        }

    /**
     * v1.1.4 (bug #44): "Stay connected in background". When on and a world
     * session is live, [WorldKeepAliveService] runs so Android neither
     * freezes the process nor restricts its network while backgrounded,
     * keeping the world socket alive. [appContext] is wired by MainActivity;
     * without it the keep-alive silently stays off (pre-world states).
     */
    @Volatile var appContext: android.content.Context? = null
    @Volatile var keepConnected = true
        set(value) {
            field = value
            syncKeepAlive()
        }
    @Volatile private var worldActive = false

    private fun syncKeepAlive() {
        val ctx = appContext ?: return
        val intent = android.content.Intent(ctx, WorldKeepAliveService::class.java)
        if (keepConnected && worldActive) {
            // Android 12+ rejects FGS starts from the background; every call
            // site here is foreground (login UI, resume-time reconnect), but
            // a miss must never take the game down.
            runCatching { ctx.startForegroundService(intent) }
        } else {
            runCatching { ctx.stopService(intent) }
        }
    }
    @Volatile var rightClickMode: RightClickMode = RightClickMode.LONG_PRESS

    val input = InputAdapter(
        onLeftClick = { x, y ->
            stats.value = stats.value.copy(taps = stats.value.taps + 1)
            // v0.31.41 (user: "droplet should not show when minimap is
            // tapped"): the generic touch ring is a WORLD-tap affordance;
            // suppress it (and the minimap's own "Walk here" one) when the
            // press lands on the minimap widget.
            if (minimapRect?.contains(x, y) != true) noteTouch(x, y, null)
            val menu = worldMenu
            val dmenu = dockMenu
            if (menu.isNotEmpty()) {
                // menu open: the tap chooses a row or dismisses (consumed)
                val row = menuRowAt(x, y)
                worldMenuHot = -1
                worldMenu = emptyList()
                val loop = worldLoop
                if (row != null && loop != null) {
                    noteTouch(x, y, row.label.replace(TAG_COLOUR, ""))
                    scope.launch(kotlinx.coroutines.Dispatchers.Default) { loop.runMenuItem(row) }
                }
            } else if (dmenu.isNotEmpty()) {
                val row = dockMenuRowAt(x, y)
                val label = dmenu.getOrNull(row ?: -1)
                dockMenu = emptyList()
                dockMenuRect = null
                if (row != null) {
                    noteTouch(x, y, label?.replace(TAG_COLOUR, ""))
                    // (label like "Drop …" / "Use …" paints red via hot flag)
                    val loop = worldLoop
                    scope.launch(kotlinx.coroutines.Dispatchers.Default) { loop?.panelItemMenu(row, label) }
                }
            } else {
                // Mobile cancel (TS right-click equivalent): a tap outside
                // the 3D viewport while an action is armed (spell target /
                // Use-held) disarms it instead of acting (user rule). It
                // wins over the dock: an armed tap never switches tabs.
                val loop = worldLoop
                val st = loop?.ifaces
                val armed =
                    st != null && worldDst?.contains(x, y) != true &&
                        (st.targetMode || st.usedItemName != null)
                if (armed && st != null) {
                    val kind = if (st.targetMode) st.targetOp else "Use"
                    st.clearTarget()
                    st.clearHeldItem()
                    noteTouch(x, y, "Cancel $kind")
                } else if (minimapTap(x, y)) {
                    // consumed: walk from the minimap (TS minimap click)
                } else if (!dockTap(x, y)) {
                    // A tap on the docked dialogue's option rows presses the
                    // interface button (modal-logical remap); anything else in
                    // the box falls through to click-to-continue.
                    if (dlgChatTap(x, y)) {
                        noteTouch(x, y, "Dialog option")
                    } else if (dialogAt(x, y)) {
                        // click-to-continue, but ONLY inside the chat window
                        // the dialogue draws in (v0.31.41 user rule; TS modals
                        // own their own rect, never the whole screen).
                        if (loop?.resumeDialogClick() != true) worldTap(x, y, long = false)
                    } else {
                        // Outside the dialogue's window: a tap on the live
                        // world walks (TS click→tryMove→MOVE_GAMECLICK)
                        // through the world letterbox rect.
                        worldTap(x, y, long = false)
                    }
                }
            }
        },
        onRightClick = { x, y ->
            stats.value = stats.value.copy(presses = stats.value.presses + 1)
            // No droplet when the long-press opens the context menu (user):
            // the finger is a menu handle, not a touch marker.
            // long-press over the dock item slot opens its option menu; over
            // the world it opens the click menu (TS right-click)
            // v0.31.28 (user: "taps go through the minimap"): the minimap
            // floats over the full-bleed world, and a finger that lingers
            // past the long-press time used to open the context menu of the
            // WORLD behind the widget. The widget takes the press and walks
            // (same intent as the tap; TS minimap has no right-click).
            if (!minimapTap(x, y)) {
                val dl = dockLongPress(x, y)
                if (!dl) worldTap(x, y, long = true)
            }
        },
        onLongPressUp = { x, y, moved ->
            // v0.31.23 (user: "removing the finger should not close the
            // context menu"): the menu is anchored AT the press point, so a
            // plain in-place lift would always land on row 0 — it must be a
            // no-op and the menu stays open for a follow-up tap. Only a
            // slide (finger past slop) turns the lift into a selection; a
            // slide that ends off-row also leaves the menu open.
            worldMenuHot = -1
            if (moved) {
                val menu = worldMenu
                if (menu.isNotEmpty()) {
                    val row = menuRowAt(x, y)
                    val loop = worldLoop
                    if (row != null && loop != null) {
                        worldMenu = emptyList()
                        noteTouch(x, y, row.label.replace(TAG_COLOUR, ""))
                        scope.launch(kotlinx.coroutines.Dispatchers.Default) { loop.runMenuItem(row) }
                    }
                } else if (dockMenu.isNotEmpty()) {
                    val row = dockMenuRowAt(x, y)
                    if (row != null) {
                        val label = dockMenu.getOrNull(row)
                        dockMenu = emptyList()
                        dockMenuRect = null
                        val loop = worldLoop
                        noteTouch(x, y, label?.replace(TAG_COLOUR, ""))
                        scope.launch(kotlinx.coroutines.Dispatchers.Default) { loop?.panelItemMenu(row, label) }
                    }
                }
            }
        },
        onLongPressMove = { x, y ->
            // slide hover: highlight the row under the finger (user ask)
            worldMenuHot = if (worldMenu.isEmpty()) -1 else menuRowIndexOf(x, y)
        },
        onDrag = { dx, dy ->
            stats.value = stats.value.copy(drags = stats.value.drags + 1)
            val loop = worldLoop
            when {
                dragInPanel && loop != null -> {
                    // v1.1.3 (user: "scroll in quest menu is inverted"):
                    // the panel path used the old thumb-drag sign — the
                    // content moved OPPOSITE the finger. Panels are content
                    // under the finger, so scroll natural like the modals
                    // (v0.31.35): pull DOWN → earlier rows. The 2x gain and
                    // panel-scale correction stay.
                    val dyIf = dy * 2f / dockPanelScale.coerceAtLeast(0.5f)
                    loop.panelScroll((-dyIf).toInt())
                }
                dragInModal && loop != null -> {
                    // Drag started inside the bank grid: scroll the modal
                    // layer (surface px → interface px, same 2× gain).
                    // v0.31.35 (user: "scrolling is inverted"): NEGATIVE —
                    // natural touch scroll, content follows the finger
                    // (pull DOWN → earlier rows, thumb up), unlike the
                    // dock's thumb-drag convention.
                    val dst = worldDst
                    val scale = if (dst != null && dst.height() > 0f) loop.viewHeight / dst.height() else 1f
                    loop.interfaceModalScroll((-dy * scale * 2f).toInt())
                }
                // drag orbits the camera ONLY when it starts on the world —
                // a swipe over the dock must never pan the viewpoint
                dragInWorld -> worldLoop?.camera?.orbit(dx, dy)
            }
        },
        onPinch = { scale ->
            stats.value = stats.value.copy(pinches = stats.value.pinches + 1)
            renderZoom = (pinchBase * scale).coerceIn(0.8f, 4f)
            lastPinchAt = android.os.SystemClock.elapsedRealtime()
        },
        rightClickMode = { rightClickMode },
        onDragStart = { x, y ->
            dragInPanel = dockPanelRect?.contains(x, y) == true
            dragInModal = false
            if (!dragInPanel) {
                // v0.31.34 (user: "swiping does not scroll the bank
                // interface"): a drag that starts inside a scrollable layer
                // of the open main modal scrolls that layer, not the camera.
                val vc = viewCoordsAt(x, y)
                val loop = worldLoop
                if (vc != null && loop != null && loop.ifaces != null &&
                    loop.interfaceScrollStart(vc.first, vc.second)
                ) {
                    dragInModal = true
                }
            }
            // v0.31.28: a drag that starts ON the minimap must not orbit the
            // camera (the full-bleed world reaches under the widget).
            dragInWorld = worldDst?.contains(x, y) == true &&
                minimapRect?.contains(x, y) != true && !dragInModal
        },
        onPinchStart = {
            pinchBase = renderZoom
            lastPinchAt = android.os.SystemClock.elapsedRealtime()
        },
    )

    // ---- dock interface layer (docs/android-ui-plan.md S1/S5) -------------

    private val dock = DockRenderer()

    /** Tab-slot rects (slot index → surface rect) written by the render thread. */
    @Volatile var dockTabRects: Array<RectF?> = arrayOfNulls(15)
        private set

    /** Selected-panel rect on the surface + panel px → surface px scale. */
    @Volatile var dockPanelRect: RectF? = null
        private set
    @Volatile var dockPanelScale: Float = 1f
    /** Crop offsets of the panel bitmap in raw interface px (tap remap). */
    @Volatile var dockPanelOffX = 0
    @Volatile var dockPanelOffY = 0
        private set

    /** Quick-strip inventory slot rects (slot → surface rect). */
    @Volatile var dockQuickRects: List<Pair<Int, RectF>> = emptyList()
        private set

    /** Item option menu over the dock (labels in TS menu order). */
    @Volatile var dockMenu: List<String> = emptyList()
        private set
    @Volatile var dockMenuRect: RectF? = null
        private set

    /** True while a drag started inside the panel (routes scroll vs orbit). */
    private var dragInPanel = false

    /** True while a drag started on a scrollable modal layer (bank grid). */
    private var dragInModal = false

    /** True while a drag started on the world viewport (only those orbit). */
    private var dragInWorld = false

    private fun dockMenuRowAt(x: Float, y: Float): Int? {
        val rect = dockMenuRect ?: return null
        val items = dockMenu
        if (x < rect.left || x > rect.right || y < rect.top || y > rect.bottom) return null
        return ((y - rect.top) / menuRowH).toInt().takeIf { it in items.indices }
    }

    /** Tab tap → client-side tab switch (TS activeIcon + TUT_CLICKSIDE). */
    private fun selectTab(st: rs.lostcity.client377.game.client.InterfaceState, slot: Int) {
        st.activeIcon = slot
        st.overSideComId = -1 // tab switch drops any panel info popup
        st.bump()
        st.sendTutClickSide(slot)
    }

    /**
     * Rail tabs repurposed for the touch shell (the engine tabs they replace
     * — logout confirm panel, music — carry nothing on a small screen):
     * tap counts observed by the game screen to open chat / confirm logout.
     */
    val chatTap = MutableStateFlow(0)
    val logoutTap = MutableStateFlow(0)

    /**
     * Dock tap routing (rails → quick strip → panel). Consumed taps return
     * true so the world never sees them.
     */
    private fun dockTap(x: Float, y: Float): Boolean {
        val loop = worldLoop ?: return false
        val st = loop.ifaces ?: return false
        dockTabRects.forEachIndexed { slot, r ->
            if (r != null && r.contains(x, y)) {
                when (slot) {
                    CHAT_TAB -> {
                        chatTap.value = chatTap.value + 1
                        return true
                    }
                    LOGOUT_TAB -> {
                        logoutTap.value = logoutTap.value + 1
                        return true
                    }
                }
                // v0.31.27 wide layout (user spec): tapping the already-open
                // rail hides the popup ("tap inventory again to hide the
                // shared space"). Portrait keeps the always-open plate.
                if (rs.lostcity.client377.shell.fold.LayoutMath.isWideLayout(surfaceW, surfaceH)) {
                    if (widePopupSlot == slot) {
                        widePopupSlot = -1
                        st.activeIcon = -1
                        st.overSideComId = -1
                        st.bump()
                        dockPanelRect = null
                        return true
                    }
                    widePopupSlot = slot
                }
                selectTab(st, slot)
                return true
            }
        }
        for ((slot, r) in dockQuickRects) {
            if (r.contains(x, y)) {
                // Tap = top-level action (TS left-click); the option menu
                // belongs to the long press (dockLongPress).
                scope.launch(kotlinx.coroutines.Dispatchers.Default) {
                    loop.panelQuickUse(slot)
                }
                return true
            }
        }
        val pr = dockPanelRect ?: return false
        if (!pr.contains(x, y)) return false
        dockMenu = emptyList()
        val scale = dockPanelScale
        val px = Math.round((x - pr.left) / scale) + dockPanelOffX
        val py = Math.round((y - pr.top) / scale) + dockPanelOffY
        scope.launch(kotlinx.coroutines.Dispatchers.Default) {
            val labels = loop.panelTap(px, py)
            if (labels != null && labels.isNotEmpty()) showDockMenu(pr, labels, x, y) else if (
                loop.resumeDialogClick()
            ) {
                noteTouch(x, y, "Continue")
            }
        }
        return true
    }

    /** Long-press over a panel inventory slot → that slot's option menu. */
    private fun dockLongPress(x: Float, y: Float): Boolean {
        val loop = worldLoop ?: return false
        val st = loop.ifaces ?: return false
        st // presence check; panel geometry below
        val pr = dockPanelRect
        pr ?: return false
        if (pr.contains(x, y)) {
            val scale = dockPanelScale
            val px = Math.round((x - pr.left) / scale) + dockPanelOffX
            val py = Math.round((y - pr.top) / scale) + dockPanelOffY
            scope.launch(kotlinx.coroutines.Dispatchers.Default) {
                val labels = loop.panelMenuAt(px, py)
                if (labels != null && labels.isNotEmpty()) showDockMenu(pr, labels, x, y)
            }
            return true
        }
        for ((slot, r) in dockQuickRects) {
            if (r.contains(x, y)) {
                scope.launch(kotlinx.coroutines.Dispatchers.Default) {
                    val com = loop.panelInvCom() ?: return@launch
                    val labels = st.runItemMenuLabels(com, slot)
                    if (labels.isNotEmpty()) {
                        st.pressedCom = com.id
                        st.pressedSlot = slot
                        showDockMenu(pr, labels, x, y)
                    }
                }
                return true
            }
        }
        return false
    }

    private fun showDockMenu(@Suppress("UNUSED_PARAMETER") pr: RectF, labels: List<String>, ax: Float, ay: Float) {
        // Anchor at the finger like the world menu; the same rect drives both
        // drawing and hit-testing, so they can never drift apart.
        // v0.31.36 (user: "the context menu should stretch to fit content"):
        // width follows the longest label instead of a fixed 420px box.
        val w = menuWidthFor(labels, surfaceW - 16f)
        val h = labels.size * menuRowH + 4f
        val left = ax.coerceIn(8f, (surfaceW - w - 8f).coerceAtLeast(8f))
        val topP = ay.coerceIn(8f, (surfaceH - h - 8f).coerceAtLeast(8f))
        // v1.2.0: never under the floating minimap (same rule as the world menu).
        dockMenuRect = clearingMenuRect(left, topP, w, h)
        dockMenu = labels
    }

    /**
     * The open world click menu (TS minimenu): rows + the box in surface
     * pixels the render thread draws / input hit-tests against.
     */
    @Volatile var worldMenu: List<rs.lostcity.client377.game.client.GameLoop.WorldMenuItem> = emptyList()
        private set
    @Volatile var worldMenuRect: android.graphics.RectF? = null
        private set

    /**
     * Row index under the finger while slide-choosing a long-press menu
     * (-1 = none). Volatile: written on the UI thread, read by the renderer.
     */
    @Volatile var worldMenuHot = -1
        private set

    /**
     * Dismiss the open world popup (MIN-12: the BACK gesture pops it first,
     * like a click-away, before ever considering leaving the world).
     */
    fun closeWorldMenu() {
        worldMenu = emptyList()
        worldMenuRect = null
        worldMenuHot = -1
    }

    /** Row height of the drawn menu (surface px) — shared draw/hit geometry. */
    private val menuRowH = 56f

    /**
     * Measurement paint matching the renderer's `menuTextPaint` (32px
     * monospace) — used to size the context menu box to its content
     * (v0.31.36, user: "right click context menu should stretch to fit
     * content — currently text can spill out").
     */
    private val menuMeasure = android.graphics.Paint().apply {
        textSize = 32f
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.NORMAL)
    }

    /** Menu width fitting the longest (colour-tag-stripped) label + padding. */
    private fun menuWidthFor(labels: List<String>, maxW: Float): Float {
        var tw = 0f
        for (l in labels) tw = maxOf(tw, menuMeasure.measureText(l.replace(TAG_COLOUR, "")))
        return (tw + 44f).coerceIn(240f, maxOf(240f, maxW))
    }

    /**
     * v1.2.0: a menu box nudged clear of the floating minimap (it draws on
     * top and its taps win): below it, else above, else as-opened.
     * LayoutMath.shiftClearing — unit-tested for the geometry.
     */
    private fun clearingMenuRect(left: Float, top: Float, w: Float, h: Float): RectF {
        val box = RectF(left, top, left + w, top + h)
        val map = minimapRect ?: return box
        val f = rs.lostcity.client377.shell.fold.LayoutMath.shiftClearing(
            rs.lostcity.client377.shell.fold.FloatRect(box.left, box.top, box.right, box.bottom),
            rs.lostcity.client377.shell.fold.FloatRect(map.left, map.top, map.right, map.bottom),
            surfaceH.toFloat(),
        )
        return RectF(f.left, f.top, f.right, f.bottom)
    }

    /** Row index (or -1) the surface point (x,y) covers in the open menu. */
    private fun menuRowIndexOf(x: Float, y: Float): Int {
        val rect = worldMenuRect ?: return -1
        val items = worldMenu
        if (x < rect.left || x > rect.right || y < rect.top || y > rect.bottom) return -1
        return ((y - rect.top) / menuRowH).toInt().takeIf { it in items.indices } ?: -1
    }

    /** Which menu row the surface point (x,y) hits, or null. */
    private fun menuRowAt(x: Float, y: Float): rs.lostcity.client377.game.client.GameLoop.WorldMenuItem? {
        val rect = worldMenuRect ?: return null
        val items = worldMenu
        if (x < rect.left || x > rect.right || y < rect.top || y > rect.bottom) return null
        val row = ((y - rect.top) / menuRowH).toInt()
        return items.getOrNull(row)
    }

    /** Map a surface touch to render coords and open the menu (long) or walk. */
    /** Minimap tap → walk (TS minimap click); consumed when inside. */
    private fun minimapTap(
        x: Float,
        y: Float,
    ): Boolean {
        val r = minimapRect ?: return false
        if (!r.contains(x, y)) return false
        // v0.31.27 (user): every tap inside the widget walks — off-dial
        // corners (incl. the compass square outside the oval) project to the
        // dial edge as a bearing (GameLoop.minimapTap clamps).
        val loop = worldLoop ?: return true
        val sx = (x - r.left) * rs.lostcity.client377.game.client.MiniMap.FRAME_W / r.width()
        val sy = (y - r.top) * rs.lostcity.client377.game.client.MiniMap.FRAME_H / r.height()
        // v0.31.41: no droplet here — the red destination flag on the dial
        // (and the walk itself) is the feedback for a minimap tap.
        scope.launch(kotlinx.coroutines.Dispatchers.Default) { loop.minimapTap(sx, sy) }
        return true
    }

    private fun worldTap(x: Float, y: Float, long: Boolean) {        val loop = worldLoop
        val dst = worldDst
        if (loop == null || dst == null || dst.width() <= 0f || dst.height() <= 0f) return
        // v0.31.35: zoom-in crops the WORLD inside the frame (GameLoop
        // .renderZoom) so the interface overlay stays pixel-fixed. Screen
        // → INTERFACE px is the plain dst stretch; picking WORLD entities
        // must still undo the world crop (the visible window is the centre
        // vw/z of the scene).
        val vw = loop.viewWidth
        val vh = loop.viewHeight
        val z = if (renderZoom > 1.01f) renderZoom else 1f
        val cw = vw / z
        val ch = vh / z
        val ix = ((x - dst.left) / dst.width() * vw).toInt()
        val iy = ((y - dst.top) / dst.height() * vh).toInt()
        val wx = ((x - dst.left) / dst.width() * cw + (vw - cw) / 2f).toInt()
        val wy = ((y - dst.top) / dst.height() * ch + (vh - ch) / 2f).toInt()
        if (ix !in 0 until vw || iy !in 0 until vh) {
            android.util.Log.i("LC377DBG", "tap drop ($x,$y) dst=$dst -> ($ix,$iy) v=$vw x $vh")
            return
        }
        scope.launch(kotlinx.coroutines.Dispatchers.Default) {
            if (!long) {
                // interface layer first (dialogs, modals, tutorial overlay):
                // a consumed tap must not walk (TS modal priority)
                val modal = loop.mainModalRoot()
                val consumed = loop.ifaces != null && loop.interfaceTap(ix, iy) != null
                if (consumed && modal != null) {
                    android.util.Log.i("LC377DBG", "tap swallowed by mainModal id=${loop.ifaces?.mainModalId} at $ix,$iy")
                }
                val items = loop.menuAt(wx, wy)
                if (consumed) return@launch
                // Mobile default: a tap on something interactive performs its
                // default action immediately (the entity's PRIMARY scripted op:
                // "Talk-to", not the menu's top row which is op5); only empty
                // ground walks. Long-press still opens the full menu.
                val act = primaryTapAction(items)
                if (act != null) {
                    noteTouch(x, y, act.label.replace(TAG_COLOUR, ""))
                    loop.runMenuItem(act)
                } else if (loop.ifaces?.targetMode == true && items.isEmpty()) {
                    // armed spell on empty ground: TS suppresses Walk here
                    // (addWorldOptions guard) — a miss must not walk away
                } else {
                    noteTouch(x, y, "Walk here")
                    loop.tapToWalk(wx, wy)
                }
                return@launch
            }
            val modal = loop.ifaces?.let { loop.interfaceLongPress(ix, iy) }
            if (modal != null) {
                // v0.31.34 (user: "right clicks go through the bank"): the
                // interface layer owns every press over an open main modal —
                // a filled grid slot opens its option menu (executed through
                // the same pressedCom path as the dock menu), dead space is
                // simply consumed. No world menu under the window.
                if (modal.isNotEmpty()) {
                    showDockMenu(RectF(), modal, x, y)
                }
                return@launch
            }
            val items = loop.menuAt(wx, wy, alsoGroundOnTile = true)
            if (items.isEmpty()) return@launch // world still loading: nothing to pick
            if (items.size <= 1) {
                // nothing but "Walk here": walk directly (mobile shortcut).
                // TS closes the open popup on a new click BEFORE acting — a
                // stale drawn menu over a fresh action read as "menu that
                // never dismisses" in the quest run (v0.32.2).
                worldMenu = emptyList()
                worldMenuRect = null
                noteTouch(x, y, items.first().label.replace(TAG_COLOUR, ""))
                loop.runMenuItem(items.first())
                return@launch
            }
            // clamp the box inside the world frame; v0.31.36 (user): the box
            // STRETCHES to fit the longest label (was a fixed ≤460px width
            // that clipped "Examine …" style rows).
            val w = menuWidthFor(items.map { it.label }, dst.width() * 0.9f)
            var left = x
            val top = y
            if (left + w > dst.right) left = dst.right - w
            // v1.2.0: never open under the floating minimap — the map draws
            // last and its taps win, so a menu row it covered was untappable
            // (the "menus covered by the minimap" report).
            worldMenuRect = clearingMenuRect(left, top, w, items.size * menuRowH + 4f)
            worldMenuHot = -1
            // TS draws menu row `menuNumEntries - 1` at the TOP of the popup
            // (row 0 at the bottom); render the same way so the top row is the
            // left-click default the single tap would have run.
            worldMenu = items.asReversed()
        }
    }

    /**
     * Surface px → interface view px for drag routing (v0.31.35: the pixel
     * frame's interface layer is never zoom-cropped — GameLoop applies the
     * world crop inside the frame — so the mapping is the plain dst
     * stretch); null outside the view.
     */
    private fun viewCoordsAt(x: Float, y: Float): Pair<Int, Int>? {
        val loop = worldLoop ?: return null
        val dst = worldDst ?: return null
        if (dst.width() <= 0f || dst.height() <= 0f) return null
        val vw = loop.viewWidth
        val vh = loop.viewHeight
        val vx = ((x - dst.left) / dst.width() * vw).toInt()
        val vy = ((y - dst.top) / dst.height() * vh).toInt()
        return if (vx in 0 until vw && vy in 0 until vh) vx to vy else null
    }

    /**
     * Default action for a single world tap = the engine's left-click default
     * EXACTLY: TS runs `doAction(menuNumEntries - 1)` — the LAST row of the
     * Examine-bubbled menu, i.e. the PRIMARY (op1) row of the FRONTMOST
     * picked entity (`menuAt` returns rows in TS order, where index 0 draws
     * at the bottom and the last row on top). Tapping an NPC in front of a
     * tree therefore talks to the NPC, not the tree — the old "first
     * actionable row" rule auto-ran the FARTHEST entity's op, one source of
     * the "client actions inconsistent" report. A WALK/Examine last row
     * means "no actionable default" (Examine never acts; walk walks).
     */
    private fun primaryTapAction(
        items: List<rs.lostcity.client377.game.client.GameLoop.WorldMenuItem>,
    ): rs.lostcity.client377.game.client.GameLoop.WorldMenuItem? = items.lastOrNull()?.let {
        if (it.action == rs.lostcity.client377.game.client.GameLoop.WorldAction.WALK ||
            it.label.contains("Examine")
        ) {
            null
        } else {
            it
        }
    }

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate +
            // Surface failures in world coroutines in logcat instead of
            // killing the process (startWorld handles its own errors).
            kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
                GameLog.e("LC377", "shell coroutine failed", e)
            },
    )
    private val httpClient: OkHttpClient by lazy { WorldProbe.defaultClient() }

    /**
     * Title-screen pre-warm of [server]: pays the OkHttp cold start and one
     * round-trip (jag checksums) while the user reads the title, so the Play
     * tap logs in on a warm path. The checksums are cached for [startWorld].
     */
    fun warmUp(server: String, fetchTitleArt: Boolean = false, cacheDir: java.io.File? = null) {
        val host = WorldProbe.authority(server)
        if (host.isBlank()) return
        // v1.2.0: the classic login also wants the `title` jag; that fetch is
        // host-scoped on its own so a later toggle re-warms without redoing
        // the checksum round-trip.
        if (fetchTitleArt && classicTitle.value == null && cacheDir != null) {
            prepareClassicTitle(server, cacheDir)
        }
        if (warmedHost == host) return
        warmedHost = host
        scope.launch(Dispatchers.IO) {
            runCatching {
                rs.lostcity.client377.game.net.LoginSession.fetchJagChecksum(host, WorldProbe.secure(server))
            }.onSuccess {
                if (it.size == 9) warmedCrcs = it to host
            }.onFailure { warmedHost = null }
        }
    }

    /**
     * v1.2.0 classic login: fetch ONLY the `title` master jag (crc-checked,
     * disk-cached exactly like the world's masters dir) and compose the
     * 765×503 backdrop + the `titlebutton` sprite through the ported Pix2D
     * pipeline. Errors are silent — the shell just keeps the modern screen.
     */
    private fun prepareClassicTitle(server: String, cacheDir: java.io.File) {
        val base = WorldProbe.httpBase(server)
        if (base.isBlank()) return
        scope.launch(Dispatchers.IO) {
            try {
                val host = WorldProbe.authority(server)
                val scoped = cacheDir.resolve(host.replace(':', '_').replace(Regex("[^A-Za-z0-9._-]"), "_"))
                val masters = java.io.File(scoped, "masters").apply { mkdirs() }
                val crcs = rs.lostcity.client377.game.net.CacheBootstrap.fetchCrcs(httpClient, base)
                val master = rs.lostcity.client377.game.net.CacheBootstrap.fetchMaster(
                    httpClient, base, "title", 1, crcs[1],
                    java.io.File(masters, "master-title-1.bin"),
                )
                val jag = master.jagFile
                classicTitleJag.value = jag
                var jp: IntArray? = null
                var jw = 0
                var jh = 0
                val jpeg = jag.read("title.dat")
                if (jpeg != null) {
                    val src = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
                    if (src != null) {
                        jw = src.width
                        jh = src.height
                        jp = IntArray(jw * jh).also { src.getPixels(it, 0, jw, 0, 0, jw, jh) }
                        src.recycle()
                    }
                }
                val px = rs.lostcity.client377.game.graphics.TitlePreview.renderBackdrop(jag, jp, jw, jh)
                val argb = IntArray(px.size) { px[it] or 0xff000000.toInt() }
                classicTitle.value = Bitmap.createBitmap(
                    argb, rs.lostcity.client377.game.graphics.TitlePreview.WIDTH,
                    rs.lostcity.client377.game.graphics.TitlePreview.HEIGHT,
                    Bitmap.Config.ARGB_8888,
                )
                classicTitleButton.value = runCatching {
                    val btn = rs.lostcity.client377.game.graphics.Pix8.depack(jag, "titlebutton")
                    val out = IntArray(btn.wi * btn.hi) { i ->
                        val c = btn.bpal.getOrElse(btn.data[i].toInt() and 0xff) { 0 }
                        // index 0 = the classic transparent pen
                        if ((btn.data[i].toInt() and 0xff) == 0) 0 else c or 0xff000000.toInt()
                    }
                    Bitmap.createBitmap(out, btn.wi, btn.hi, Bitmap.Config.ARGB_8888)
                }.getOrNull()
                GameLog.i("LC377", "classic title art ready (${master.rawBytes / 1024} KB jag)")
            } catch (e: Exception) {
                GameLog.i("LC377", "classic title art unavailable: ${e.message}")
            }
        }
    }

    @Volatile private var warmedHost: String? = null
    @Volatile private var warmedCrcs: Pair<IntArray, String>? = null
    private var webSocket: WebSocket? = null

    /**
     * The live world session (phase 3→4): when running, the render thread blits
     * [worldBitmap] (the `WorldRenderer` perspective frame of the built zone)
     * instead of the shell placeholder. Driven by [GameLoop]; the loop runs on
     * IO/Default and publishes frames here for the render thread.
     */
    val worldStatus = MutableStateFlow<String?>(null)
    @Volatile private var worldBitmap: Bitmap? = null

    /** v0.31.13 triple-buffer rotation (bug #13 follow-up, flicker on tap):
     * with two bitmaps the world loop could repaint the buffer SurfaceFlinger
     * was still reading whenever a compositor flush was late — a one-frame
     * torn flicker. The world loop always paints `worldOldest` (published
     * two frames ago, therefore never composed in flight), the compositor
     * reads [worldBitmap]. Rotation happens only on the world loop; the
     * compositor never touches these two refs. */
    @Volatile private var worldOlder: Bitmap? = null
    @Volatile private var worldOldest: Bitmap? = null

    /**
     * v0.31.14 (tap flicker root cause): paint one world frame into the
     * triple-buffer rotation and publish it. MUST be called while holding
     * the entity monitor (the caller in the world loop does) — the pick
     * passes in `GameLoop.tapToWalk`/`menuAt` re-render into the SAME
     * renderer buffer the frame came from; the monitor is what keeps a
     * tap from mutating those pixels mid-publish (a black pick-pass frame
     * reaching the screen was the flicker).
     */
    private fun publishWorldFrame(px: IntArray, vw: Int, vh: Int) {
        if (worldBitmap == null) {
            GameLog.i("LC377", "first world frame published (${px.size} px)")
        }
        var back = worldOldest
        if (back == null || back.width != vw || back.height != vh) {
            back = Bitmap.createBitmap(vw, vh, Bitmap.Config.ARGB_8888)
        }
        back.setPixels(px, 0, vw, 0, 0, vw, vh)
        val prev = worldBitmap
        worldBitmap = back
        worldOldest = worldOlder
        worldOlder = prev
    }

    /** Letterbox rect of the last world blit (surface px); set on the render thread. */
    @Volatile var worldDst: android.graphics.RectF? = null

    /** Live minimap frame (published by the world loop each render). */
    @Volatile var miniFrame: IntArray? = null

    /**
     * Pinch render scale (v0.31.1): >1 crops+enlarges the centre of the
     * world frame; <1 grows the render viewport so more world fits (the
     * software renderer has no focal-length knob). Range 0.8..4 — the floor
     * (v0.31.6, user request) keeps the frame close enough to the default
     * pixel count that the software rasterizer stays at speed.
     */
    @Volatile var renderZoom = 1f
    private var pinchBase = 1f

    /** Stamp of the last pinch event; the viewport is only re-built once
     *  the gesture has settled (see the render loop), because a
     *  `setViewport` costs ~1.5 s and rebuilding per MOVE event made
     *  zoom-out stutter badly (v0.31.2 report). */
    @Volatile private var lastPinchAt = 0L
    private fun pinchPending() =
        android.os.SystemClock.elapsedRealtime() - lastPinchAt < 120L

    /** Surface rect of the floated minimap (tap-to-walk hit test). */
    @Volatile var minimapRect: RectF? = null

    /**
     * v0.31.27 wide layout: which rail slot currently owns the popup.
     * -1 = closed (the engine's default activeIcon does NOT auto-open
     * the popup; rails are the only opener, tap-again closes).
     */
    @Volatile var widePopupSlot = -1
        private set

    /** Status-bar / gesture-bar / cutout insets (surface px) for canvas-drawn HUD. */
    @Volatile var contentTopInset = 0
    @Volatile var contentBottomInset = 0
    @Volatile var contentLeftInset = 0
    @Volatile var contentRightInset = 0

    /**
     * HUD safe rect (surface px): the canvas minus notch/bar insets when the
     * notch-dodge setting is on (v1.2.0), the full canvas when off. All
     * canvas-drawn HUD placement (minimap, rails, popups, chat) consumes this
     * so a landscape cutout or rounded corner never eats interactive chrome.
     */
    fun hudSafeRect(canvasW: Int, canvasH: Int): rs.lostcity.client377.shell.fold.FloatRect =
        if (notchDodge) {
            rs.lostcity.client377.shell.fold.FloatRect(
                contentLeftInset.toFloat(),
                contentTopInset.toFloat(),
                (canvasW - contentRightInset).coerceAtLeast(contentLeftInset).toFloat(),
                (canvasH - contentBottomInset).coerceAtLeast(contentTopInset).toFloat(),
            )
        } else {
            rs.lostcity.client377.shell.fold.FloatRect(0f, 0f, canvasW.toFloat(), canvasH.toFloat())
        }

    /** Top inset the HUD must respect under the current notch-dodge setting. */
    val hudTopInset: Int get() = if (notchDodge) contentTopInset else 0

    /** Bottom inset the HUD must respect under the current notch-dodge setting. */
    val hudBottomInset: Int get() = if (notchDodge) contentBottomInset else 0


    /** Surface size (px) and the quantized world-viewport target it implies. */
    /** Last touch point + optional action label, for on-tap feedback. */
    private class TouchFx(
        val x: Float,
        val y: Float,
        val label: String?,
        val at: Long,
        /** true = an interaction (not plain walking): painted red. */
        val hot: Boolean,
    )

    @Volatile private var touchFx: TouchFx? = null

    private fun noteTouch(x: Float, y: Float, label: String?) {
        val hot = label != null && !label.startsWith("Walk")
        touchFx = TouchFx(x, y, label, System.currentTimeMillis(), hot)
    }

    @Volatile private var surfaceW = 0
    @Volatile private var surfaceH = 0

    @Volatile var targetViewportW = rs.lostcity.client377.game.client.ScenePreview.WIDTH
        private set
    @Volatile var targetViewportH = rs.lostcity.client377.game.client.ScenePreview.HEIGHT
        private set

    /**
     * Surface geometry changed (create/rotate/fold): pick the render viewport
     * the canvas wants (v0.28.12 dynamic viewport); the render loop applies
     * it to the live [rs.lostcity.client377.game.client.GameLoop].
     */
    fun surfaceResized(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        surfaceW = width
        surfaceH = height
        val v = rs.lostcity.client377.shell.fold.LayoutMath.chooseViewport(width, height)
        // v0.32.1 (user: "landscape looks stretched"): the wide layout blits
        // FULL-BLEED (worldView), so the frustum must match the canvas aspect
        // exactly or the world is drawn sideways-stretched. WORLD_BONUS_ROWS
        // exists for the PORTRAIT dock band only — adding it in wide broke
        // the aspect chooseViewport carefully matched (768x364 on 2400x1080:
        // 5% horizontal stretch). Width stays quantized (visibility-table
        // cache); height is then exactly the canvas ratio for that width,
        // measured at the width the loop will actually adopt (it clamps
        // viewports to 832).
        val wEff = v[0].coerceAtMost(832)
        val wide = rs.lostcity.client377.shell.fold.LayoutMath.isWideLayout(width, height)
        targetViewportW = wEff
        targetViewportH = if (wide) {
            Math.round(wEff.toDouble() * height / width).toInt().coerceAtLeast(64)
        } else {
            v[1] + WORLD_BONUS_ROWS
        }
        android.util.Log.i(
            "LC377DBG",
            "surfaceResized ${width}x$height -> target ${targetViewportW}x${targetViewportH}",
        )
    }
    private var worldJob: kotlinx.coroutines.Job? = null
    private var watchdog: StallWatchdog? = null

    /** `elapsedRealtime()` of the last world stop — re-login grace (bug #8). */
    private var lastStopAt = 0L
    @Volatile private var worldLoop: rs.lostcity.client377.game.client.GameLoop? = null

    /**
     * Start (or restart) the live world view against [server]. Leaving
     * [username]/[password] blank uses the **dev account: empty credentials
     * on the form** (the historic "Play (dev account)"). The engine's wire
     * protocol rejects empty strings (World.ts requires a 1–12 char name and
     * 1–20 char password), so the client substitutes a stable [DEV_USER] /
     * [DEV_PASS] pair — one persistent throwaway save, auto-registered on
     * first login. Named accounts still need their password; see
     * docs/android-adb-testing.md.
     */
    fun startWorld(
        server: String,
        username: String = "",
        password: String = "",
        cacheDir: java.io.File? = null,
        reconnectFirst: Boolean = false,
    ) {
        if (username.isNotBlank() && password.isBlank()) {
            // The engine rejects empty passwords with "invalid username or
            // password"; passwords are never stored, so say so up front.
            GameLog.w("LC377", "startWorld refused: blank password for $username")
            worldStatus.value = "error: enter the account password (passwords are never stored)"
            lastLoginFailure.value = "enter the account password (passwords are never stored)"
            status.value = EngineStatus.FAILED
            return
        }
        // v1.2.0: a fresh attempt clears the previous verdict; the form shows
        // the step instead of a silent black canvas while we work.
        lastLoginFailure.value = null
        loginStep.value = "logging in…"
        worldJob?.cancel()
        worldActive = true
        syncKeepAlive()
        lastServer = server
        lastUser = username
        lastPass = password
        worldBitmap = null
        worldOlder = null
        worldOldest = null
        worldMenu = emptyList()
        worldMenuRect = null
        dockMenu = emptyList()
        dockMenuRect = null
        chatTap.value = 0
        logoutTap.value = 0
        worldStatus.value = "logging in…"
        val host = WorldProbe.authority(server)
        // Dev account = empty credentials on the form; the wire gets the
        // stable ktdev pair (engine World.ts rejects empty strings outright).
        val user = username.trim().ifBlank { rs.lostcity.client377.game.net.DEV_USER }
        val pass = password.ifBlank { rs.lostcity.client377.game.net.DEV_PASS }
        GameLog.i("LC377", "startWorld server=$host user=${if (username.isBlank()) "dev(${rs.lostcity.client377.game.net.DEV_USER})" else user}")
        status.value = EngineStatus.CONNECTING
        worldJob = scope.launch {
            val loop = rs.lostcity.client377.game.client.GameLoop(
                httpClient, host,
                cacheStore = cacheDir,
                secure = WorldProbe.secure(server),
            )
            loop.hideRoofs = hideRoofs
            worldLoop = loop
            try {
                // Bug #8: the engine flushes the *previous* logout over several
                // world ticks after our socket close. A re-login that races in
                // before the flush finishes gets taken over (reconnect path)
                // and then killed by the old session's close cleanup — a dead
                // "connected" world. Let the server settle first.
                if (lastStopAt != 0L) {
                    val since = android.os.SystemClock.elapsedRealtime() - lastStopAt
                    if (since < 1_200) {
                        worldStatus.value = "closing your previous session…"
                        loginStep.value = "closing your previous session…"
                        kotlinx.coroutines.delay(1_200 - since)
                    }
                }
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    loginWithRetry(
                        loop, user, pass,
                        warmedCrcs?.takeIf { it.second == host }?.first,
                        reconnectFirst = reconnectFirst,
                    )
                    GameLog.i("LC377", "login ok, loading zone…")
                    worldStatus.value = "loading zone…"
                    loginStep.value = "loading zone…"
                    if (!loop.pumpToSpawn()) {
                        throw IllegalStateException("no spawn zone from the server")
                    }
                    // v0.32.1: a failed load must not die silently mid-
                    // "loading zone…" (the 120 s awaitSceneBuilt timeout and
                    // prefetch faults used to vanish with the coroutine).
                    try {
                        loop.loadWorld()
                        GameLog.i("LC377", "loadWorld ok")
                    } catch (e: Exception) {
                        GameLog.e("LC377", "loadWorld failed: ${e.message}", e)
                        worldStatus.value = "world load failed: ${e.message}"
                        throw e
                    }
                }
                worldStatus.value = "zone ${loop.centreZoneX},${loop.centreZoneZ}"
                loginStep.value = null
                lastLoginFailure.value = null
                status.value = EngineStatus.CONNECTED
                // Audio is best-effort and slow only on a cold cache: load
                // `sounds.dat` + arm the .mid fetcher while frames already
                // flow (the first MIDI_SONG simply waits on it).
                launch(kotlinx.coroutines.Dispatchers.IO) { loop.initAudio() }
                // One watchdog per world: the old thread would otherwise keep
                // logging phantom STALLs for the dead loop after a re-login.
                watchdog?.interrupt()
                StallWatchdog(loop).also { watchdog = it }.start()
                // TS GameShell split: logic cycles at 20 ms (`deltime`, 50 Hz)
                // independent of drawing; a single fps-bound loop ran both at
                // render speed and everything looked half-speed. Must NOT run
                // on the scope's Main dispatcher — 50 cycles/s there starves
                // the render loop and Compose (frozen canvas, live UI).
                val pace = android.os.SystemClock.elapsedRealtime()
                launch(kotlinx.coroutines.Dispatchers.Default) {
                    var next = pace
                    var cycles = 0L
                    var lastZoneLog = -1 to -1
                    var zoneStreaming = false
                    try {
                        while (isActive) {
                            cycles++
                            try {
                                loop.gameCycle()
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                GameLog.e("LC377", "game cycle failed", e)
                            }
                            if (loop.zoneChanged() && loop.sceneState != 1 && lastZoneLog != loop.zoneX to loop.zoneZ) {
                                lastZoneLog = loop.zoneX to loop.zoneZ
                                GameLog.i(
                                    "LC377",
                                    "zone change ${loop.centreZoneX},${loop.centreZoneZ} -> ${loop.zoneX},${loop.zoneZ}",
                                )
                            }
                            // v0.32.0: the cycle drives the TS sceneState
                            // machine itself (gameCycle arms beginSceneLoad
                            // and runs checkScene every cycle) — the pump
                            // is NOT paused and the fetch runs in the
                            // background while the old world keeps
                            // rendering. The shell only mirrors the state
                            // into the status line.
                            val sceneState = loop.sceneState
                            if (sceneState == 1 && !zoneStreaming) {
                                zoneStreaming = true
                                // TS RebuildNormal stamp (Client.ts 7200) — the
                                // frozen viewport says so top-left (v0.32.4).
                                worldStatus.value = "Loading - please wait."
                            } else if (sceneState == 2 && zoneStreaming) {
                                zoneStreaming = false
                                worldStatus.value = "zone ${loop.centreZoneX},${loop.centreZoneZ}"
                            }
                        next += 20
                        val wait = next - android.os.SystemClock.elapsedRealtime()
                        if (wait > 0) kotlinx.coroutines.delay(wait) else next =
                            android.os.SystemClock.elapsedRealtime()
                        }
                    } catch (e: Throwable) {
                        // Cancellation is normal; anything else (including
                        // Error, which Exception-catch missed) must be heard.
                        if (e is kotlinx.coroutines.CancellationException) {
                            GameLog.i("LC377", "cycle loop cancelled")
                        } else {
                            GameLog.e("LC377", "cycle loop died", e)
                        }
                    } finally {
                        GameLog.i("LC377", "cycle loop exited")
                    }
                }
                // render loop: publish fresh frames as fast as we can (~60 fps)
                var nullStreak = 0
                var errStreak = 0
                var frames = 0L
                try {
                    while (isActive) {
                        frames++
                        val tIter0 = System.nanoTime()
                        val loop0 = worldLoop
                        val z = renderZoom
                        // v0.31.35: zoom-in (>1) is the loop's in-frame world
                        // crop (GameLoop.applyWorldZoom) — the interface
                        // overlay stays pixel-fixed. Keep the loop in sync
                        // every frame (cheap volatile write; also covers a
                        // fresh world inheriting the shell's pinch state).
                        loop0?.renderZoom = if (z > 1.01f) z else 1f
                        // zoom-out enlarges the render window instead of
                        // cropping (more world, same pixels-per-unit); zoom-in
                        // crops at blit time (below). The new size is adopted
                        // only after the pinch settles (~250 ms idle): one
                        // rebuild per gesture, because `setViewport` rebuilds
                        // the pixels buffer AND the resetVisCalc table (~1.5 s).
                        val settled = !pinchPending()
                        var vwWant = targetViewportW
                        var vhWant = targetViewportH
                        if (z < 0.99f) {
                            // Grow the window by a UNIFORM scale: the
                            // world window's on-screen height comes from
                            // the frame's aspect ratio (LayoutMath
                            // .worldView), so quantizing width and height
                            // independently resized the window — the
                            // "zoom changes the game window's size"
                            // report (v0.31.6).
                            val w = ((targetViewportW / z) / 32f).toInt() * 32
                            val f = w.toFloat() / targetViewportW
                            val gw = w.coerceIn(64, 832)
                            val gh = (targetViewportH * f).toInt().coerceIn(64, 832)
                            if (settled) {
                                vwWant = gw
                                vhWant = gh
                                if (loop0 != null &&
                                    (loop0.viewWidth != gw || loop0.viewHeight != gh)
                                ) {
                                    android.util.Log.i(
                                        "LC377DBG",
                                        "zoom settle z=$z want=${gw}x$gh cur=${loop0.viewWidth}x${loop0.viewHeight}",
                                    )
                                }
                            } else {
                                // v0.31.10 responsiveness: do NOT wait for the
                                // finger to stop. Warm the enlarged window in
                                // the background as soon as the gesture wants
                                // it, and adopt mid-gesture the frame it is
                                // ready (cache hit = instant, no hitch).
                                val loop = loop0
                                if (loop != null &&
                                    (loop.viewWidth != gw || loop.viewHeight != gh)
                                ) {
                                    if (loop.viewportReady(gw, gh)) {
                                        loop.setViewport(gw, gh)
                                    } else {
                                        loop.prebuildViewport(gw, gh)
                                    }
                                }
                                vwWant = loop?.viewWidth ?: targetViewportW
                                vhWant = loop?.viewHeight ?: targetViewportH
                            }
                        }
                        if (loop0 != null &&
                            (loop0.viewWidth != vwWant || loop0.viewHeight != vhWant)
                        ) {
                            // dynamic viewport: adopt the size the surface asked for
                            loop0.setViewport(vwWant.coerceIn(64, 832), vhWant.coerceIn(64, 832))
                        }
                        // connection death must not hide behind a live canvas
                        if (loop0 != null && loop0.connectionDead &&
                            worldStatus.value?.startsWith("connection lost") != true
                        ) {
                            val msg = "connection lost: ${loop0.disconnectReason ?: "?"}"
                            GameLog.e("LC377", msg)
                            worldStatus.value = msg
                            // A death while the user is looking at the game
                            // must fall back to the title (AppRoot reacts to
                            // FAILED); a death in BACKGROUND stays put — the
                            // resume heal re-logs in automatically.
                            if (!renderingPaused) status.value = EngineStatus.FAILED
                        }
                        // v0.31.14 (tap flicker — root cause): render and
                        // publish must be ATOMIC against the pick passes.
                        // tapToWalk/menuAt re-render a picking pass into
                        // the shared renderer buffer (the per-frame
                        // `copyOf` went away in v0.31.11); a tap landing
                        // between renderScene returning and setPixels
                        // finishing published the pick buffer — black
                        // ground + color-coded triangles — so the world
                        // flashed black right before the droplet (the
                        // frame-by-frame video capture showed exactly two
                        // such frames per tap: menuAt pass + tapToWalk
                        // pass). Both passes already serialize on the
                        // entity monitor; hold it through render+publish.
                        val entsRef = loop.entities
                        val px = try {
                            kotlinx.coroutines.withContext(Dispatchers.Default) {
                                if (entsRef == null) null
                                else synchronized(entsRef) {
                                    val p = loop.renderScene()
                                    if (p != null) {
                                        val d = loop.viewFrame
                                        publishWorldFrame(p, d.first, d.second)
                                    }
                                    p
                                }
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // One bad frame (mid-zone-swap race) must not kill the
                            // loop — that froze the canvas behind a live Compose UI.
                            errStreak++
                            if (errStreak == 1 || errStreak % 200 == 0) {
                                GameLog.e("LC377", "render failed x$errStreak", e)
                            }
                            null
                        }
                        if (px != null) {
                            nullStreak = 0
                            errStreak = 0
                        } else {
                            nullStreak++
                            if (nullStreak == 30 || nullStreak % 300 == 0) {
                                GameLog.w("LC377", "render null x$nullStreak (${loop.renderDiag()})")
                            }
                        }
                    // v0.31.11 pacing: sleep only what's LEFT of a 33 ms
                    // budget (bug #12: a fixed 16 ms pause on top of a
                    // ~21 ms render capped the world at 24 fps; the loop is
                    // now a true 30 fps cap that costs no extra CPU).
                    val spend = (System.nanoTime() - tIter0) / 1_000_000
                    kotlinx.coroutines.delay((33L - spend).coerceAtLeast(0))
                }
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) {
                        GameLog.i("LC377", "render loop cancelled")
                    } else {
                        GameLog.e("LC377", "render loop died", e)
                    }
                } finally {
                    GameLog.i("LC377", "render loop exited (frames=$frames)")
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) {
                    GameLog.i("LC377", "world job cancelled")
                    throw e
                }
                GameLog.e("LC377", "world job failed", e)
                // v1.1.2: a REPLACED world (auto-reconnect raced a fold/
                // background flip) dies with "not logged in" while the NEW
                // world is already loading. Flipping the global status to
                // FAILED from that stale job desynced the shell (error
                // screen over a live world, taps dropped, then a teleport
                // on resume) — only the owning world may write the status.
                if (worldLoop === loop || worldLoop == null) {
                    worldStatus.value = "error: ${e.message ?: e.javaClass.simpleName}"
                    // v1.2.0: keep the reason for the login form (rejected
                    // codes arrive here as describeCode text from GameLoop).
                    lastLoginFailure.value = e.message ?: e.javaClass.simpleName
                    loginStep.value = null
                    status.value = EngineStatus.FAILED
                } else {
                    GameLog.i("LC377", "stale world failure ignored (a newer world owns the engine)")
                }
            } catch (t: Throwable) {
                // UnsatisfiedLinkError etc. must not die silently
                GameLog.e("LC377", "world job crashed (Error)", t)
                if (worldLoop === loop || worldLoop == null) {
                    worldStatus.value = "error: ${t.javaClass.simpleName}: ${t.message}"
                    lastLoginFailure.value = "${t.javaClass.simpleName}: ${t.message}"
                    loginStep.value = null
                    status.value = EngineStatus.FAILED
                } else {
                    GameLog.i("LC377", "stale world crash ignored (a newer world owns the engine)")
                }
            } finally {
                loop.close()
                if (worldLoop === loop) worldLoop = null
            }
        }
    }

    /**
     * Engine login code 5 means the account is still online (a ghost of a
     * dead socket) or mid-logout. A login92 reconnect handshake (opcode 18)
     * takes a ghost over instantly — no ~1-4 min engine ghost timeout — so
     * it is tried right after the first rejection. Only when even that is
     * rejected (old session mid-logout flushing its save) do backoff retries
     * apply; that window is usually under a second.
     */
    private suspend fun loginWithRetry(
        loop: rs.lostcity.client377.game.client.GameLoop,
        user: String,
        pass: String,
        crcs: IntArray? = null,
        reconnectFirst: Boolean = false,
    ) {
        val rejected5 = { e: Exception -> e.message?.contains("responseCode=5") == true }
        var attempt = 0
        // reconnectFirst: the auto-reconnect path (app was minimized; the
        // engine still holds our half-open socket as a ghost). A fresh 16
        // login queues behind that ghost for ~25 s until the server notices
        // it is dead; the 2006 reconnect handshake (opcode 18) takes the
        // ghost over immediately — the world streams in seconds.
        var reconnectTried = reconnectFirst
        var fellBack = false
        if (reconnectFirst) {
            worldStatus.value = "taking over your session…"
            loginStep.value = "taking over your session…"
        }
        while (true) {
            val reconnect = reconnectTried
            try {
                loop.login(user, pass, reconnect = reconnect, jagChecksum = if (attempt == 0) crcs else null)
                return
            } catch (e: Exception) {
                // reconnectFirst was rejected outright (the ghost was
                // already gone and the engine rejects 18 without one):
                // fall back once to the normal login.
                if (reconnectFirst && reconnectTried && !fellBack) {
                    reconnectTried = false
                    fellBack = true
                    worldStatus.value = "logging in…"
                    loginStep.value = "logging in…"
                    continue
                }
                if (!rejected5(e) || attempt >= 12) throw e
                if (!reconnectTried) {
                    reconnectTried = true
                    worldStatus.value = "taking over your previous session…"
                    loginStep.value = "taking over your previous session…"
                    continue
                }
                attempt++
                worldStatus.value =
                    "world is closing your previous session…" +
                    " retry $attempt/12 (up to ~1 min)"
                loginStep.value = worldStatus.value
                // quick first retries: a mid-logout flush usually clears in
                // well under a second (the old flat 6 s made re-login crawl)
                kotlinx.coroutines.delay(
                    when (attempt) {
                        1 -> 1_500
                        2 -> 3_000
                        else -> 6_000
                    },
                )
            }
        }
    }

    fun stopWorld() {
        worldActive = false
        syncKeepAlive()
        worldJob?.cancel()
        worldJob = null
        watchdog?.interrupt()
        watchdog = null
        // Drain an in-flight frame before dropping the bitmaps: the world
        // loop publishes under the entity monitor (v0.31.14), so taking it
        // here makes any already-running render+publish land BEFORE the
        // bitmap nulls below — otherwise a cancelled loop resurrects a dead
        // session's frame (seen after auto-reconnect as a stale world strip
        // persisting until the new session replaced it). The monitor is
        // held at most one frame (~30-70 ms).
        worldLoop?.entities?.let { ents -> synchronized(ents) { } }
        worldLoop?.close()
        worldLoop = null
        lastStopAt = android.os.SystemClock.elapsedRealtime()
        worldBitmap = null
        worldOlder = null
        worldOldest = null
        worldMenu = emptyList()
        worldMenuRect = null
        dockMenu = emptyList()
        dockMenuRect = null
        worldStatus.value = null
        loginStep.value = null
        status.value = EngineStatus.DISCONNECTED
    }

    /** Phase-1 cache boot pipeline (plan §8), driven from the home screen. */
    val cache = rs.lostcity.client377.game.cache.CachePipeline()

    fun runCacheCheck(baseUrl: String, cacheDir: java.io.File) {
        // host-scoped like GameLoop.cacheRoot, so the check validates the
        // files this world actually reads (v0.31.29)
        val host = baseUrl.substringAfter("://")
        val scoped = cacheDir.resolve(host.replace(':', '_').replace(Regex("[^A-Za-z0-9._-]"), "_"))
        cache.run(scope, httpClient, baseUrl, scoped)
    }

    private var renderThread: RenderThread? = null

    /** Dialogue tap on the docked chat box; hit state lives in RenderThread. */
    private fun dlgChatTap(x: Float, y: Float): Boolean = renderThread?.dlgChatTap(x, y) ?: false

    /**
     * True when (x, y) lands inside the chat window a dialogue draws in
     * (v0.31.41 user rule: "dialogue should only capture input from the
     * chat window it occupies"). Covers both compositors: the shell's
     * chat-BAND overlay (`dlgHit`) and the world-drawn chat strip (wide
     * layout / undocked — `GameLoop.chatWindowHit`, same rect the
     * interface tap pass uses).
     */
    private fun dialogAt(x: Float, y: Float): Boolean {
        if (renderThread?.dlgHitContains(x, y) == true) return true
        val loop = worldLoop ?: return false
        val dst = worldDst ?: return false
        if (dst.width() <= 0f || dst.height() <= 0f || !dst.contains(x, y)) return false
        val ix = ((x - dst.left) / dst.width() * loop.viewWidth).toInt()
        val iy = ((y - dst.top) / dst.height() * loop.viewHeight).toInt()
        return loop.chatWindowHit(ix, iy)
    }
    @Volatile private var renderingPaused = false

    fun probeWorld(server: String) {
        scope.launch {
            probe.value = ProbeResult(server = server, pending = true)
            probe.value = WorldProbe.runProbe(httpClient, server)
        }
    }

    fun connect(server: String) {
        val current = status.value
        if (current == EngineStatus.CONNECTED || current == EngineStatus.CONNECTING) return
        status.value = EngineStatus.CONNECTING
        webSocket = httpClient.newWebSocket(
            okhttp3.Request.Builder().url(WorldProbe.wsUrl(server)).build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    status.value = EngineStatus.CONNECTED
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (status.value != EngineStatus.DISCONNECTED) {
                        status.value = EngineStatus.FAILED
                    }
                }
            },
        )
    }

    fun disconnect() {
        webSocket?.close(1000, "shell")
        webSocket = null
        status.value = EngineStatus.DISCONNECTED
    }

    fun shutdown() {
        disconnect()
        detachSurface()
        scope.cancel()
    }

    override fun onCleared() {
        shutdown()
    }

    fun attachSurface(surface: Surface) {
        detachSurface()
        GameLog.i("LC377", "attachSurface: render thread starting")
        renderThread = RenderThread(surface).also { it.start() }
    }

    fun detachSurface() {
        renderThread?.let { t ->
            GameLog.i("LC377", "detachSurface: stopping render thread")
            t.quitFlag.set(true)
            runCatching { t.join(500) }
        }
        renderThread = null
    }

    fun pauseRendering() {
        renderingPaused = true
        rs.lostcity.client377.game.sound.AudioEngine.pause()
    }

    fun resumeRendering() {
        renderingPaused = false
        rs.lostcity.client377.game.sound.AudioEngine.resume()
        healDeadConnection()
    }

    // ---- resume heal (app-minimize disconnect recovery) ------------------
    // Android restricts network for backgrounded apps (and Doze suspends it
    // outright), so minimizing mid-session reliably kills the world socket:
    // previously the user resumed onto a dead world with no route back —
    // "connection lost" never escalated to the title, and nothing
    // reconnected. On resume we watch the socket briefly and re-login
    // automatically with the session's credentials (kept in RAM only — the
    // process already holds them while in game; nothing is persisted).
    private var lastServer: String? = null
    private var lastUser: String = ""
    private var lastPass: String = ""
    private var reconnectJob: kotlinx.coroutines.Job? = null

    private fun healDeadConnection() {
        if (reconnectJob?.isActive == true) return
        if (worldLoop == null) return // not in game
        reconnectJob = scope.launch heal@{
            // The loop may need up to its read timeout to notice the death,
            // and the fresh radio on resume sometimes revives the stream by
            // itself. Watch for a beat before declaring it dead.
            val t0 = android.os.SystemClock.elapsedRealtime()
            var staleSince = 0L
            var dead = false
            while (android.os.SystemClock.elapsedRealtime() - t0 < 12_000) {
                val l = worldLoop ?: return@heal // left the game meanwhile
                if (l.connectionDead) { dead = true; break }
                if (l.inboundAgeMs() > 2_500) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (staleSince == 0L) staleSince = now
                    else if (now - staleSince > 4_000) { dead = true; break }
                } else {
                    staleSince = 0L
                    if (android.os.SystemClock.elapsedRealtime() - t0 > 4_000) return@heal // healthy
                }
                kotlinx.coroutines.delay(400)
            }
            if (!dead) return@heal
            val s = lastServer ?: return@heal
            val u = lastUser
            val p = lastPass
            GameLog.i("LC377", "auto-reconnect: socket died in background")
            worldStatus.value = "reconnecting…"
            stopWorld()
            startWorld(s, u, p, reconnectFirst = true)
        }
    }

    /** The 765x503 logical frame the ported renderer will draw into (plan K2). */
    private inner class RenderThread(private val surface: Surface) : Thread("lc377-render") {
        val quitFlag = AtomicBoolean(false)

        private val frame = Bitmap.createBitmap(LOGICAL_W, LOGICAL_H, Bitmap.Config.ARGB_8888)
        private val frameCanvas = Canvas(frame)
        private val blitPaint = Paint().apply {
            isFilterBitmap = false
            isAntiAlias = false
        }
        private val titlePaint = textPaint(28f, COLOR_GREEN)
        private val labelPaint = textPaint(15f, COLOR_TEXT)
        private val detailPaint = textPaint(13f, COLOR_DIM)
        private val chatPaint = textPaint(26f, Color.rgb(244, 230, 200))
        private val chatShadowPaint = textPaint(26f, Color.argb(200, 0, 0, 0))
        private val chatBandPaint = Paint().apply { color = Color.argb(110, 0, 0, 0) }
        private val smoothBlit = Paint().apply { isFilterBitmap = true }
        private val platePaint = Paint().apply { color = Color.rgb(54, 39, 23) }
        private val plateEdgePaint = Paint().apply {
            color = Color.rgb(122, 92, 54)
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
        }
        private val railEdgePaint = Paint().apply {
            color = Color.argb(60, 255, 230, 190)
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
        }
        private val railSelPaint = Paint().apply { color = Color.argb(40, 255, 170, 80) }
        private val railSelEdgePaint = Paint().apply {
            color = Color.rgb(236, 140, 80)
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }

        /** Chat-tab glyph (rail slot 13): parchment speech bubble + tail. */
        private val chatGlyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(232, 214, 170) }
        private val chatGlyphDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(64, 44, 26) }

        private fun drawChatGlyph(canvas: Canvas, r: RectF) {
            val w = r.width()
            val pad = w * 0.2f
            val l = r.left + pad
            val rr = r.right - pad
            val t = r.top + w * 0.26f
            val b = r.bottom - w * 0.34f
            val rad = (b - t) * 0.32f
            canvas.drawRoundRect(l, t, rr, b, rad, rad, chatGlyphPaint)
            val tail = android.graphics.Path().apply {
                moveTo(l + (rr - l) * 0.22f, b - rad * 0.4f)
                lineTo(l + (rr - l) * 0.12f, b + (b - t) * 0.5f)
                lineTo(l + (rr - l) * 0.52f, b - rad * 0.4f)
                close()
            }
            canvas.drawPath(tail, chatGlyphPaint)
            val cy = (t + b) / 2f
            val dx = (rr - l) / 4f
            val dotR = minOf((b - t) * 0.16f, dx * 0.34f)
            for (i in 0..2) canvas.drawCircle(l + dx * (i + 1), cy, dotR, chatGlyphDotPaint)
        }
        private var lastPanelLogRev = -1

        private val menuBgPaint = Paint().apply { color = Color.argb(235, 20, 20, 60) }
        /** Row under the slide finger of a long-press context menu. */
        private val menuHotPaint = Paint().apply { color = Color.argb(85, 130, 170, 255) }
        private val rowHotRect = RectF()
        private val menuBorderPaint = Paint().apply {
            color = Color.rgb(200, 170, 60)
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        private val menuTextPaint = textPaint(32f, Color.WHITE)
        private val dockPaint = Paint().apply { color = Color.rgb(26, 18, 10) }
        private val dockLinePaint = Paint().apply {
            color = Color.rgb(122, 92, 54)
            strokeWidth = 2f
        }
        private val dockHintPaint = textPaint(12f, COLOR_DIM)
        private val okPaint = textPaint(15f, COLOR_GREEN)
        private val badPaint = textPaint(15f, COLOR_RED)

        override fun run() {
            var frames = 0
            var errCount = 0
            var fpsWindowStart = System.nanoTime()
            while (!quitFlag.get() && !isInterrupted) {
                if (renderingPaused) {
                    sleepQuietly(50)
                    continue
                }
                val canvas = try {
                    surface.lockHardwareCanvas()
                } catch (t: Throwable) {
                    // Surface may reject a frame mid-recreation (screen
                    // wake): retry instead of killing the thread for good.
                    errCount++
                    if (errCount == 1 || errCount % 100 == 0) {
                        GameLog.w("LC377", "render thread: lock failed x$errCount", t)
                    }
                    if (quitFlag.get()) {
                        return
                    }
                    sleepQuietly(100)
                    continue
                }
                try {
                    canvas.drawColor(Color.BLACK)
                    val world = worldBitmap
                    if (world != null) {
                        drawWorld(canvas, world)
                    } else {
                        drawFrame()
                        val dst = fitRect(canvas.width, canvas.height)
                        canvas.drawBitmap(frame, null, dst, blitPaint)
                    }
                } catch (t: Throwable) {
                    GameLog.e("LC377", "render thread: draw failed", t)
                    errCount++
                } finally {
                    try {
                        surface.unlockCanvasAndPost(canvas)
                    } catch (t: Throwable) {
                        // Frame not posted (surface recreated under us);
                        // surfaceDestroyed/detachSurface ends the thread.
                        errCount++
                        if (quitFlag.get()) {
                            return
                        }
                    }
                }
                frames++
                val elapsedNanos = System.nanoTime() - fpsWindowStart
                if (elapsedNanos >= 1_000_000_000L) {
                    val fps = (frames * 1_000_000_000L / elapsedNanos).toInt()
                    stats.value = stats.value.copy(fps = fps)
                    frames = 0
                    fpsWindowStart = System.nanoTime()
                }
                sleepQuietly(FRAME_DELAY_MS)
            }
        }

        private fun drawFrame() {
            // v0.32.8 (user: strip debug elements): the pre-world placeholder
            // is a clean waiting screen now. The old engineering readout
            // (profile, posture, probe result, input counters) is gone —
            // logcat keeps every one of those breadcrumbs.
            val c = frameCanvas
            c.drawColor(COLOR_BG)
            var y = 60f
            c.drawText("DRAMEN", 24f, y, titlePaint)
            y += 44f
            val engineStatus = status.value
            val paint = if (engineStatus == EngineStatus.CONNECTED) okPaint else badPaint
            c.drawText("world: ${engineStatus.name.lowercase()}", 24f, y, paint)
            if (showFps) {
                c.drawText("fps: ${stats.value.fps}", 24f, y + 44f, detailPaint)
            }
            if (showDebugOverlay) {
                y += 88f
                c.drawText("profile: ${profile.value.name}", 24f, y, labelPaint)
                y += 24f
                val p = posture.value
                val postureText = when {
                    p.hinge == HingeAxis.NONE -> "flat"
                    p.halfOpen -> "half-open, ${p.hinge.name.lowercase()} hinge"
                    else -> "folded, ${p.hinge.name.lowercase()} hinge"
                }
                c.drawText("posture: $postureText", 24f, y, labelPaint)
                probe.value?.let { pr ->
                    y += 24f
                    val text = when {
                        pr.pending -> "probe: running..."
                        pr.error != null -> "probe: ${pr.error}"
                        else -> "probe: http=${pr.httpOk} ws=${pr.wsOk} ${pr.latencyMs}ms"
                    }
                    c.drawText(text, 24f, y, detailPaint)
                }
                val s = stats.value
                y += 24f
                c.drawText("tap=${s.taps}  press=${s.presses}  drag=${s.drags}  pinch=${s.pinches}", 24f, y, detailPaint)
            }
        }

        /**
         * Blit the live perspective scene (from the render loop), hinge-aware.
         * v0.28.12 "fill width": in portrait the world runs full width flush to
         * the top edge and the bottom band becomes the UI dock — chat echo now
         * lives there instead of overlaying the world.
         */
        private fun drawWorld(canvas: Canvas, world: Bitmap) {
            val r = LayoutMath.worldView(world.width, world.height, canvas.width, canvas.height, hingeRect?.toLayout())
            val dst = cachedDst(world.width, world.height, r)
            // v0.31.35: zoom-in is cropped INSIDE the frame by the render
            // loop (GameLoop.renderZoom) so the interface overlay (bank
            // modals) never scales/crops with the world — no blit crop here.
            // Zoom-out (<1) grows the render viewport instead (render loop);
            // no mid-gesture preview — an inset blit read as "the canvas
            // shrinks" and the viewport adoption is now hitch-free (v0.31.5).
            canvas.drawBitmap(world, null, dst, blitPaint)
            worldDst = dst
            // v1.2.0: the minimap rect is computed FIRST — chrome, popups and
            // menus dodge it (it draws last and its taps win, so nothing may
            // hide under it), for either dock side.
            miniRectThisFrame = miniMapRect(canvas, dst)
            val dockTop = dst.bottom.coerceAtMost(canvas.height.toFloat())
            if (dockTop < canvas.height) {
                // v0.31.17 (user): the dialogue rides the dock's CHAT BOX, not
                // the world's foot — GameLoop skips it and the shell composites
                // it over the chat band (drawChatModalOverBand) below.
                worldLoop?.dockOwnsChatModal = true
                drawUiDock(canvas, dockTop)
                val band = RectF(
                    0f, dockTop, canvas.width.toFloat(),
                    dockTop + chatBandHeight(canvas.height - dockTop),
                )
                // Band first (its dark plate), then the dialogue rides on top
                // — and while the dialogue is open the chat scrollback hides
                // behind it (classic client: the dialogue lives IN the chat
                // box, replacing the lines).
                val dlgOpen = worldLoop?.chatRoot() != null
                drawChatOverlay(canvas, band, suppressLines = dlgOpen)
                drawChatModalOverBand(canvas, band)
            } else {
                // v0.31.27 wide layout (landscape / fold-open): no dock band;
                // rails float on the edges, the interface opens as a popup
                // next to the tapped rail, chat sits top-left (user spec).
                worldLoop?.dockOwnsChatModal = false
                drawWideChrome(canvas, dst)
            }
            drawWorldMenu(canvas)
            drawDockMenu(canvas)
            drawTouchFx(canvas)
            drawTargetHint(canvas)
            drawMiniMap(canvas, miniRectThisFrame)
            // v0.32.8: the zone readout is a debug aid — off by default
            // (user: strip debug elements); the hidden debug-tools switch
            // re-enables it for device work.
            if (showDebugOverlay) {
                worldStatus.value?.let { canvas.drawText(it, 24f, 30f + hudTopInset, detailPaint) }
            }
        }

        private var miniBitmap: Bitmap? = null

        /** The frame's minimap rect (null = no widget yet); popups dodge it. */
        var miniRectThisFrame: RectF? = null
            private set

        /**
         * Widget rect per frame: scaled dial docked to the configured side's
         * top corner (v1.2.0 LEFT|RIGHT setting; v0.31.27 was TOP-RIGHT only)
         * inside the notch-dodge safe rect, so the disc AND the compass
         * square riding the frame's top-left corner (frame px 0..33) never
         * hide behind a rounded screen corner or the display cutout. Pure
         * math lives in LayoutMath.minimapRectFor (unit-tested).
         */
        private fun miniMapRect(canvas: Canvas, dst: RectF): RectF? {
            val loop = worldLoop ?: return null
            if (!loop.miniDrawn) return null
            val isWide = rs.lostcity.client377.shell.fold.LayoutMath.isWideLayout(canvas.width, canvas.height)
            val railDodge = if (isWide) minOf(canvas.width * 0.075f, 96f) + 16f else 34f
            val r = rs.lostcity.client377.shell.fold.LayoutMath.minimapRectFor(
                canvas.width,
                canvas.height,
                rs.lostcity.client377.shell.fold.FloatRect(
                    dst.left, dst.top, dst.right, dst.bottom,
                ),
                minimapSide == rs.lostcity.client377.shell.data.MinimapSide.RIGHT,
                hudSafeRect(canvas.width, canvas.height),
                isWide,
                railDodge,
            )
            return RectF(r.left, r.top, r.right, r.bottom)
        }

        /**
         * The TS minimap floated over the world's top corner (user ask
         * v0.31.27; side selectable since v1.2.0): rotating map + compass +
         * dots, ~a quarter of the screen wide, tap walks (TS minimap click).
         */
        private fun drawMiniMap(
            canvas: Canvas,
            r: RectF?,
        ) {
            if (r == null) return
            val loop = worldLoop ?: return
            if (!loop.miniDrawn) return
            val frame = loop.miniMap.frame
            val bm = miniBitmap ?: Bitmap
                .createBitmap(
                    rs.lostcity.client377.game.client.MiniMap.FRAME_W,
                    rs.lostcity.client377.game.client.MiniMap.FRAME_H,
                    Bitmap.Config.ARGB_8888,
                ).also { miniBitmap = it }
            bm.setPixels(
                frame, 0,
                rs.lostcity.client377.game.client.MiniMap.FRAME_W,
                0, 0,
                rs.lostcity.client377.game.client.MiniMap.FRAME_W,
                rs.lostcity.client377.game.client.MiniMap.FRAME_H,
            )
            // v0.31.41 (user: "minimap ~50% larger diameter"): 0.19→0.285
            // portrait, 0.14→0.21 wide. Tap routing scales with the rect,
            // so navigation follows; the compass now sits fully inside the
            // clip too (below), so the widget reads as disc + compass.
            val ox = r.left
            val oy = r.top
            val mw = r.width()
            val mh = r.height()
            minimapRect = r
            // Circular viewport (user-approved look): the shell clips the
            // widget to the dial oval — the disc floats over the world
            // without the stone bezel/compass-square skirt.
            // v0.31.41 (user: "compass section truncated"): the oval alone
            // chopped the compass square riding the frame's top-left corner
            // (frame px 0..33). Clip = disc oval (frame 25..171 × 5..156)
            // UNION that compass square, so both read whole.
            val sc = canvas.save()
            val fw = rs.lostcity.client377.game.client.MiniMap.FRAME_W.toFloat()
            val fh = rs.lostcity.client377.game.client.MiniMap.FRAME_H.toFloat()
            fun fx(v: Int) = ox + mw * v / fw
            fun fy(v: Int) = oy + mh * v / fh
            miniClipPath.reset()
            miniClipPath.addOval(fx(25), fy(5), fx(171), fy(156), android.graphics.Path.Direction.CW)
            miniClipPath.addRect(fx(0), fy(0), fx(34), fy(33), android.graphics.Path.Direction.CW)
            canvas.clipPath(miniClipPath)
            canvas.drawBitmap(bm, null, r, blitPaint)
            canvas.restoreToCount(sc)
        }

        private val miniClipPath = android.graphics.Path()

        /** Placement rect cached per (world size, canvas size) — no per-frame allocs. */
        private var dstCacheKey = 0L
        private var dstCache = RectF()
        private fun cachedDst(w: Int, h: Int, r: rs.lostcity.client377.shell.fold.FloatRect): RectF {
            val key = (((w.toLong() * 8191 + h) * 8191) +
                (r.left.toInt().toLong() shl 20) or (r.top.toInt().toLong() shl 10) or r.right.toInt().toLong()) * 3 + 1
            if (key != dstCacheKey) {
                dstCacheKey = key
                dstCache.set(r.left, r.top, r.right, r.bottom)
            }
            return dstCache
        }

        /**
         * Dock (docs/android-ui-plan.md S1/S5): rails of `sideicons` tab
         * sprites on both edges (slots 0-6 / 8-13, plus the shell-only chat
         * tab 14 appended under the right rail), a quick-strip of the
         * selected menu's item icons, and the selected panel drawn by
         * [DockRenderer.panel] (the ported `drawInterface`) between them.
         * Writes the shared hit rects (dockTabRects/…) for the input layer.
         */
        private fun drawUiDock(canvas: Canvas, top: Float) {
            val w = canvas.width.toFloat()
            val h = canvas.height
            canvas.drawRect(0f, top, w, h.toFloat(), dockPaint)
            canvas.drawLine(0f, top, w, top, dockLinePaint)
            val loop: rs.lostcity.client377.game.client.GameLoop? = worldLoop
            val st = loop?.ifaces
            if (loop == null || st == null) {
                // v0.32.8: progress label is debug-only (pre-world state).
                if (showDebugOverlay) {
                    canvas.drawText("chat · interface — phase 5", 12f, top + 18f, dockHintPaint)
                }
                dockTabRects = arrayOfNulls(15)
                dockPanelRect = null
                dockQuickRects = emptyList()
                return
            }
            val dockH = h - top
            // v0.31.23 (user: "dialogue all the way across"): the chat/dialogue
            // band rides FULL width at the dock's top; both rails and the
            // content plate start BENEATH it. Rails narrowed to 10.5%.
            val railW = minOf(w * 0.105f, 118f)
            val chatH = chatBandHeight(dockH)
            val quickH = minOf(96f, dockH * 0.24f)

            // ---- rails: 7 left (slots 0..6), 7 right (8..13 + chat tab) ---
            val icons = dock.tabIcons(loop, st)
            val rects = arrayOfNulls<RectF>(15)
            val slotTop0 = top + chatH + 6f
            val rows = 7
            val slotH = (h - slotTop0 - 4f) / rows
            for (slot in 0 until 15) {
                if (slot == 7) continue
                val leftSide = slot < 7
                // Slot CHAT_TAB is shell-only (the rail had a spare row on
                // the right); it sits under the music tab.
                val row = when {
                    leftSide -> slot
                    slot < 14 -> slot - 8
                    else -> 6
                }
                val r = RectF(
                    if (leftSide) 2f else w - railW - 2f,
                    slotTop0 + row * slotH,
                    if (leftSide) railW else w - 2f,
                    slotTop0 + (row + 1) * slotH - 2f,
                )
                rects[slot] = r
                // Same tray material as the content plate: the cache tab
                // sprites are dark silhouettes and vanish on the base brown.
                canvas.drawRect(r, platePaint)
                if (slot == st.activeIcon) {
                    canvas.drawRect(r, railSelPaint)
                    canvas.drawRect(r, railSelEdgePaint)
                } else {
                    canvas.drawRect(r, railEdgePaint)
                }
                if (slot == CHAT_TAB) {
                    drawChatGlyph(canvas, r)
                } else {
                    icons.getOrNull(slot)?.let { bm ->
                        val pad = r.width() * 0.12f
                        fitBox.set(r.left + pad, r.top + pad, r.right - pad, r.bottom - pad)
                        drawFitted(canvas, bm, fitBox)
                    }
                }
            }
            dockTabRects = rects

            val contentL = railW + 6f
            val contentR = w - railW - 6f

            // One tray for quick strip + panel, starting BENEATH the
            // full-width chat band (v0.31.23); the rails share its top line.
            val trayTop = top + chatH + 4f
            canvas.drawRect(contentL - 4f, trayTop, contentR + 4f, h - 4f, platePaint)
            canvas.drawRect(contentL - 4f, trayTop, contentR + 4f, h - 4f, plateEdgePaint)

            // ---- quick strip: selected menu's item icons -------------------
            // While the inventory tab is open the panel already shows every
            // slot — the strip would just print the same items twice (bug:
            // "picked-up items appear both in their slot and between the
            // dialogue and the inventory"), so it only runs for other tabs.
            var quickBottom = trayTop + 2f
            val quickRects = ArrayList<Pair<Int, RectF>>()
            val inv = if (loop.panelShowsInv()) null else loop.panelInvCom()
            if (inv != null && quickH > 30f && contentR > contentL) {
                val linkType = inv.linkObjType ?: intArrayOf()
                val linkNum = inv.linkObjNumber ?: IntArray(linkType.size)
                val cell = minOf(quickH, (contentR - contentL) / 6f)
                val maxSlots = ((contentR - contentL) / cell).toInt().coerceAtMost(linkType.size)
                var x = contentL
                for (slot in 0 until maxSlots) {
                    qrTab.set(x, trayTop + 2f, x + cell - 3f, trayTop + 2f + cell)
                    quickRects += slot to RectF(qrTab)
                    val obj = linkType.getOrElse(slot) { 0 }
                    if (obj > 0) {
                        val bm = dock.itemIcon(loop, obj - 1, linkNum.getOrElse(slot) { 0 })
                        if (bm != null) {
                            val pad = cell * 0.12f
                            fitBox.set(qrTab.left + pad, qrTab.top + pad, qrTab.right - pad, qrTab.bottom - pad)
                            drawFitted(canvas, bm, fitBox)
                        }
                    }
                    x += cell
                }
                quickBottom = trayTop + 2f + cell
            }
            dockQuickRects = quickRects

            // ---- content: the selected IfType panel, integer-scaled -------
            val panel = dock.panel(loop, st.revision)
            if (panel != null && contentR > contentL) {
                val box = RectF(contentL, quickBottom + 4f, contentR, h - 4f)
                if (box.height() > 8f && box.width() > 8f) {
                    // Fill the plate: the side panels are tiny native
                    // canvases (190x279-ish) and the phone box is ~4x that,
                    // so upscale to fit — OSRS-mobile style. Capped only to
                    // keep pathologically small crops from absurd zooms.
                    val scale = minOf(box.width() / panel.width, box.height() / panel.height)
                        .coerceIn(1f, 4.5f)
                    val pw = panel.width * scale
                    val ph = panel.height * scale
                    val left = box.left + (box.width() - pw) / 2f
                    val topP = box.top + (box.height() - ph) / 2f
                    val pr = RectF(left, topP, left + pw, topP + ph)
                    srcTab.set(0, 0, panel.width, panel.height)
                    dstTab.set(pr.left, pr.top, pr.right, pr.bottom)
                    canvas.drawBitmap(panel, srcTab, dstTab, smoothBlit)
                    dockPanelRect = pr
                    dockPanelScale = scale
                    dockPanelOffX = dock.panelOffX
                    dockPanelOffY = dock.panelOffY
                } else {
                    dockPanelRect = null
                }
            } else {
                dockPanelRect = null
                if (lastPanelLogRev != st.revision) {
                    lastPanelLogRev = st.revision
                    GameLog.i("LC377", "dock panel rev=" + st.revision + " NULL bitmap")
                }
            }
        }

        /**
         * v0.31.27 SPLIT DOCK for the wide layout (landscape / fold-open,
         * user spec): the world is full-bleed; rails float on the edges; the
         * interface panel opens as a POPUP anchored next to the rail slot
         * most recently tapped ("the menu pop up next to whatever rail was
         * most recently tapped"), and tapping the open rail again hides it
         * (handled in dockTap). Chat rides the top-left corner.
         */
        private fun drawWideChrome(canvas: Canvas, dst: RectF) {
            val w = canvas.width.toFloat()
            val h = canvas.height.toFloat()

            // ---- chat: top-left corner band (right of the rail, under the
            // status line; sized to its lines, not half the screen) ---------
            val railW0 = minOf(w * 0.075f, 96f)
            val chatBand = RectF(
                railW0 + 20f, hudTopInset + 44f,
                (railW0 + 20f + (w * 0.40f)).coerceAtMost(w - railW0 - 40f),
                hudTopInset + 44f + 208f,
            )
            drawChatOverlay(canvas, chatBand, asBand = true)

            val loop: rs.lostcity.client377.game.client.GameLoop? = worldLoop
            val st = loop?.ifaces
            if (loop == null || st == null) {
                dockTabRects = arrayOfNulls(15)
                dockPanelRect = null
                dockQuickRects = emptyList()
                return
            }

            // ---- rails: 7 left (slots 0..6), 7 right (8..13 + chat) -------
            val icons = dock.tabIcons(loop, st)
            val railW = railW0
            val rects = arrayOfNulls<RectF>(15)
            val top0 = hudTopInset + 16f
            val slotH = (h - top0 - 16f) / 7f
            for (slot in 0 until 15) {
                if (slot == 7) continue
                val leftSide = slot < 7
                val row = when {
                    leftSide -> slot
                    slot < 14 -> slot - 8
                    else -> 6
                }
                val r = RectF(
                    if (leftSide) 4f else w - railW - 4f,
                    top0 + row * slotH,
                    if (leftSide) 4f + railW else w - 4f,
                    top0 + (row + 1) * slotH - 3f,
                )
                rects[slot] = r
                canvas.drawRect(r, platePaint)
                // wide layout: the highlight tracks the open popup (tap-again
                // closes → no highlight), not the engine's always-set activeIcon
                if (slot == widePopupSlot) {
                    canvas.drawRect(r, railSelPaint)
                    canvas.drawRect(r, railSelEdgePaint)
                } else {
                    canvas.drawRect(r, railEdgePaint)
                }
                if (slot == CHAT_TAB) {
                    drawChatGlyph(canvas, r)
                } else {
                    icons.getOrNull(slot)?.let { bm ->
                        val pad = r.width() * 0.12f
                        fitBox.set(r.left + pad, r.top + pad, r.right - pad, r.bottom - pad)
                        drawFitted(canvas, bm, fitBox)
                    }
                }
            }
            dockTabRects = rects

            drawWidePanelPopup(canvas, loop, st, railW, w, h)
        }

        /** The rail-anchored popup: quick strip + panel, or nothing closed. */
        private fun drawWidePanelPopup(
            canvas: Canvas,
            loop: rs.lostcity.client377.game.client.GameLoop,
            st: rs.lostcity.client377.game.client.InterfaceState,
            railW: Float,
            w: Float,
            h: Float,
        ) {
            // engine-driven side modals (trade etc.) ride the panel bitmap,
            // so they force the popup open (chat modals render on the world
            // frame in wide mode and need nothing here)
            if (widePopupSlot == -1 && st.sideModalId != -1 &&
                st.activeIcon in 0 until dockTabRects.size && st.activeIcon != 7
            ) {
                widePopupSlot = st.activeIcon
            }
            val slot = widePopupSlot
            val slotR = if (slot in 0 until dockTabRects.size) dockTabRects[slot] else null
            if (slot < 0 || slotR == null || slot == CHAT_TAB || slot == LOGOUT_TAB) {
                dockPanelRect = null
                dockQuickRects = emptyList()
                return
            }
            val leftRail = slot < 7
            val panel = dock.panel(loop, st.revision)

            // quick strip (same rules as the portrait dock: hidden while the
            // panel itself shows the inventory)
            val inv = if (loop.panelShowsInv()) null else loop.panelInvCom()

            // Size the plate: never cross the far rail, and stay BELOW the
            // top-left chat band (user: chat stays visible) — the panel scale
            // shrinks to fit rather than covering the chat. On short screens
            // the band may take at most 40% before the plate wins space.
            val quickH = minOf(84f, h * 0.11f)
            val reserveQuick = if (inv != null) quickH + 8f else 6f
            val innerW = (w - 2f * (railW + 20f)).coerceAtLeast(240f)
            val minTop = (hudTopInset + 44f + 208f + 10f).coerceAtMost(h * 0.40f)
            // v1.2.0 (skill-guide fix): the plate dodges the floating minimap
            // on EITHER rail side — it draws last and its taps win, so
            // nothing may hide under it. The old rule only moved RIGHT-rail
            // popups and capped the dodge (`coerceAtMost(h*0.55)`), so a
            // tall left-anchored panel (the skill guide on fold-inner
            // screens) grew up into the map. Geometry now comes from the
            // frame's actual map rect via LayoutMath.popupMinTop (tested).
            val map = miniRectThisFrame
            val boxMaxW = minOf(innerW, 560f)
            val effTop = rs.lostcity.client377.shell.fold.LayoutMath.popupMinTop(
                minTop,
                map?.let {
                    rs.lostcity.client377.shell.fold.FloatRect(it.left, it.top, it.right, it.bottom)
                },
                if (leftRail) railW + 16f else w - railW - 16f - boxMaxW,
                if (leftRail) railW + 16f + boxMaxW else w - railW - 16f,
            )
            // Floor kept small: the old 40%-of-canvas floor could force the
            // plate back over the map on short screens; 80px is just enough
            // to stay drawable.
            val maxBoxH = (h - 12f - effTop).coerceAtLeast(80f)
            var scale = 1f
            var pw = 0f
            var ph = 0f
            if (panel != null) {
                scale = minOf(
                    innerW / panel.width,
                    (maxBoxH - reserveQuick) / panel.height,
                ).coerceIn(1f, 4.5f)
                pw = panel.width * scale
                ph = panel.height * scale
            }
            val boxW = (if (panel != null) maxOf(pw, minOf(innerW, 560f)) else minOf(innerW, 560f))
                .coerceAtMost(innerW)
            val boxH = (if (panel != null) ph + reserveQuick else quickH + 4f)
                .coerceAtMost(maxBoxH)

            // anchor on the rail side, vertically centred on the tapped slot
            val x = if (leftRail) railW + 16f else w - railW - 16f - boxW
            val y = (slotR.centerY() - boxH / 2f).coerceIn(effTop, (h - boxH - 12f).coerceAtLeast(effTop))
            val box = RectF(x, y, x + boxW, y + boxH)
            canvas.drawRect(box, platePaint)
            canvas.drawRect(box, plateEdgePaint)

            val quickRects = ArrayList<Pair<Int, RectF>>()
            var innerTop = box.top + 4f
            if (inv != null) {
                val linkType = inv.linkObjType ?: intArrayOf()
                val linkNum = inv.linkObjNumber ?: IntArray(linkType.size)
                val cell = minOf(quickH, boxW / 6f)
                val maxSlots = (boxW / cell).toInt().coerceAtMost(linkType.size)
                var qx = box.left + 4f
                for (i in 0 until maxSlots) {
                    qrTab.set(qx, box.top + 4f, qx + cell - 3f, box.top + 4f + cell)
                    quickRects += i to RectF(qrTab)
                    val obj = linkType.getOrElse(i) { 0 }
                    if (obj > 0) {
                        val bm = dock.itemIcon(loop, obj - 1, linkNum.getOrElse(i) { 0 })
                        if (bm != null) {
                            val pad = cell * 0.12f
                            fitBox.set(qrTab.left + pad, qrTab.top + pad, qrTab.right - pad, qrTab.bottom - pad)
                            drawFitted(canvas, bm, fitBox)
                        }
                    }
                    qx += cell
                }
                innerTop = box.top + 4f + cell + 4f
            }
            dockQuickRects = quickRects

            if (panel != null) {
                val topP = (box.bottom - 4f - ph).coerceAtLeast(innerTop)
                val leftP = box.left + (boxW - pw) / 2f
                val pr = RectF(leftP, topP, leftP + pw, topP + ph)
                srcTab.set(0, 0, panel.width, panel.height)
                dstTab.set(pr.left, pr.top, pr.right, pr.bottom)
                canvas.drawBitmap(panel, srcTab, dstTab, smoothBlit)
                dockPanelRect = pr
                dockPanelScale = scale
                dockPanelOffX = dock.panelOffX
                dockPanelOffY = dock.panelOffY
            } else {
                dockPanelRect = null
            }
        }

        /** Item option menu over the dock (same styling as the world menu). */
        private val fxRingPaint = Paint().apply {
            style = Paint.Style.STROKE
            strokeWidth = 7f
            isAntiAlias = true
        }
        private val fxBgPaint = Paint().apply { color = Color.argb(210, 10, 10, 10) }
        private val fxTextPaint = textPaint(30f, Color.WHITE)
        private val hintBgPaint = Paint().apply { color = Color.argb(205, 18, 14, 8) }
        private val hintTextPaint = textPaint(26f, Color.rgb(255, 226, 130))

        /**
         * Banner while a spell target is armed: the spell phrase plus the
         * mobile cancel affordance (tap outside the world). Mobile UX, not
         * TS-drawn — TS uses the magic cursor instead. Sits just above the
         * interface block: at the world's top it hid behind the status row
         * and the minimap (user feedback, v0.31.1).
         */
        private fun drawTargetHint(canvas: Canvas) {
            val st = worldLoop?.ifaces ?: return
            if (!st.targetMode) return
            val label = st.targetOp + " — tap target (outside world to cancel)"
            val tw = hintTextPaint.measureText(label)
            val cx = canvas.width / 2f
            val ty = (worldDst?.bottom ?: canvas.height.toFloat()) - 22f
            canvas.drawRoundRect(cx - tw / 2 - 18f, ty - 32f, cx + tw / 2 + 18f, ty + 12f, 10f, 10f, hintBgPaint)
            canvas.drawText(label, cx - tw / 2, ty, hintTextPaint)
        }

        /** Ring + action label at the last touch, fading over ~0.45s. */
        private fun drawTouchFx(canvas: Canvas) {
            val fx = touchFx ?: return
            val age = System.currentTimeMillis() - fx.at
            if (age > 450) return
            val k = age / 450f
            val r = 17f + 23f * k
            fxRingPaint.alpha = ((1f - k) * 220f).toInt()
            // red = an interaction picked over plain walking (user feedback)
            fxRingPaint.color =
                if (fx.hot) Color.argb(230, 255, 96, 80) else Color.argb(220, 255, 214, 120)
            canvas.drawCircle(fx.x, fx.y, r, fxRingPaint)
            val label = fx.label ?: return
            fxBgPaint.alpha = ((1f - k) * 210f).toInt()
            fxTextPaint.alpha = ((1f - k) * 255f).toInt()
            fxTextPaint.color = if (fx.hot) Color.rgb(255, 150, 130) else Color.rgb(255, 236, 170)
            val tw = fxTextPaint.measureText(label)
            val tx = fx.x.coerceIn(tw / 2 + 16f, canvas.width - tw / 2 - 16f)
            val ty = (fx.y - 92f).coerceAtLeast(120f)
            canvas.drawRoundRect(
                tx - tw / 2 - 16f, ty - 38f, tx + tw / 2 + 16f, ty + 16f, 12f, 12f, fxBgPaint,
            )
            canvas.drawText(label, tx - tw / 2, ty, fxTextPaint)
        }

        private fun drawDockMenu(canvas: Canvas) {
            val rect = dockMenuRect ?: return
            val items = dockMenu
            if (items.isEmpty()) return
            canvas.drawRect(rect, menuBgPaint)
            canvas.drawRect(rect, menuBorderPaint)
            var y = rect.top + menuRowH * 0.68f + 2f
            for (label in items) {
                canvas.drawText(label.replace(TAG_COLOUR, ""), rect.left + 18f, y, menuTextPaint)
                y += menuRowH
            }
        }

        /** The open world click menu (dark box, gold frame, stripped labels). */
        private fun drawWorldMenu(canvas: Canvas) {
            val items = worldMenu
            val rect = worldMenuRect ?: return
            if (items.isEmpty()) return
            canvas.drawRect(rect, menuBgPaint)
            // slide-to-choose hover (v0.31.20): row under the long-press finger
            val hot = worldMenuHot
            if (hot in items.indices) {
                val top = rect.top + hot * menuRowH
                rowHotRect.set(rect.left + 2f, top, rect.right - 2f, top + menuRowH)
                canvas.drawRect(rowHotRect, menuHotPaint)
            }
            canvas.drawRect(rect, menuBorderPaint)
            var y = rect.top + menuRowH * 0.68f + 2f
            for (item in items) {
                canvas.drawText(
                    item.label.replace(TAG_COLOUR, ""),
                    rect.left + 18f, y, menuTextPaint,
                )
                y += menuRowH
            }
        }

        /**
         * Phase-5 chat echo: newest console lines over the bottom of the
         * world frame (placeholder styling until the full interface layer).
         */
        private val srcTab = android.graphics.Rect()
        private val dstTab = RectF()
        private val qrTab = RectF()

        private val fitBox = RectF()

        /** Blit [bm] into [box] preserving its aspect ratio (centered). */
        private fun drawFitted(canvas: Canvas, bm: Bitmap, box: RectF) {
            val sc = minOf(box.width() / bm.width, box.height() / bm.height)
            val iw = bm.width * sc
            val ih = bm.height * sc
            val cx = box.centerX()
            val cy = box.centerY()
            srcTab.set(0, 0, bm.width, bm.height)
            dstTab.set(cx - iw / 2f, cy - ih / 2f, cx + iw / 2f, cy + ih / 2f)
            canvas.drawBitmap(bm, srcTab, dstTab, smoothBlit)
        }

        /** Greedy word-wrap of [lines] to [textW] px (canvas paint metrics). */
        private fun wrapChat(lines: List<String>, paint: android.graphics.Paint, textW: Float): List<String> {
            val out = ArrayList<String>(lines.size)
            for (raw in lines) {
                var cur = ""
                for (word in raw.split(' ')) {
                    val cand = if (cur.isEmpty()) word else "$cur $word"
                    if (cur.isNotEmpty() && paint.measureText(cand) > textW) {
                        out.add(cur)
                        cur = word
                    } else {
                        cur = cand
                    }
                }
                if (cur.isNotEmpty()) out.add(cur) else if (raw.isEmpty()) out.add("")
            }
            return out
        }

        /**
         * The chat modal (dialogue) composited over the dock's chat box —
         * the cropped interface bitmap (head + speech lines, transparent
         * elsewhere) scaled to the box height and centred. Returns true when
         * drawn, so the caller hides the chat scrollback behind it (the
         * classic client shows the dialogue in the chat box, not under it).
         */
        private var dlgDst = RectF()

        /** v0.31.36: plate hugging the dialogue crop; v0.32.1 khaki (user). */
        private val dlgPlate = RectF()
        private val dlgPlatePaint = Paint().apply { color = Color.argb(240, 185, 168, 135) }
        private val dlgPlateEdgePaint = Paint().apply {
            color = Color.argb(220, 107, 91, 58)
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }

        /** Hit rect + scale of the composited chat-modal overlay (null = none). */
        private var dlgHit: RectF? = null
        private var dlgHitScale = 1f
        private val dlgTapRect = RectF()

        private fun drawChatModalOverBand(canvas: Canvas, band: RectF): Boolean {
            val loop = worldLoop ?: run { dlgHit = null; return false }
            val bm = dock.chatModal(loop) ?: run { dlgHit = null; return false }
            if (bm.isRecycled || bm.width <= 0 || bm.height <= 0) {
                dlgHit = null
                return false
            }
            // Full-width chat box (v0.31.23, same margin maths as
            // drawChatOverlay's wide branch).
            val box = RectF(band.left + 8f, band.top + 2f, band.right - 8f, band.bottom - 2f)
            if (box.height() <= 8f || box.width() <= 8f) {
                dlgHit = null
                return false
            }
            val scale = minOf(box.width() / bm.width, box.height() / bm.height)
            val pw = bm.width * scale
            val ph = bm.height * scale
            val left = box.left + (box.width() - pw) / 2f
            val top = box.top + (box.height() - ph) / 2f
            // v0.31.36 (user: "make dialogue box fit NPC dialogue"): the
            // dialogue gets its OWN classic plate hugging the cropped bitmap
            // — a dark box with a subtle frame around exactly the head +
            // lines + option rows — instead of a bare transparent crop
            // floating inside the full-width chat band.
            dlgPlate.set(left - 10f, top - 8f, left + pw + 10f, top + ph + 8f)
            canvas.drawRoundRect(dlgPlate, 8f, 8f, dlgPlatePaint)
            canvas.drawRoundRect(dlgPlate, 8f, 8f, dlgPlateEdgePaint)
            dlgDst.set(left, top, left + pw, top + ph)
            canvas.drawBitmap(bm, null, dlgDst, smoothBlit)
            // Hit rect stays the BITMAP rect (dlgChatTap remaps through
            // dlgHitScale); the plate is decoration around it.
            dlgTapRect.set(dlgDst)
            dlgHit = dlgTapRect
            dlgHitScale = scale
            return true
        }

        /** Tap on the docked chat-box dialogue: remap to modal-logical coords
         * (the bitmap is the cropped modal bbox, so add the crop offset) and
         * run the interface press. True = the modal consumed it (option-menu
         * button etc.); otherwise the caller falls through to continue/walk.
         */
        fun dlgChatTap(x: Float, y: Float): Boolean {
            val r = dlgHit ?: return false
            if (!r.contains(x, y)) return false
            val loop = worldLoop ?: return false
            val lx = Math.round((x - r.left) / dlgHitScale) + dock.chatOffX
            val ly = Math.round((y - r.top) / dlgHitScale) + dock.chatOffY
            return loop.chatModalTap(lx, ly)
        }

        /** True when (x, y) is inside the composited chat-BAND rect. */
        fun dlgHitContains(x: Float, y: Float): Boolean = dlgHit?.contains(x, y) == true

        private fun drawChatOverlay(canvas: Canvas, dst: RectF, suppressLines: Boolean = false, asBand: Boolean = false) {
            val lines = worldLoop?.chatLines(5) ?: return
            if (lines.isEmpty()) return
            val wide = dst.width() > 800f // dock mode
            val band = wide || asBand
            val pad = 8f
            val lh = if (wide) 36f else if (asBand) 24f else 17f
            if (band) {
                // v0.31.23 (user: "dialogue/chat all the way across"): the chat
                // band spans the full dock width; only a small page margin.
                val band = RectF(dst.left + pad, dst.top + 2f, dst.right - pad, dst.bottom - 2f)
                canvas.drawRect(band, chatBandPaint)
                // v0.31.36: while the dialogue owns the band, skip the band's
                // frame — the dialogue's own plate is the visible box (the
                // band frame peeked out as stray edge slivers beside it).
                if (suppressLines) return
                canvas.drawRect(band, plateEdgePaint)
                val maxLines = ((band.height() - 2f * pad) / lh).toInt().coerceAtLeast(1)
                var y = band.top + pad + 28f
                // chat text wraps at the band width (user: ellipsis cut it off)
                for (t in wrapChat(lines, chatPaint, band.width() - 2f * pad).takeLast(maxLines)) {
                    canvas.drawText(t, band.left + pad + 1, y + 1, chatShadowPaint)
                    canvas.drawText(t, band.left + pad, y, chatPaint)
                    y += lh
                }
                return
            }
            val bottom = dst.bottom - hudBottomInset
            val wrapped = wrapChat(lines, chatPaint, dst.width() - 2f * pad)
            var y = bottom - pad - lh * (wrapped.size - 1)
            for (line in wrapped) {
                canvas.drawText(line, dst.left + pad + 1, y + 1, chatShadowPaint)
                canvas.drawText(line, dst.left + pad, y, chatPaint)
                y += lh
            }
        }

        /** Letterbox [srcW]x[srcH] into the surface, keeping clear of the hinge (§5.3). */
        private fun fit(srcW: Int, srcH: Int, w: Int, h: Int): RectF {
            val r = LayoutMath.fitAvoidingHinge(srcW, srcH, w, h, hingeRect?.toLayout())
            return RectF(r.left, r.top, r.right, r.bottom)
        }

        /** Letterbox the 765:503 placeholder frame (same fit as web `setSize('auto')`). */
        private fun fitRect(w: Int, h: Int): RectF = fit(LOGICAL_W, LOGICAL_H, w, h)

        private fun textPaint(size: Float, color: Int) = Paint().apply {
            this.color = color
            textSize = size
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
            isAntiAlias = true
        }

        private fun sleepQuietly(ms: Long) {
            try {
                sleep(ms)
            } catch (_: InterruptedException) {
                interrupt()
            }
        }
    }

    /** v1.2.0: the form clears its failure text on the next keystroke. */
    fun clearLoginFailure() {
        lastLoginFailure.value = null
    }

    /** Send public chat from the shell IME dialog (v0.29 S1); no-op pre-world. */
    fun sendChat(text: String) {
        val loop = worldLoop ?: return
        val msg = text.trim()
        if (msg.isEmpty()) return
        scope.launch(kotlinx.coroutines.Dispatchers.Default) { runCatching { loop.say(msg) } }
    }

    /** Chat lines band inside the dock (shared draw + layout). */
    private fun chatBandHeight(dockH: Float) =
        ((dockH * 0.21f).coerceIn(110f, 185f)).coerceAtMost(dockH * 0.40f)

    companion object {
        const val LOGICAL_W = 765

        /** #19: extra world rows above the screen-aspect fit (user ask "window +30"). */
        const val WORLD_BONUS_ROWS = 30
        const val LOGICAL_H = 503

        /** Rail tabs repurposed for the touch shell. */
        const val CHAT_TAB = 14 // shell-only slot under music: opens the chat composer
        const val LOGOUT_TAB = 10 // was logout panel — disconnects to the title

        // Minimap size fractions moved to LayoutMath (v1.2.0 placement math).

        /** RS colour tags (`@red@`) stripped for canvas text. */
        private val TAG_COLOUR = Regex("@[a-z0-9]{3}@")
        // v0.31.11 (bug #12): 33 ms made the compositor a 24 fps ceiling.
        // lockHardwareCanvas self-throttles when SurfaceFlinger's queue is
        // full, so 16 ms is a cap, not an extra wait.
        private const val FRAME_DELAY_MS = 16L
        private val COLOR_BG = Color.rgb(5, 8, 5)
        private val COLOR_GREEN = Color.rgb(4, 168, 0)
        private val COLOR_TEXT = Color.rgb(216, 240, 208)
        private val COLOR_DIM = Color.rgb(120, 150, 110)
        private val COLOR_RED = Color.rgb(255, 85, 68)
    }
}

/**
 * Canvas-stall watchdog (v0.28.9 debug): when neither the logic cycle nor
 * the world render advances, dump the suspects' stacks to logcat so a frozen
 * canvas names its hang instead of guessing. Ticks also prove the *process*
 * itself is unfrozen (a cgroup-frozen app logs nothing at all).
 */
private class StallWatchdog(private val loop: rs.lostcity.client377.game.client.GameLoop) :
    Thread("lc377-watchdog") {

    init {
        isDaemon = true
    }

    override fun run() {
        var lastC = -1L
        var lastR = -1L
        var stallTicks = 0
        var cycleStallTicks = 0
        var aliveTick = 0
        while (true) {
            try {
                sleep(4000)
            } catch (_: InterruptedException) {
                return // world replaced: stop ticking
            }
            // The world this loop belongs to is gone (BACK → login): retire.
            // Without this, every re-login leaks a watchdog that "detects" a
            // 400 s deadlock in the *old* world while the *new* one is fine.
            if (loop.closed) {
                GameLog.i("LC377", "wd retired (loop closed)")
                return
            }
            val c = loop.cycleBeats.get()
            val r = loop.renderBeats.get()
            if (c != lastC || r != lastR) {
                stallTicks = 0
                aliveTick++
                // Cycle-only stall (v0.31.4): the render keeps publishing
                // while the game-cycle pump hangs — the observed
                // loopCycle-frozen face. Name it with the cycle phase +
                // stacks instead of leaving it invisible to the both-dead
                // detector above.
                if (c == lastC && lastC >= 0) {
                    cycleStallTicks++
                    if (cycleStallTicks == 8 || cycleStallTicks == 40) {
                        GameLog.e(
                            "LC377",
                            "wd CYCLE-ONLY stall ${cycleStallTicks * 4}s " +
                                "cycle=$c(${loop.cyclePhase})",
                        )
                        dumpSuspects()
                    }
                } else {
                    cycleStallTicks = 0
                }
            } else {
                stallTicks++
                GameLog.w(
                    "LC377",
                    "wd STALL ${stallTicks * 4}s cycle=$c(${loop.cyclePhase}) render=$r(${loop.renderPhase})",
                )
                if (stallTicks == 2 || stallTicks == 8 || stallTicks == 30) {
                    dumpSuspects()
                }
            }
            lastC = c
            lastR = r
        }
    }

    private fun dumpSuspects() {
        val sb = StringBuilder()
        for ((t, stack) in java.lang.Thread.getAllStackTraces()) {
            val name = t.name
            if (!(name.contains("DefaultDispatcher") || name == "main" ||
                    name.contains("lc377") || name.contains("OkHttp"))
            ) {
                continue
            }
            sb.setLength(0)
            sb.append("== ").append(name).append(" ").append(t.state).append('\n')
            for (i in 0 until minOf(12, stack.size)) {
                sb.append("  at ").append(stack[i]).append('\n')
            }
            GameLog.e("LC377", sb.toString())
        }
    }
}
