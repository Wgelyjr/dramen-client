package rs.lostcity.client377.game.client

import rs.lostcity.client377.shell.GameLog
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import rs.lostcity.client377.game.constants.ClientProt
import rs.lostcity.client377.game.dash3d.BuildArea
import rs.lostcity.client377.game.dash3d.EntityUpdates
import rs.lostcity.client377.game.dash3d.LocAngle
import rs.lostcity.client377.game.dash3d.LocShape
import rs.lostcity.client377.game.dash3d.World
import rs.lostcity.client377.game.net.GameSession
import rs.lostcity.client377.game.net.LoginResult
import rs.lostcity.client377.game.net.LoginSession
import rs.lostcity.client377.game.net.OnDemandClient

/**
 * The client world-loop spine (plan phase 3→4): log in, read the spawn zone
 * from `REBUILD_NORMAL`, build that zone's world on demand (with entity model
 * + animation prefetch), decode `NPC_INFO`/`PLAYER_INFO` into an
 * [EntityUpdates], and render camera-controlled perspective frames that
 * include the live entities. The caller drives [cycleAndRender] once per
 * frame; each call is one client cycle (movement + animation tick + render),
 * mirroring the TS `gameLoop`.
 *
 * All entity/world access is under [entities] monitor; [tick] (pump) and
 * [cycleAndRender] must be called from the loop's threads with it held where
 * noted ([GameSession.pump] takes it itself).
 */
class GameLoop(
    private val http: OkHttpClient,
    private val host: String,
    viewWidth0: Int = ScenePreview.WIDTH,
    viewHeight0: Int = ScenePreview.HEIGHT,
    private val cacheStore: java.io.File? = null,
    /** TLS to a public reverse-proxied engine (`wss://host`, v0.31.28). */
    private val secure: Boolean = false,
) {
    private val base = "${if (secure) "https" else "http"}://$host"
    private val wsUrl = "${if (secure) "wss" else "ws"}://$host"

    /**
     * Cache files are per-world-server: a 289 fork's `loc.dat` (5,117 locs)
     * and a 377 engine's diverge, and sharing one directory meant switching
     * worlds crashed the world build on the other's ids (v0.31.29). Every
     * master/on-demand file now lives under a host-scoped directory.
     */
    private val cacheRoot: java.io.File? =
        cacheStore?.resolve(host.replace(':', '_').replace(Regex("[^A-Za-z0-9._-]"), "_"))?.also { it.mkdirs() }

    private var session: GameSession? = null

    /**
     * Freeze/unfreeze the network pump. Since v0.32.0 the live path NEVER
     * pauses (TS never pauses: REBUILD rebases in place and the scene gate
     * waits without blocking the pump); kept for the rebase regression
     * harness, which drives a rebuild mid-batch on purpose.
     */
    fun setPumpPaused(paused: Boolean) {
        session?.rebuildPause = paused
    }

    /** The server stream died mid-flight (see GameSession.pump): the cycle
     *  keeps pumping nothing, only the canvas stays alive — the historical
     *  "frozen idle" face. Surfaced by the shell since v0.31.5. */
    val connectionDead: Boolean get() = session?.connected == false

    /**
     * ms since the last inbound byte (huge before login). The engine writes
     * every 300 ms cycle, so a healthy online session is never older than
     * ~1.5 s; used by the shell's resume heal to spot a socket killed by
     * background network restrictions without waiting for its own timeout.
     */
    fun inboundAgeMs(): Long = session?.let {
        if (it.lastInAt == 0L) Long.MAX_VALUE / 4 else System.currentTimeMillis() - it.lastInAt
    } ?: (Long.MAX_VALUE / 4)
    val disconnectReason: String? get() = session?.disconnectReason

    private var renderer = WorldRenderer(viewWidth0, viewHeight0)

    /** LRU of size → (renderer, vis table copy) — see [setViewport]. */
    private val rendererCache = LinkedHashMap<Long, Pair<WorldRenderer, ByteArray>>(4, 0.75f, true)

    /** Background viewport build in flight (v0.31.5) — see [setViewport]. */
    private var pendingBuildKey = -1L
    @Volatile private var builtRenderer: Pair<Long, WorldRenderer>? = null

    /** Current render viewport (frustum window) size; see [setViewport]. */
    var viewWidth = viewWidth0
        private set
    /** Settings toggle: clip the render top to the player level (v0.31.1). */
    @Volatile var hideRoofs = false
    var viewHeight = viewHeight0
        private set

    /**
     * Size of the buffer [renderScene] returns — read the *renderer* that
     * produced the frame, never the mutable request fields (a surface resize
     * mid-frame would otherwise pair an old frame with new-row-stride dims).
     */
    val viewFrame: Pair<Int, Int> get() = renderer.width to renderer.height


    /**
     * Resize the render viewport (v0.28.12 dynamic viewport). Rebuilds the
     * renderer for the new frustum window — the projection is unchanged, the
     * camera just sees a wider/taller slice, so no stretching. Building a
     * size for the first time costs ~1.5 s, so v0.31.5 builds happen on a
     * background thread (frames keep flowing on the old renderer) and every
     * built size is cached for instant revisit. Takes the entity lock: safe
     * to call from any thread while rendering.
     */
    fun setViewport(width: Int, height: Int) {
        val w = width.coerceIn(64, 2048)
        val h = height.coerceIn(64, 2048)
        if (w == viewWidth && h == viewHeight) return
        val key = w.toLong() shl 16 or h.toLong()
        val ents = entities
        fun swap() {
            reapBuiltLocked()
            if (w == viewWidth && h == viewHeight) return
            val hit = rendererCache[key]
            if (hit != null) {
                rs.lostcity.client377.game.dash3d.World.visBackingRestore(hit.second)
                renderer = hit.first
                viewWidth = w
                viewHeight = h
                return
            }
            // miss: build off-thread; the old renderer keeps serving frames
            // until then, so a new zoom size never hitches the canvas
            startBuildLocked(w, h, key)
        }
        if (ents != null) synchronized(ents) { swap() } else swap()
    }

    /** Reap a finished background build into the size cache (lock held). */
    private fun reapBuiltLocked() {
        builtRenderer?.let { (bk, r) ->
            if (bk == pendingBuildKey) pendingBuildKey = -1L
            builtRenderer = null
            rendererCache[bk] = r to r.visTable
            while (rendererCache.size > 6) {
                rendererCache.remove(rendererCache.keys.first())
            }
        }
    }

    /** Kick the off-thread renderer build (lock held). One build may be in
     * flight at a time: two threads sharing the single `builtRenderer` slot
     * could strand `pendingBuildKey` on a superseded size and never deliver
     * the requested one (latent pre-v0.31.10 race, hit for real once pinches
     * request sizes speculatively mid-gesture). */
    private fun startBuildLocked(w: Int, h: Int, key: Long) {
        if (pendingBuildKey == key || pendingBuildKey != -1L) return
        pendingBuildKey = key
        val build = Thread {
            val r = WorldRenderer(w, h, bindGlobals = false)
            builtRenderer = key to r
        }
        build.name = "lc377-vp-build"
        build.isDaemon = true
        build.start()
    }

    /** True once [setViewport] for (w,h) would adopt immediately (v0.31.10:
     * lets the pinch loop adopt enlarged zoom-out windows mid-gesture). */
    fun viewportReady(width: Int, height: Int): Boolean {
        val w = width.coerceIn(64, 2048)
        val h = height.coerceIn(64, 2048)
        if (w == viewWidth && h == viewHeight) return true
        val key = w.toLong() shl 16 or h.toLong()
        val ents = entities
        fun check(): Boolean {
            reapBuiltLocked()
            return rendererCache.containsKey(key)
        }
        return if (ents != null) synchronized(ents) { check() } else check()
    }

    /** Start building the renderer for (w,h) WITHOUT adopting it (v0.31.10
     * speculative warm-up while a pinch zoom-out is still in flight, so the
     * settle/adoption is a cache hit instead of a ~0.5-1.5 s wait). */
    fun prebuildViewport(width: Int, height: Int) {
        val w = width.coerceIn(64, 2048)
        val h = height.coerceIn(64, 2048)
        if (w == viewWidth && h == viewHeight) return
        val key = w.toLong() shl 16 or h.toLong()
        val ents = entities
        fun go() {
            reapBuiltLocked()
            if (rendererCache.containsKey(key)) return
            startBuildLocked(w, h, key)
        }
        if (ents != null) synchronized(ents) { go() } else go()
    }

    private var world: World? = null
    private var groundh: Array<Array<IntArray>>? = null
    private var mapl: Array<Array<ByteArray>>? = null

    /** Live entities once the world is built (null before). */
    var entities: EntityUpdates? = null
        private set

    /** Per-level collision maps of the built zone (walk routing). */
    private var collision: Array<rs.lostcity.client377.game.dash3d.CollisionMap?>? = null

    /**
     * Zone base the CURRENT [world]/[mapl]/[collision] arrays belong to,
     * written by [loadWorld] after the arrays swap in (volatile so the
     * render loop cannot pair them with an older write). The pump rebases
     * `entities.baseX/Z` the moment RebuildNormal decodes, seconds before
     * loadWorld replaces the arrays; without this pairing the render loop
     * rebuilt the minimap raster from the OLD zone's arrays labeled with
     * the NEW base, and MiniMap's (level, base) key then locked that
     * mislabeled raster in — the user's "map content offset under the dot"
     * (v0.31.40).
     */
    @Volatile private var mapBaseX = Int.MIN_VALUE
    @Volatile private var mapBaseZ = Int.MIN_VALUE

    /** TS minimap pipeline (raster + dots), frame published for the shell. */
    val miniMap = MiniMap()

    /** True once [miniMap] has produced at least one frame. */
    var miniDrawn = false
        private set

    /** Walk router (TS `tryMove`). */
    private val walker = PlayerWalker()

    /** TS `orbitCameraX/Z` — smoothed follow eye (phase-4 camera). */
    private var orbitX = 0
    private var orbitZ = 0

    /** Background model fetcher (live js5 misses during entity composition). */
    private var fetcher: ModelFetcher? = null

    // ---- audio (music + sfx) ------------------------------------------------
    /** Own store for the `sounds` jag + on-demand archive 2 (.mid songs). */
    private var audioStore: rs.lostcity.client377.game.cache.CacheStore? = null
    private val audioScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob(),
    )

    /**
     * Load `sounds.dat` (JagFX synths) and open the song fetcher (on-demand
     * archive 2). Safe to call once per world after [loadWorld]; failures only
     * silence the corresponding audio (music and sfx are independent).
     */
    suspend fun initAudio() {
        val dir = cacheRoot ?: return
        if (audioStore != null) return
        try {
            val store = rs.lostcity.client377.game.cache.CacheStore(http, base, dir)
            audioStore = store
            runCatching {
                val dat = store.jagFile("sounds").read("sounds.dat")
                if (dat != null) rs.lostcity.client377.game.sound.AudioEngine.initJagFx(dat)
            }.onFailure {
                rs.lostcity.client377.shell.GameLog.w("LC377", "sounds.dat unavailable: ${it.message}")
            }
            rs.lostcity.client377.game.sound.AudioEngine.songFetcher = { id ->
                audioScope.launch {
                    val bytes = runCatching { store.requestFile(2, id) }
                        .onFailure {
                            rs.lostcity.client377.shell.GameLog.w(
                                "LC377",
                                "song fetch $id failed: ${it.message}",
                            )
                        }
                        .getOrNull()
                    rs.lostcity.client377.game.sound.AudioEngine.onSongData(id, bytes)
                }
            }
        } catch (t: Throwable) {
            rs.lostcity.client377.shell.GameLog.w("LC377", "audio init unavailable: ${t.message}")
        }
    }

    /** Release the audio store (song fetcher dies with the world). */
    fun closeAudio() {
        rs.lostcity.client377.game.sound.AudioEngine.songFetcher = null
        audioScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        runCatching { audioStore?.close() }
        audioStore = null
    }

    val snapshot get() = session?.snapshot
    val connected get() = session != null

    /** Interface engine (docs/android-ui-plan.md S3): live after [loadWorld]. */
    var ifaces: InterfaceState? = null
        private set

    /** Panel roots in TS draw order (modal captures, side/chat below). */
    fun mainModalRoot(): rs.lostcity.client377.game.config.IfType? =
        ifaces?.mainModalId?.takeIf { it != -1 }?.let { rs.lostcity.client377.game.config.IfType.list.getOrNull(it) }

    /** The side panel: sideModal override, else the active tab's panel. */
    fun sidePanelRoot(): rs.lostcity.client377.game.config.IfType? {
        val st = ifaces ?: return null
        val id = if (st.sideModalId != -1) st.sideModalId else st.sideIcon.getOrElse(st.activeIcon) { -1 }
        return if (id == -1) null else rs.lostcity.client377.game.config.IfType.list.getOrNull(id)
    }

    /** The tutorial overlay root opened by TUT_OPEN (6179 in TI). */
    fun tutRoot(): rs.lostcity.client377.game.config.IfType? =
        ifaces?.tutComId?.takeIf { it != -1 }?.let { rs.lostcity.client377.game.config.IfType.list.getOrNull(it) }

    /**
     * The dock content box's interface: side modal / active tab panel, else
     * the tutorial overlay (tutorial island clears the play tabs, so the
     * tut text panel is the only content the engine drives there).
     */
    /** True while the shell's dock renders the chat modal (skip in-world). */
    @Volatile var dockOwnsChatModal = false

    fun panelContentRoot(): rs.lostcity.client377.game.config.IfType? =
        sidePanelRoot() ?: tutRoot()

    fun chatRoot(): rs.lostcity.client377.game.config.IfType? =
        ifaces?.chatModalId?.takeIf { it != -1 }?.let { rs.lostcity.client377.game.config.IfType.list.getOrNull(it) }

    /**
     * Tap the chat modal at *modal-logical* coordinates (origin = modal root,
     * as produced by the shell's chat-box overlay remapping). Consumes the
     * tap ONLY for an actionable component (option rows / buttons through
     * [InterfaceState.act]); dead space inside the modal returns false so the
     * shell falls through to click-to-continue.
     */
    fun chatModalTap(x: Int, y: Int): Boolean {
        val st = ifaces ?: return false
        val root = chatRoot() ?: return false
        val hit = st.press(x, y, root, 0, 0) ?: return false
        if (hit.type == rs.lostcity.client377.game.config.ComponentType.TYPE_INV) {
            val slot = st.slotAt(hit, x, y, hitScreenX(hit, 0, 0), hitScreenY(hit, 0, 0), rootScroll(hit))
            val labels = st.act(hit, slot) ?: return false
            st.pressedCom = hit.id
            return labels.isNotEmpty()
        }
        // A component with a buttonType (option rows, the continue button)
        // presses; plain text and containers (-1) fall through to
        // click-to-continue in the shell. Clientcode buttons (design kit,
        // gender, Accept, logout) run their handler inside
        // InterfaceState.sendIfButton — exactly once per press, TS-style.
        if (hit.buttonType < 0 && hit.clientCode == 0) return false
        st.pressButton(hit)
        st.pressedCom = hit.id
        return true
    }

    /**
     * Tap at *world-viewport* coordinates against the interface layer exactly
     * as [drawInterfaceOverlays] composites it: the main modal consumes every
     * tap while open (TS mouse-loop modal priority), the main overlay takes
     * presses next, then the chat console modal / tutorial overlay riding the
     * chat strip. Buttons fire through [InterfaceState.act] (IF_BUTTON); an
     * inventory press returns its option labels for the UI to show a menu.
     * Null = tap not consumed (the caller may walk).
     */
    /**
     * Click-to-continue while a P_COUNTDIALOG script dialog is open (engine
     * counts the dialog against dialogInputOpen). True when the tap was
     * consumed resuming the dialog (the caller must not walk).
     */
    fun resumeCountDialog(): Boolean {
        val st = ifaces ?: return false
        val ents = entities ?: return false
        synchronized(ents) {
            if (!st.dialogInputOpen) return false
            st.sendCountDialog(0)
            return true
        }
    }

    /**
     * Click-to-continue while a P_PAUSEBUTTON dialogue is open (chatnpc
     * flow: the NPC chat modal's continue button resumes the script).
     */
    fun resumePauseDialog(): Boolean {
        val st = ifaces ?: return false
        val ents = entities ?: return false
        synchronized(ents) {
            if (!st.pauseDialogOpen() || st.resumedPauseButton) return false
            st.resumePauseDialog()
            return true
        }
    }

    /** Any open script dialog (numeric count or pause-continue): one click. */
    fun resumeDialogClick(): Boolean = resumeCountDialog() || resumePauseDialog()

    /**
     * True when *world-viewport* coords (ix, iy) land inside the chat
     * window the dialogue draws in. v0.31.41 (user rule): the dialogue
     * captures click-to-continue ONLY where it draws — the shell gates
     * [resumeDialogClick] behind this. Mirrors the chat-strip geometry of
     * [interfaceTap]; false while the shell docks the modal over its own
     * band (the shell checks its band rect instead — `dockOwnsChatModal`).
     */
    fun chatWindowHit(ix: Int, iy: Int): Boolean {
        val st = ifaces ?: return false
        if (dockOwnsChatModal) return false
        val root = chatRoot() ?: return false
        val ox: Int
        val oy: Int
        if (st.legacy && st.chatModalId != -1) {
            val r = legacyChatRect(root)
            ox = r[0]
            oy = r[1]
        } else {
            ox = (viewWidth - root.width) / 2
            oy = (viewHeight - Panel.CHAT_H - root.height).coerceAtLeast(0)
        }
        return ix in ox until ox + root.width && iy in oy until oy + root.height
    }

    fun interfaceTap(x: Int, y: Int): List<String>? {
        val st = ifaces ?: return null
        mainModalRoot()?.let { root ->
            if (st.legacy) {
                // 289 modals are authored for the fixed 765x506 screen; the
                // world draws them scale-fit (legacyModalRect), so hit-test
                // through the same transform.
                val r = legacyModalRect(root)
                if (r[2] != root.width) {
                    val mx = (x - r[0]).toLong() * root.width / r[2]
                    val my = (y - r[1]).toLong() * root.height / r[3]
                    if (mx !in 0 until root.width || my !in 0 until root.height) return emptyList() // modal swallows taps
                    val labels = tapComponent(st, root, mx.toInt(), my.toInt(), 0, 0)
                    return labels ?: emptyList()
                }
            }
            val ox = (viewWidth - root.width) / 2
            val oy = (viewHeight - root.height) / 2
            val labels = tapComponent(st, root, x, y, ox, oy)
            return labels ?: emptyList() // modal open: even dead space is consumed
        }
        rs.lostcity.client377.game.config.IfType.list.getOrNull(st.mainOverlayId)?.let { root ->
            if (st.legacy) {
                // 289 overlays (tutorial) are 765x506-screen authored: the
                // world scale-fits them (drawLegacyScaledModal), so taps map
                // through the same rect — centered placement pushes the
                // "continue" row below the fold and strands the tutorial.
                val r = legacyModalRect(root)
                if (r[2] != root.width) {
                    val mx = (x - r[0]).toLong() * root.width / r[2]
                    val my = (y - r[1]).toLong() * root.height / r[3]
                    if (mx in 0 until root.width && my in 0 until root.height) {
                        tapComponent(st, root, mx.toInt(), my.toInt(), 0, 0)?.let { return it }
                    }
                    // TS: the tutorial overlay is a hint layer — a click that
                    // hits no interactive component falls through to the
                    // world (swallowing it strands the player, v0.31.32).
                    return null
                }
            }
            val ox = (viewWidth - root.width) / 2
            val oy = (viewHeight - root.height) / 2
            tapComponent(st, root, x, y, ox, oy)?.let { return it }
        }
        val chatY = viewHeight - Panel.CHAT_H
        // The chat modal hit area only exists in the world while the world
        // draws it; when the shell docks it over the chat box (v0.31.17),
        // world taps must pass through (dock taps advance the dialogue via
        // resumeDialogClick instead). The tutorial overlay always rides the
        // dock panel, so it keeps its hit-test.
        val stRoot = (if (dockOwnsChatModal) null else chatRoot())
            ?: rs.lostcity.client377.game.config.IfType.list.getOrNull(st.tutComId)
        stRoot?.let { root ->
            val ox: Int
            val oy: Int
            if (st.legacy && st.chatModalId != -1) {
                val r = legacyChatRect(root)
                ox = r[0]
                oy = r[1]
            } else {
                ox = (viewWidth - root.width) / 2
                oy = (chatY - root.height).coerceAtLeast(0)
            }
            tapComponent(st, root, x, y, ox, oy)?.let { return it }
        }
        return null
    }

    /**
     * Long-press (right-click equivalent) over the interface layer:
     *  * an item slot in a MODAL inventory (bank grid) opens its full option
     *    menu — labels only, the shell shows them and executes the pick via
     *    [panelItemMenu] against pressedCom/pressedSlot (TS right-click on a
     *    slot → option list; v0.31.34, long-press used to fall through to the
     *    world and open the walk menu through the bank window);
     *  * a press on any other modal component or the modal's dead space is
     *    CONSUMED with no menu (an empty list) — right-click never acts
     *    through an open main modal;
     *  * overlays/chat modals fall through on a miss like [interfaceTap].
     * Null = the interface did not take the press (world menu proceeds).
     */
    fun interfaceLongPress(x: Int, y: Int): List<String>? {
        val st = ifaces ?: return null
        mainModalRoot()?.let { root ->
            if (st.legacy) {
                val r = legacyModalRect(root)
                if (r[2] != root.width) {
                    val mx = ((x - r[0]).toLong() * root.width / r[2]).toInt()
                    val my = ((y - r[1]).toLong() * root.height / r[3]).toInt()
                    if (mx !in 0 until root.width || my !in 0 until root.height) return emptyList()
                    return longPressComponent(st, root, mx, my, 0, 0) ?: emptyList()
                }
            }
            val ox = (viewWidth - root.width) / 2
            val oy = (viewHeight - root.height) / 2
            return longPressComponent(st, root, x, y, ox, oy) ?: emptyList()
        }
        rs.lostcity.client377.game.config.IfType.list.getOrNull(st.mainOverlayId)?.let { root ->
            if (st.legacy) {
                val r = legacyModalRect(root)
                if (r[2] != root.width) {
                    val mx = ((x - r[0]).toLong() * root.width / r[2]).toInt()
                    val my = ((y - r[1]).toLong() * root.height / r[3]).toInt()
                    if (mx in 0 until root.width && my in 0 until root.height) {
                        longPressComponent(st, root, mx, my, 0, 0)?.let { return it }
                    }
                    return null
                }
            }
            val ox = (viewWidth - root.width) / 2
            val oy = (viewHeight - root.height) / 2
            longPressComponent(st, root, x, y, ox, oy)?.let { return it }
        }
        return null
    }

    /** [interfaceLongPress] on one root: labels for a filled slot, empty
     * list to consume, null when the point hits nothing. */
    private fun longPressComponent(
        st: InterfaceState,
        root: rs.lostcity.client377.game.config.IfType,
        x: Int,
        y: Int,
        ox: Int,
        oy: Int,
    ): List<String>? {
        val hit = st.press(x, y, root, ox, oy) ?: return null
        if (hit.type == rs.lostcity.client377.game.config.ComponentType.TYPE_INV) {
            val slot = st.slotAt(hit, x, y, hitScreenX(hit, ox, oy), hitScreenY(hit, ox, oy), rootScroll(hit))
            if (slot >= 0 && (hit.linkObjType?.getOrNull(slot) ?: 0) > 0) {
                st.pressedCom = hit.id
                st.pressedSlot = slot
                return st.runItemMenuLabels(hit, slot)
            }
            return emptyList()
        }
        return emptyList()
    }

    /** Modal layer currently being drag-scrolled (component id, -1 none). */
    @Volatile private var modalScrollTarget = -1

    /**
     * Drag START over the interface layer (v0.31.34, user: "swiping does not
     * scroll the bank interface"): true when (x, y) sits inside a scrollable
     * layer of the open MAIN MODAL — the drag then scrolls that layer
     * ([interfaceModalScroll]) instead of orbiting the camera.
     */
    fun interfaceScrollStart(x: Int, y: Int): Boolean {
        modalScrollTarget = -1
        val st = ifaces ?: return false
        val root = mainModalRoot() ?: return false
        if (st.legacy) {
            val r = legacyModalRect(root)
            if (r[2] != root.width) {
                val mx = ((x - r[0]).toLong() * root.width / r[2]).toInt()
                val my = ((y - r[1]).toLong() * root.height / r[3]).toInt()
                if (mx !in 0 until root.width || my !in 0 until root.height) return false
                val layer = rs.lostcity.client377.game.client.InterfaceRenderer
                    .scrollLayerFor(root, mx, my, 0, 0, 0)
                modalScrollTarget = layer?.id ?: -1
                return layer != null
            }
        }
        val ox = (viewWidth - root.width) / 2
        val oy = (viewHeight - root.height) / 2
        val layer = rs.lostcity.client377.game.client.InterfaceRenderer
            .scrollLayerFor(root, x, y, ox, oy, 0)
        modalScrollTarget = layer?.id ?: -1
        return layer != null
    }

    /** Scroll the modal layer grabbed by [interfaceScrollStart] (TS drag
     * on the scrolled layer / wheel). Returns false at the clamp. */
    fun interfaceModalScroll(dy: Int): Boolean {
        val target = rs.lostcity.client377.game.config.IfType.list.getOrNull(modalScrollTarget) ?: return false
        val max = (target.scrollHeight - target.height).coerceAtLeast(0)
        val next = (target.scrollPos + dy).coerceIn(0, max)
        if (next == target.scrollPos) return false
        target.scrollPos = next
        ifaces?.bump()
        return true
    }

    /**
     * Where the 289 chat-dialog root rides: the 2004 client draws it inside
     * the chat box (components carry chat-area-relative coordinates, head at
     * x=34, option rows at x=111). Measure the children, center that block
     * horizontally and bottom-anchor it at the foot of the world — thumb
     * territory on a phone, never clipped off-screen.
     */
    private fun legacyChatRect(root: rs.lostcity.client377.game.config.IfType): IntArray {
        var minX = Int.MAX_VALUE
        var maxX = 0
        var maxY = 0
        val kids = root.children
        if (kids != null) {
            for (i in kids.indices) {
                val c = rs.lostcity.client377.game.config.IfType.list.getOrNull(kids[i]) ?: continue
                val cx = (root.childX?.getOrNull(i) ?: 0) + c.x
                val cy = (root.childY?.getOrNull(i) ?: 0) + c.y
                if (cx < minX) minX = cx
                if (cx + c.width > maxX) maxX = cx + c.width
                if (cy + c.height > maxY) maxY = cy + c.height
            }
        }
        if (minX > maxX) { minX = 0; maxX = root.width; maxY = root.height }
        val ox = (viewWidth - (minX + maxX)) / 2
        val oy = (viewHeight - maxY - 4).coerceAtLeast(0)
        return intArrayOf(ox, oy)
    }

    /**
     * Screen rect of a 289 main-modal/overlay root: the 2004 screen is a
     * fixed 765x506 canvas, so a root larger than the phone's world viewport
     * (bank = full screen) is scaled DOWN to fit (centered, letterboxed)
     * exactly like the 2004 screen was scaled on desktop. Returns
     * [dx, dy, dw, dh]; scale 1 keeps the old centered placement.
     */
    private fun legacyModalRect(root: rs.lostcity.client377.game.config.IfType): IntArray {
        if (root.width <= 0 || root.height <= 0 || (root.width <= viewWidth && root.height <= viewHeight)) {
            return intArrayOf((viewWidth - root.width) / 2, (viewHeight - root.height) / 2, root.width.coerceAtLeast(1), root.height.coerceAtLeast(1))
        }
        val s = minOf(viewWidth.toFloat() / root.width, viewHeight.toFloat() / root.height)
        val dw = (root.width * s).toInt().coerceAtLeast(1)
        val dh = (root.height * s).toInt().coerceAtLeast(1)
        return intArrayOf((viewWidth - dw) / 2, (viewHeight - dh) / 2, dw, dh)
    }

    /**
     * Render [root] at native size into a scratch buffer and nearest-neighbor
     * scale-blend it into [out] at [rect] (289 full-screen modals only; the
     * interface renderer has no per-call scale, so scale through a blit).
     */
    private var legacyScratch: IntArray? = null

    private fun drawLegacyScaledModal(out: IntArray, st: InterfaceState, root: rs.lostcity.client377.game.config.IfType, rect: IntArray, cycle: Int) {
        val w = root.width
        val h = root.height
        val buf = legacyScratch?.takeIf { it.size == w * h } ?: IntArray(w * h).also { legacyScratch = it }
        java.util.Arrays.fill(buf, 0)
        rs.lostcity.client377.game.graphics.Pix2D.setPixels(buf, w, h)
        InterfaceRenderer.drawInterface(st, root, 0, 0, 0, cycle)
        val dw = rect[2]
        val dh = rect[3]
        val stepX = (w shl 16) / dw
        val stepY = (h shl 16) / dh
        for (dy in 0 until dh) {
            val sy = (dy * stepY) ushr 16
            val srow = sy * w
            var drow = (rect[1] + dy) * viewWidth + rect[0]
            for (dx in 0 until dw) {
                val c = buf[srow + ((dx * stepX) ushr 16)]
                if (c != 0) out[drow] = c
                drow++
            }
        }
        rs.lostcity.client377.game.graphics.Pix2D.setPixels(out, viewWidth, viewHeight)
    }

    /** Press [root]'s component at viewport (x, y) anchored at (ox, oy). */
    private fun tapComponent(
        st: InterfaceState,
        root: rs.lostcity.client377.game.config.IfType,
        x: Int,
        y: Int,
        ox: Int,
        oy: Int,
    ): List<String>? {
        val hit = st.press(x, y, root, ox, oy) ?: return null
        val slot = if (hit.type == rs.lostcity.client377.game.config.ComponentType.TYPE_INV) {
            st.slotAt(hit, x, y, hitScreenX(hit, ox, oy), hitScreenY(hit, ox, oy), rootScroll(hit))
        } else {
            -1
        }
        if (hit.type == rs.lostcity.client377.game.config.ComponentType.TYPE_INV) {
            // Modal inventories (bank_main:inv) follow the panel rule the
            // UI already uses for side invs: a tap runs the DEFAULT verb
            // immediately (panelTap 2115-2120). The label list had no UI
            // consumer for modal taps, so withdraws silently no-oped
            // (v0.31.33). Long-press menus for modals remain a TODO.
            st.pressedCom = hit.id
            st.pressedSlot = slot
            if (slot >= 0) {
                val entries = st.runItemMenuEntries(hit, slot)
                if (entries.isNotEmpty()) {
                    st.runItemMenu(hit, slot, defaultItemActionIndex(entries))
                }
            }
            return emptyList()
        }
        val labels = st.act(hit, slot)
        if (labels != null) st.pressedCom = hit.id
        return labels ?: emptyList()
    }

    /** Execute a picked item-menu entry for the pressed component. */
    fun runItemMenuAt(menuIndex: Int) {
        val st = ifaces ?: return
        val com = rs.lostcity.client377.game.config.IfType.list.getOrNull(st.pressedCom) ?: return
        showItemExamine(st, com, menuIndex)
        st.runItemMenu(com, st.pressedSlot, menuIndex)
    }

    /**
     * Examine is client-local (TS OP_HELD6 → `addMessage(obj.desc)`): print
     * the description when the picked entry is the Examine row.
     */
    private fun showItemExamine(
        st: InterfaceState,
        com: rs.lostcity.client377.game.config.IfType,
        menuIndex: Int,
    ) {
        val entry = st.runItemMenuEntries(com, st.pressedSlot).getOrNull(menuIndex) ?: return
        if (entry.action != ItemMenuAction.EXAMINE) {
            return
        }
        val objId = com.linkObjType?.getOrNull(st.pressedSlot)?.minus(1) ?: return
        val obj = rs.lostcity.client377.game.config.ObjType.list(objId)
        val desc = obj.desc
        entities?.addChat(0, if (desc.isNullOrEmpty()) "It's a ${obj.name ?: "item"}." else desc, null)
    }

    /** Drop the pressed slot's item (menu "Drop" rides OPHELD via runItemMenu). */
    fun pressedSlotAt(x: Int, y: Int) {
        val st = ifaces ?: return
        st.pressedSlot = x // reuse: UI passes the slot from interfaceTap labels
        val com = rs.lostcity.client377.game.config.IfType.list.getOrNull(st.pressedCom) ?: return
        st.dropFromSlot(com, x)
    }

    /**
     * Inventory slot hit for a tap in active-panel native coordinates (TS
     * mouse-loop inv walk); null when the tap misses a filled inv area.
     */
    private fun dumpInv(com: rs.lostcity.client377.game.config.IfType, depth: Int, sb: StringBuilder) {
        if (depth > 4) return
        sb.append(" #").append(com.id).append("(t=").append(com.type)
            .append(",lnk=").append(com.linkObjType?.size ?: -1).append(")")
        val kids = com.children ?: return
        for (cid in kids) {
            dumpInv(rs.lostcity.client377.game.config.IfType.list.getOrNull(cid) ?: continue, depth + 1, sb)
        }
    }

    fun panelInvSlotAt(x: Int, y: Int): Pair<rs.lostcity.client377.game.config.IfType, Int>? {
        val st = ifaces ?: return null
        val root = sidePanelRoot() ?: return null
        val com = panelInvCom() ?: return null
        if (x !in 0 until root.width || y !in 0 until root.height) return null
        val children = root.children ?: return null
        val idx = children.indexOf(com.id)
        if (idx < 0) return null
        val ox = (root.childX?.getOrNull(idx) ?: 0) + com.x
        val oy = (root.childY?.getOrNull(idx) ?: 0) + com.y -
            if (root.type == rs.lostcity.client377.game.config.ComponentType.TYPE_LAYER) root.scrollPos else 0
        val slot = st.slotAt(com, x, y, ox, oy, 0)
        return if (slot >= 0) com to slot else null
    }

    /**
     * Dock-panel tap at panel-native (x, y) (TS side-area mouse loop): an
     * item slot press returns its option labels (the UI shows the menu and
     * calls [panelItemMenu]); a button press acts immediately. Null when the
     * point misses the open panel (caller may fall through to the world).
     */
    fun panelTap(x: Int, y: Int): List<String>? {
        val st = ifaces ?: return null
        val root = panelContentRoot() ?: return null
        if (x !in 0 until root.width || y !in 0 until root.height) return null
        // TS hover pass (Client.ts 10189) touch equivalent: a tap selects the
        // component's overLayer info popup (spell description, skill level
        // row, prayer effect) where one exists; it stays until the next tap.
        val over = InterfaceRenderer.overLayerFor(root, x, y, 0, 0, 0)
        if (over != st.overSideComId) {
            st.overSideComId = over
            st.bump()
        }
        panelInvSlotAt(x, y)?.let { (com, slot) ->
            st.pressedCom = com.id
            st.pressedSlot = slot
            if (st.usedItemName != null) {
                // Held-item target click (TS objSelected* → INV_BUTTON2).
                st.runItemMenu(com, slot, 0)
                return emptyList()
            }
            // TS left-click = top-level action, executed immediately; the
            // option menu belongs to the long press (panelMenuAt).
            val entries = st.runItemMenuEntries(com, slot)
            val idx = defaultItemActionIndex(entries)
            st.runItemMenu(com, slot, idx)
            return emptyList()
        }
        val com = InterfaceRenderer.hitComponent(root, x, y, 0, 0, 0)
        if (com == null) return emptyList()
        st.pressButton(com)
        return emptyList()
    }

    /**
     * Long-press menu for a panel inv slot at panel-native (x, y): labels
     * only, no button activation (TS right-click slot → option list).
     */
    fun panelMenuAt(x: Int, y: Int): List<String>? {
        val st = ifaces ?: return null
        val (com, slot) = panelInvSlotAt(x, y) ?: return null
        st.pressedCom = com.id
        st.pressedSlot = slot
        return st.runItemMenuLabels(com, slot)
    }

    /** Run a picked option for the last panel item press (TS doAction). */
    fun panelItemMenu(menuIndex: Int, label: String? = null) {
        val st = ifaces ?: return
        val com = rs.lostcity.client377.game.config.IfType.list.getOrNull(st.pressedCom) ?: return
        st.runItemMenuEntries(com, st.pressedSlot)
        showItemExamine(st, com, menuIndex)
        st.runItemMenu(com, st.pressedSlot, menuIndex, label)
        val held = st.usedItemName
        if (held != null) {
            // Client-local target prompt (TS "Now: use …"): tap anything to use it on.
            entities?.addChat(0, "Now select a target for $held.", null)
        }
    }

    /** Quick-strip tap: the slot's default verb (TS left-click = op1). */
    fun panelQuickUse(slot: Int) {
        val st = ifaces ?: return
        val com = panelInvCom() ?: return
        // Default = lowest object verb (OPHELD1 before OPHELD2 …), then the
        // "Use" arm, then whatever the menu offers first (TS left-click).
        st.runItemMenu(com, slot, defaultItemActionIndex(st.runItemMenuEntries(com, slot)))
    }

    /**
     * Default verb for an item tap (user rule, overrides TS left-click):
     * "Use" — unless the item carries an override verb (Eat, Wield, Wear,
     * Empty…), in which case that verb wins. Drop is never the default.
     */
    private fun defaultItemActionIndex(entries: List<ItemMenuEntry>): Int {
        val held = entries.withIndex().filter { it.value.action == ItemMenuAction.OPHELD }
        val override = held
            .filter { it.value.op <= 4 || (it.value.op == 5 && !it.value.label.startsWith("Drop")) }
            .minByOrNull { it.value.op }
        if (override != null) return override.index
        entries.indexOfFirst { it.action == ItemMenuAction.USE_ARM }.let { if (it >= 0) return it }
        return held.minByOrNull { it.value.op }?.index ?: 0
    }

    /**
     * True when the open panel's tree contains the inventory component (the
     * inventory tab is selected) — the quick strip stands down so items are
     * not drawn twice.
     */
    fun panelShowsInv(): Boolean {
        val root = panelContentRoot() ?: return false
        val inv = panelInvCom() ?: return false
        val stack = ArrayDeque<Int>()
        root.children?.let { stack.addAll(it.toList()) }
        while (stack.isNotEmpty()) {
            val cid = stack.removeFirst()
            if (cid == inv.id) return true
            rs.lostcity.client377.game.config.IfType.list.getOrNull(cid)?.children?.let {
                stack.addAll(it.toList())
            }
        }
        return false
    }

    /** The active panel's inventory component (quick-strip feed), if any. */
    fun panelInvCom(): rs.lostcity.client377.game.config.IfType? {

        val root = sidePanelRoot() ?: return null
        return firstInvCom(root)
    }

    private fun firstInvCom(com: rs.lostcity.client377.game.config.IfType): rs.lostcity.client377.game.config.IfType? {
        if (com.type == rs.lostcity.client377.game.config.ComponentType.TYPE_INV &&
            com.linkObjType != null && com.linkObjType!!.isNotEmpty()
        ) {
            return com
        }
        val kids = com.children ?: return null
        for (cid in kids) {
            val child = rs.lostcity.client377.game.config.IfType.list.getOrNull(cid) ?: continue
            firstInvCom(child)?.let { return it }
        }
        return null
    }

    /**
     * Drag-scroll the active panel: adjusts the deepest scrollable layer
     * under the content (TS dragScrollbar — v1 scrolls the outer scroll
     * layer). Returns false when the panel cannot scroll.
     */
    fun panelScroll(dy: Int): Boolean {
        val root = sidePanelRoot() ?: return false
        val target = firstScrollable(root) ?: return false
        val max = (target.scrollHeight - target.height).coerceAtLeast(0)
        val next = (target.scrollPos + dy).coerceIn(0, max)
        if (next == target.scrollPos) return false
        target.scrollPos = next
        // the panel bitmap is cached per revision — repaint it or the scroll
        // changes state invisibly (bug: "quest list does not scroll")
        ifaces?.bump()
        return true
    }

    private fun firstScrollable(com: rs.lostcity.client377.game.config.IfType): rs.lostcity.client377.game.config.IfType? {
        if (com.type == rs.lostcity.client377.game.config.ComponentType.TYPE_LAYER &&
            com.children != null && com.scrollHeight > com.height
        ) {
            return com
        }
        val kids = com.children ?: return null
        for (cid in kids) {
            val child = rs.lostcity.client377.game.config.IfType.list.getOrNull(cid) ?: continue
            firstScrollable(child)?.let { return it }
        }
        return null
    }

    /**
     * Run [block] holding the entity lock so Pix2D's global render target is
     * exclusive to the caller (the world render pass takes the same lock;
     * dock/panel bitmaps render on the UI render thread).
     */
    fun <T> withPix2d(block: () -> T): T =
        entities?.let { synchronized(it) { block() } } ?: block()

    /** Component screen origin: walk the [rs.lostcity.client377.game.config.IfType.parent]
     * chain added at decode (TS derives it from the child ids). */
    private fun componentScreen(com: rs.lostcity.client377.game.config.IfType, baseX: Int, baseY: Int): Pair<Int, Int> {
        // Positions in this fork's interface cache live in the PARENT's
        // childX/childY arrays (the components' own x/y decode to 0), so
        // the walk adds each ancestor's childX/childY entry for the current
        // component's index, minus every ancestor TYPE_LAYER's scrollPos
        // (matching drawInterface's recursion and the draw-time childY
        // shift). The old walk used the components' x/y (always 0) and
        // stopped at the direct parent, so nested inv grids (bank_main's
        // inventory sits two levels deep) got slot math in local coordinates
        // and every bank withdraw/deposit tap resolved to the wrong slot
        // (device forensics 2026-12-13).
        var x = com.x + baseX
        var y = com.y + baseY
        var cur: rs.lostcity.client377.game.config.IfType? = com
        while (true) {
            val parent = cur?.parent ?: break
            val idx = cur?.id?.let { id -> parent.children?.indexOfFirst { it == id } } ?: -1
            if (idx < 0) break
            x += parent.childX?.getOrNull(idx) ?: 0
            y += (parent.childY?.getOrNull(idx) ?: 0) -
                if (parent.type == rs.lostcity.client377.game.config.ComponentType.TYPE_LAYER) parent.scrollPos else 0
            cur = parent
        }
        return x to y
    }

    private fun hitScreenX(com: rs.lostcity.client377.game.config.IfType, px: Int, py: Int): Int =
        componentScreen(com, px, py).first

    private fun hitScreenY(com: rs.lostcity.client377.game.config.IfType, px: Int, py: Int): Int =
        componentScreen(com, px, py).second

    private fun rootScroll(com: rs.lostcity.client377.game.config.IfType): Int =
        com.scrollPos

    private object Panel {
        const val SIDE_X = 514
        const val SIDE_Y = 3
        const val CHAT_X = 386
        const val CHAT_Y = 392

        /** Chat-strip height on the canvas (drawInterfaceOverlays modal anchor). */
        const val CHAT_H = 96
    }

    /** Live camera orientation; drag-to-orbit (K10). */
    val camera = CameraState()

    var camYaw: Int
        get() = camera.yaw
        set(v) { camera.yaw = v and 0x7ff }
    var camPitch: Int
        get() = camera.pitch
        set(v) { camera.pitch = v.coerceIn(CameraState.MIN_PITCH, CameraState.MAX_PITCH) }

    /** Centre zone currently built (matches `REBUILD_NORMAL`). */
    var centreZoneX: Int = -1
        private set
    var centreZoneZ: Int = -1
        private set

    val worldReady get() = world != null

    val zoneX: Int get() = snapshot?.zoneX ?: 0
    val zoneZ: Int get() = snapshot?.zoneZ ?: 0

    suspend fun login(
        username: String,
        password: String,
        reconnect: Boolean = false,
        jagChecksum: IntArray? = null,
    ) {
        if (session != null) return
        val crcs = jagChecksum?.takeIf { it.size == 9 } ?: LoginSession.fetchJagChecksum(host, secure)
        val result = LoginSession.login(host, username, password, crcs, reconnect = reconnect, secure = secure)
        val success = result as? LoginResult.Success ?: error(
            if (result is LoginResult.Rejected) {
                "login failed: Rejected(responseCode=${result.responseCode}): " +
                    LoginResult.describeCode(result.responseCode)
            } else {
                "login failed: $result"
            },
        )
        val game = GameSession(success.session)
        game.login!!.beginOut(ClientProt.NO_TIMEOUT)
        game.login!!.flushOut()
        session = game
        rs.lostcity.client377.game.dash3d.legacyEntityWire = game.login!!.legacy
    }

    /** Pump messages until `REBUILD_NORMAL` reports a zone (or [timeoutMs] elapses). */
    suspend fun pumpToSpawn(timeoutMs: Long = 10_000): Boolean {
        val game = session ?: return false
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (zoneX != 0 || zoneZ != 0) return true
            if (!game.pump()) break
        }
        return zoneX != 0 || zoneZ != 0
    }

    // ---- TS scene streaming state machine (v0.32.0 chunk-loading port) ----

    /**
     * TS `Client.sceneState`: 0 = never built, 1 = loading (OLD world keeps
     * rendering, pump stays live), 2 = built. TS sets 1 in the
     * `RebuildNormal` handler (7174) and 2 in `checkScene` right before the
     * synchronous `mapBuild` (5363) — the same transitions [beginSceneLoad]
     * and [checkSceneBuild] implement here.
     */
    @Volatile var sceneState = 0
        private set

    /** A fetched-but-not-yet-built centre zone (TS: mapBuild* arrays filled). */
    private class PendingScene(
        val zx: Int,
        val zz: Int,
        val land: Map<Pair<Int, Int>, ByteArray>,
        val loc: Map<Pair<Int, Int>, ByteArray>,
        val lists: LiveMapBuild.CacheLists,
    )

    @Volatile private var pendingScene: PendingScene? = null
    private var sceneJob: kotlinx.coroutines.Job? = null
    private var fetchingZone: Pair<Int, Int>? = null
    private val sceneLock = Any()
    private var cacheLists: LiveMapBuild.CacheLists? = null

    /**
     * The session's ONE on-demand channel (TS keeps a single js5 socket for
     * the whole session — v0.31.x opened and closed one per zone build).
     */
    private var od: OnDemandClient? = null
    private val sceneScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob(),
    )
    @Volatile private var sceneLoadStartMs = 0L
    private var sceneLoadWarned = false

    /** v1.1.2: consecutive scene-fetch failures (fold/doze zombie-load fix). */
    private var sceneFetchFailStreak = 0
    private var sceneLoadError: Throwable? = null
    private var loginPrefetchDone = false
    @Volatile private var building = false
    private var fetcherProvider: rs.lostcity.client377.game.dash3d.OnDemandProvider? = null
    private var lastBuild: LiveBuildResult? = null

    /** Persistent on-demand channel, reconnecting once per dead socket. */
    private suspend fun od(): OnDemandClient {
        od?.let { existing ->
            val ok = runCatching { existing.connect() }.isSuccess
            if (ok) return existing
            runCatching { existing.close() }
        }
        val c = OnDemandClient(http, wsUrl) { msg -> GameLog.i("LC377OD", msg) }
        od = c
        c.connect()
        return c
    }

    /** Model.meta must cover the id space before any unpack (TS `Model.init`). */
    private fun ensureModelMetaSized() {
        if (rs.lostcity.client377.game.dash3d.Model.meta.size < ModelFetcher.MAX_META) {
            rs.lostcity.client377.game.dash3d.Model.meta =
                rs.lostcity.client377.game.dash3d.Model.meta.copyOf(ModelFetcher.MAX_META)
        }
    }

    /** Create the live model fetcher once; it rides the persistent channel. */
    private fun ensureFetcher(lists: LiveMapBuild.CacheLists) {
        if (fetcher != null) return
        val client = od ?: return
        val f = ModelFetcher(client, lists.lists, cacheRoot)
        f.start()
        fetcher = f
        fetcherProvider = object : rs.lostcity.client377.game.dash3d.OnDemandProvider {
            override fun requestModel(id: Int) = f.enqueue(id)
        }
        rs.lostcity.client377.game.dash3d.Model.provider = fetcherProvider
    }

    /**
     * TS `RebuildNormal` (Client.ts 7174): record the new centre, keep the
     * OLD world on screen and the pump LIVE, and fetch the new squares in
     * the background; [checkSceneBuild] — the `checkScene` port — builds
     * them the moment everything has arrived. Idempotent per zone; a zone
     * change while a fetch runs supersedes it (TS: RebuildNormal simply
     * overwrites the mapBuild centre and re-requests).
     */
    fun beginSceneLoad(zx: Int = zoneX, zz: Int = zoneZ) {
        synchronized(sceneLock) {
            if ((zx == 0 && zz == 0) || session == null) return
            val pend = pendingScene
            if (sceneState == 1 &&
                ((pend?.zx == zx && pend.zz == zz) || fetchingZone == zx to zz)
            ) {
                return
            }
            sceneJob?.cancel()
            pendingScene = null
            sceneState = 1 // TS sceneState = 1
            android.util.Log.i("LC377", "scene arm $zx,$zz")
            sceneLoadStartMs = System.currentTimeMillis()
            sceneLoadWarned = false
            sceneLoadError = null
            fetchingZone = zx to zz
            sceneJob = sceneScope.launch {
                try {
                    val lists = cacheLists
                        ?: LiveMapBuild.fetchLists(http, base, cacheRoot).also { cacheLists = it }
                    // The fetcher + provider must exist BEFORE the gate runs:
                    // checkLocations requests loc model misses through
                    // `Model.requestDownload` (TS fires js5 requests inside).
                    val client = od()
                    ensureFetcher(lists)
                    val (land, loc) = LiveMapBuild.fetchSquares(
                        client, lists.lists, lists.mapIndex, cacheRoot, zx, zz,
                    )
                    sceneFetchFailStreak = 0
                    synchronized(sceneLock) {
                        if (fetchingZone == zx to zz) {
                            pendingScene = PendingScene(zx, zz, land, loc, lists)
                            fetchingZone = null
                        }
                    }
                } catch (e: Exception) {
                    // Only the JOB's own cancellation (superseded zone) is
                    // silent; TimeoutCancellationException (a Cancellation-
                    // Exception subclass!) is a real failure and must go the
                    // log+close+retry route (v0.32.1 login-stall fix).
                    if (e is kotlinx.coroutines.CancellationException &&
                        e !is kotlinx.coroutines.TimeoutCancellationException
                    ) {
                        throw e
                    }
                    GameLog.e("LC377", "scene fetch $zx,$zz failed; retry in 1 s", e)
                    synchronized(sceneLock) {
                        if (fetchingZone == zx to zz) fetchingZone = null
                    }
                    // channel state unknown after a failed fetch: next attempt reconnects
                    runCatching { od?.close() }
                    od = null
                    // v1.1.2: a backgrounded app (Android cuts its network)
                    // used to retry every second for the whole scene-load
                    // timeout — a 5-minute zombie behind a dead-looking
                    // screen. Six consecutive failures (~40 s worst case)
                    // means the channel is gone: abort the load and let
                    // awaitSceneBuilt fail the world cleanly.
                    sceneFetchFailStreak++
                    if (sceneFetchFailStreak >= 6) {
                        sceneFetchFailStreak = 0
                        sceneLoadError = e
                        GameLog.e("LC377", "scene fetch $zx,$zz failed 6x in a row; aborting load")
                        return@launch
                    }
                    if (sceneState == 1) {
                        sceneScope.launch {
                            kotlinx.coroutines.delay(1_000)
                            if (sceneState == 1 && zoneX == zx && zoneZ == zz) beginSceneLoad(zx, zz)
                        }
                    }
                }
            }
        }
    }

    /**
     * TS `Client.checkScene` (5330) — the non-blocking gate, once per cycle
     * while [sceneState] is 1: squares arrived, every loc's models unpacked
     * (misses requested on the way through the fetcher), and the
     * post-rebuild `PLAYER_INFO` anchored. All true → synchronous
     * `runBuild` (TS `mapBuild`: a one-frame hitch, NOT a pump-freeze wall)
     * + `MAP_BUILD_COMPLETE` (opcode 6 — engine-377 declares it with no
     * handler, so sending it is inert but TS-faithful).
     */
    fun checkSceneBuild() {
        if (sceneState != 1 || building) return
        // v0.32.1: "still fetching" past 2 s must also surface (the login
        // stall logged NOTHING: squares not arrived used to return silently).
        val pend = pendingScene ?: run { maybeWarnSceneLoad(); return }
        val game = session ?: return
        if (pend.zx != zoneX || pend.zz != zoneZ) {
            // Server already moved the centre again mid-fetch (ladder chain):
            // supersede, TS style.
            beginSceneLoad(zoneX, zoneZ)
            return
        }
        // TS status -4: the post-rebuild PLAYER_INFO has not landed.
        if (game.awaitingPlayerInfo) {
            maybeWarnSceneLoad()
            return
        }
        // TS status -3: model readiness over the raw loc files (each miss
        // fires a fetcher request here, resolved between cycles).
        val baseX = (pend.zx - 6) * 8
        val baseZ = (pend.zz - 6) * 8
        var ready = true
        for ((key, data) in pend.loc) {
            if (!ClientBuild.checkLocations(
                    data,
                    (key.first shl 6) - baseX,
                    (key.second shl 6) - baseZ,
                )
            ) {
                ready = false
            }
        }
        if (!ready) {
            maybeWarnSceneLoad()
            return
        }
        buildScene(pend, game)
    }

    /** TS 5311: after 2 s of waiting, dump what is missing (device forensics). */
    private fun maybeWarnSceneLoad() {
        if (sceneLoadWarned || System.currentTimeMillis() - sceneLoadStartMs <= 2_000) return
        sceneLoadWarned = true
        GameLog.w(
            "LC377",
            "scene load slow: awaitingPlayerInfo=${session?.awaitingPlayerInfo} " +
                "squares=${pendingScene != null} fetching=$fetchingZone",
        )
    }

    private fun buildScene(pend: PendingScene, game: GameSession) {
        building = true
        try {
            // TS sets sceneState=2 BEFORE mapBuild (checkScene 5363) — safe
            // there ONLY because TS is single-threaded: mapBuild runs before
            // the next gameDrawMain, so the canvas literally cannot repaint
            // the old world mid-build. Our renderer is a separate coroutine:
            // releasing the freeze before applyBuild let it repaint the OLD
            // scene under the already-rebased camera for the whole ~700 ms
            // build — the "momentary teleport" (v0.32.4). Hold the freeze
            // until the new world is applied, then release exactly like TS's
            // frame that first draws the built scene.
            ensureModelMetaSized()
            var w: World? = null
            var g: Array<Array<IntArray>>? = null
            var newMapl: Array<Array<ByteArray>>? = null
            var coll: Array<rs.lostcity.client377.game.dash3d.CollisionMap?>? = null
            val res = LiveMapBuild.runBuild(
                pend.land,
                pend.loc,
                pend.zx,
                pend.zz,
                resetModelMeta = false, // models persist across zones (TS)
                builtWorldOut = { world, groundh -> w = world; g = groundh },
                maplOut = { m -> newMapl = m },
                collisionOut = { c -> coll = c },
            )
            lastBuild = res
            // runBuild swaps Model.provider to its discovery recorder; re-arm
            // the live fetcher (TS keeps the js5 channel armed permanently).
            rs.lostcity.client377.game.dash3d.Model.provider = fetcherProvider
            applyBuild(pend, w!!, g!!, newMapl!!, coll)
            // TS 5370 `out.p1Enc(MAP_BUILD_COMPLETE)`: the engine declares
            // the opcode without a handler — inert here too, but on the wire.
            runCatching {
                game.login?.beginOut(ClientProt.MAP_BUILD_COMPLETE)
                game.login?.flushOut()
            }
            GameLog.i(
                "LC377",
                "scene built ${pend.zx},${pend.zz} in " +
                    "${System.currentTimeMillis() - sceneLoadStartMs} ms",
            )
            // Release the render freeze only once the new world is applied
            // (see comment at the top of this method).
            sceneState = 2 // TS checkScene 5363 — with the paint now too
            freezeLogged = false
        } finally {
            building = false
        }
    }

    /**
     * Publish a fresh build (v0.31.x `loadWorld` tail, order preserved):
     * arrays first, their base LAST as the volatile pair the minimap pass
     * trusts (v0.31.40 gate), then the entity retarget.
     */
    private fun applyBuild(
        pend: PendingScene,
        w: World,
        g: Array<Array<IntArray>>,
        newMapl: Array<Array<ByteArray>>,
        coll: Array<rs.lostcity.client377.game.dash3d.CollisionMap?>?,
    ) {
        world = w
        groundh = g
        mapl = newMapl
        collision = coll
        // Publish the arrays' base LAST (volatile): the minimap pass only
        // trusts ents.baseX/Z once it matches, so it cannot label a raster
        // built from these arrays with a base they do not cover.
        mapBaseX = (pend.zx - 6) * 8
        mapBaseZ = (pend.zz - 6) * 8
        // TS parity: one entity store per session; a rebuild only swaps the
        // scene it renders (a fresh store wiped the visibility lists the
        // server still tracks and killed the pump — frozen idle, v0.31.1).
        val prev = entities
        val ents = prev ?: EntityUpdates(w, g, newMapl)
        if (prev != null) {
            prev.retarget(w, g, newMapl)
        }
        // Unconditional: the first build too — entities decode at raw
        // server-local coords, so base must be (centre-6)*8 before any
        // moveClick adds it back (base 0,0 would send tile-local 54 as an
        // absolute coord and the engine silently drops every walk).
        ents.rebase((pend.zx - 6) * 8, (pend.zz - 6) * 8)
        ents.centreX = pend.zx
        ents.centreZ = pend.zz
        ents.collision = coll
        entities = ents
        session?.entities = ents
        rs.lostcity.client377.game.dash3d.legacyEntityWire = session?.legacy == true // shared with ClientPlayer
        centreZoneX = pend.zx
        centreZoneZ = pend.zz
    }

    /**
     * Pump + gate until the TS scene state reaches 2, exactly what
     * `mainProcess` does behind the loading screen. Throws after
     * [timeoutMs] — a gate stuck that long is a dead file server or a bug,
     * and louder than silently showing the old zone forever.
     */
    suspend fun awaitSceneBuilt(timeoutMs: Long = 120_000) {
        val game = session ?: error("not logged in")
        val deadline = System.currentTimeMillis() + timeoutMs
        while (sceneState != 2) {
            // v1.1.2: hard fetch failure (6x streak) — fail now, not at the
            // timeout deadline (fold/doze zombie-load fix).
            sceneLoadError?.let { fail ->
                throw IllegalStateException("scene fetch aborted: ${fail.message ?: fail.javaClass.simpleName}")
            }
            if (System.currentTimeMillis() > deadline) {
                throw IllegalStateException(
                    "scene build timeout (awaitingPlayerInfo=${game.awaitingPlayerInfo} " +
                        "squares=${pendingScene != null} elapsed=${System.currentTimeMillis() - sceneLoadStartMs} ms)",
                )
            }
            var n = 0
            while (n < 500 && game.pumpNowait()) n++
            checkSceneBuild()
            if (sceneState != 2) kotlinx.coroutines.delay(20)
        }
    }

    /**
     * Login world load (shell + live tests): TS `prepareGame` prefetch
     * (anims + npc/idk models ONCE — v0.31.x repeated it per zone and froze
     * every crossing for seconds), then scene-stream the spawn zone and
     * wait. Mid-game crossings never come through here: `gameCycle` drives
     * [beginSceneLoad]/[checkSceneBuild] without pausing the pump.
     */
    suspend fun loadWorld(): LiveBuildResult {
        if (headicons[2] == null) {
            headicons = LiveMapBuild.loadHeadicons(http, base, cacheRoot)
        }
        ensureModelMetaSized()
        if (!loginPrefetchDone) {
            loginPrefetchDone = true
            // TS prepareGame 927: the login screen stands while every anim
            // frame + npc/idk model arrives; zone loads afterwards only need
            // map squares plus the few loc models this set missed.
            // v0.32.1: BEST-EFFORT with a hard cap. TS never blocks the
            // first zone on these js5 queues — a starved/slow on-demand
            // service used to hang login silently (per-request timeouts
            // alone can stretch thousands of misses past any patience,
            // and the failure logged NOTHING). A missed model is fetched
            // by the gate/zone load exactly like TS requestDownload.
            val t0 = System.currentTimeMillis()
            val r = runCatching {
                kotlinx.coroutines.withTimeoutOrNull(60_000) {
                    LiveMapBuild.loginPrefetch(http, base, od(), cacheRoot)
                }
            }
            cacheLists = r.getOrNull()
            when {
                r.isFailure -> GameLog.w(
                    "LC377",
                    "login prefetch failed (non-fatal): ${r.exceptionOrNull()?.message}",
                )
                cacheLists == null -> GameLog.w(
                    "LC377",
                    "login prefetch capped at 60 s (non-fatal; zone loads fetch models live)",
                )
            }
            GameLog.i("LC377", "login prefetch ${System.currentTimeMillis() - t0} ms (lists=${cacheLists != null})")
        }
        cacheLists?.let { ensureFetcher(it) }
        beginSceneLoad(zoneX, zoneZ)
        awaitSceneBuilt()
        // TS loads the interface layer at prepareGame, before the first
        // in-game rebuild; drainStashed replays the stashed spawn packets
        // through the fresh `ifaces` afterwards (order as v0.31.x).
        if (ifaces == null) {
            loadInterfaceLayer()
        }
        entities?.let { session?.drainStashed(it) }
        return lastBuild ?: error("scene never built")
    }

    /**
     * Decode the interface layer: config master (interfaces archive), media
     * jag (sprites) and the game fonts, then attach the state to the session
     * so interface/varp packets land (TS prepareGame 1227 + 1084-1108).
     */
    private suspend fun loadInterfaceLayer() {
        val session = this.session ?: return
        val ents = entities ?: return
        runCatching {
            val crcs = rs.lostcity.client377.game.net.CacheBootstrap.fetchCrcs(http, base)
            // The three masters are independent — fetch concurrently so the
            // warm (disk-cached) path pays one round-trip, not three.
            val masters = kotlinx.coroutines.coroutineScope {
                val c = async(kotlinx.coroutines.Dispatchers.IO) {
                    rs.lostcity.client377.game.net.CacheBootstrap.fetchMaster(
                        http, base, "interface", 3, crcs[3], cacheRoot?.resolve("master-interface.bin"),
                    )
                }
                val m = async(kotlinx.coroutines.Dispatchers.IO) {
                    rs.lostcity.client377.game.net.CacheBootstrap.fetchMaster(
                        http, base, "media", 4, crcs[4], cacheRoot?.resolve("master-media.bin"),
                    )
                }
                // p11/p12/b12/q8 live in the title jag (TS prepareGame 876-879)
                val t = async(kotlinx.coroutines.Dispatchers.IO) {
                    rs.lostcity.client377.game.net.CacheBootstrap.fetchMaster(
                        http, base, "title", 1, crcs[1], cacheRoot?.resolve("master-title.bin"),
                    )
                }
                // varp.dat lives in the CONFIG master (TS prepareGame loads
                // VarPlayerType from it — v0.31.37 volume-settings fix)
                val g = async(kotlinx.coroutines.Dispatchers.IO) {
                    rs.lostcity.client377.game.net.CacheBootstrap.fetchMaster(
                        http, base, "config", 2, crcs[2], cacheRoot?.resolve("master-config.bin"),
                    )
                }
                listOf(c.await(), m.await(), t.await(), g.await())
            }
            // names follow CacheBootstrap.CATEGORY_NAMES: index 3 = the
            // interface master (if definitions), 2 = the config master
            // (varp.dat + the other config dats).
            val (interfaces, media, title, config) = masters
            val fonts = arrayOf(
                runCatching { rs.lostcity.client377.game.graphics.PixFont.depack(title.jagFile, "p11_full", false) }.getOrNull(),
                runCatching { rs.lostcity.client377.game.graphics.PixFont.depack(title.jagFile, "p12_full", false) }.getOrNull(),
                runCatching { rs.lostcity.client377.game.graphics.PixFont.depack(title.jagFile, "b12_full", false) }.getOrNull(),
                runCatching { rs.lostcity.client377.game.graphics.PixFont.depack(title.jagFile, "q8_full", true) }.getOrNull(),
            )
            val st = InterfaceState(session, ents)
            st.loadMedia(interfaces.jagFile, media.jagFile, fonts, config.jagFile)
            // hitsplat sprites (TS prepareGame 1078-1083: 20 frames of
            // `hitmarks`) + p11 for the damage number
            for (i in 0 until 20) {
                hitmarks[i] = runCatching {
                    rs.lostcity.client377.game.graphics.Pix32.depack(media.jagFile, "hitmarks", i)
                }.getOrNull()
            }
            splatFont = fonts.getOrNull(0)
            miniMap.load(media.jagFile)
            ifaces = st
            session.ifaces = st
            st.legacy = session.legacy
        }.onFailure {
            GameLog.w("LC377", "interface layer unavailable: ${it.message}")
        }
    }

    private fun roofCheck(ents: rs.lostcity.client377.game.dash3d.EntityUpdates): Int {
        val mapl = mapl ?: return 3
        val level = ents.minusedlevel
        // Settings toggle (v0.31.1): clip the render top to the player's own
        // level — roofs above the view never draw (the QoL "remove roofs").
        if (hideRoofs) return level
        val maxTiles = rs.lostcity.client377.game.dash3d.BuildArea.SIZE
        fun removeRoof(x: Int, z: Int): Boolean {
            if (x < 0 || z < 0 || x >= maxTiles || z >= maxTiles) return false
            return (mapl[level][x][z].toInt() and rs.lostcity.client377.game.dash3d.MapFlag.RemoveRoof) != 0
        }
        var top = 3
        if (camera.pitch < 310) {
            var camTileX = lastCamX shr 7
            var camTileZ = lastCamZ shr 7
            val plX = ents.localPlayer.x shr 7
            val plZ = ents.localPlayer.z shr 7
            if (removeRoof(camTileX, camTileZ)) top = level
            val dx = kotlin.math.abs(plX - camTileX)
            val dz = kotlin.math.abs(plZ - camTileZ)
            if (dx > dz) {
                val delta = (dz * 65536 / dx) and 0xffff
                var acc = 32768
                while (camTileX != plX) {
                    camTileX = if (camTileX < plX) camTileX + 1 else camTileX - 1
                    if (removeRoof(camTileX, camTileZ)) top = level
                    acc += delta
                    if (acc >= 65536) {
                        acc -= 65536
                        camTileZ = if (camTileZ < plZ) camTileZ + 1 else if (camTileZ > plZ) camTileZ - 1 else camTileZ
                        if (removeRoof(camTileX, camTileZ)) top = level
                    }
                }
            } else {
                val delta = if (dz == 0) 0 else (dx * 65536 / dz) and 0xffff
                var acc = 32768
                while (camTileZ != plZ) {
                    camTileZ = if (camTileZ < plZ) camTileZ + 1 else camTileZ - 1
                    if (removeRoof(camTileX, camTileZ)) top = level
                    acc += delta
                    if (acc >= 65536) {
                        acc -= 65536
                        camTileX = if (camTileX < plX) camTileX + 1 else if (camTileX > plX) camTileX - 1 else camTileX
                        if (removeRoof(camTileX, camTileZ)) top = level
                    }
                }
            }
        }
        if (removeRoof(ents.localPlayer.x shr 7, ents.localPlayer.z shr 7)) top = level
        return top
    }

    /**
     * One logic cycle (TS `mainloop`; `GameShell.deltime = 20` → 50 Hz):
     * drain the socket, heartbeat, advance entity movement/animation. The
     * shell runs this on its own coroutine at a fixed 20 ms — coupling it to
     * the render cadence runs everything at whatever fps the SoC manages
     * (moonwalk-speed movement and animations on phones).
     */
    /** Liveness counters + last phase, read by the shell stall watchdog. */
    val cycleBeats = java.util.concurrent.atomic.AtomicLong()
    val renderBeats = java.util.concurrent.atomic.AtomicLong()
    @Volatile var cyclePhase = ""
    @Volatile var renderPhase = ""

    fun gameCycle() {
        val ents = entities ?: return
        val game = session ?: return
        cycleBeats.incrementAndGet()
        // TS `tcpIn`: drain the socket every cycle — the server writes
        // PlayerInfo/NpcInfo/zone streams every tick; a small cap
        // permanently falls behind and the local player never learns
        // where it spawned (black scene anchored at tile 0,0). The drain
        // runs OUTSIDE the entity lock: a packet split across WS messages
        // blocks in `nextMessage` for up to the read timeout, and holding
        // the lock there froze the render thread mid-packet (dead canvas).
        cyclePhase = "cycle:drain"
        var pumped = 0
        while (pumped < 500 && game.pumpNowait()) pumped++
        // TS `mainProcess` sceneState gate (v0.32.0): the REBUILD_NORMAL
        // decoded in the drain above re-based the entities and set
        // awaitingPlayerInfo; a new centre (zoneChanged) arms the next
        // scene load and `checkScene` runs every cycle while loading —
        // the pump NEVER pauses for the fetch, and the old world keeps
        // rendering until the build lands in one synchronous pass.
        cyclePhase = "cycle:scene"
        if (sceneState == 1) {
            checkSceneBuild()
            // v0.32.1 self-heal: a fetch that died with its retry armed for
            // a zone the server already left would strand sceneState==1
            // forever (nothing re-arms) — re-arm on the live centre.
            if (sceneState == 1 && pendingScene == null && fetchingZone == null) {
                beginSceneLoad()
            }
        } else if (sceneState == 2 && zoneChanged()) {
            beginSceneLoad()
        }
        heartBeat()
        // TS `soundsDoQueue` runs once per 20 ms cycle (fx delay + jingle clock)
        rs.lostcity.client377.game.sound.AudioEngine.tick()
        cyclePhase = "cycle:wait-lock"
        synchronized(ents) {
            cyclePhase = "cycle:ents"
            ents.cycle()
            cyclePhase = "cycle:done"
        }
    }

    /**
     * TS `followCamera` + `camFollow`: orbit eye follows the player with a
     * 1/16 lerp (snaps past 500 units); the eye sits `pitch * 3 + 600` away,
     * pushed back/down by the inverse pitch+yaw rotation. Shared by
     * [renderScene] and the pick pass — menuAt/tapToWalk must never mix the
     * last frame's eye with the live yaw (mid-rotation that projected taps
     * onto the wrong tile/entity, the "tap the NPC, get a walk" symptom).
     * Call under the entities lock.
     */
    private fun syncCameraEye(ents: EntityUpdates, stepOrbit: Boolean) {
        if (stepOrbit) {
            // TS `followCamera` (mainredraw): orbit eye follows the player
            // with a 1/16 lerp and snaps when more than 500 units away.
            orbitX = followStep(orbitX, ents.localPlayer.x)
            orbitZ = followStep(orbitZ, ents.localPlayer.z)
        }
        val pitch = camera.pitch
        val yaw = camera.yaw
        val distance = pitch * 3 + 600
        val invPitch = (2048 - pitch) and 0x7ff
        val invYaw = (2048 - yaw) and 0x7ff
        var x = 0
        var y = 0
        var z = distance
        if (invPitch != 0) {
            val sin = rs.lostcity.client377.game.dash3d.Pix3D.sinTable[invPitch]
            val cos = rs.lostcity.client377.game.dash3d.Pix3D.cosTable[invPitch]
            val tmp = (y * cos - distance * sin) shr 16
            z = (y * sin + distance * cos) shr 16
            y = tmp
        }
        if (invYaw != 0) {
            val sin = rs.lostcity.client377.game.dash3d.Pix3D.sinTable[invYaw]
            val cos = rs.lostcity.client377.game.dash3d.Pix3D.cosTable[invYaw]
            val tmp = (z * sin + x * cos) shr 16
            z = (z * cos - x * sin) shr 16
            x = tmp
        }
        val targetY =
            ents.getAvH(ents.localPlayer.x, ents.localPlayer.z, ents.minusedlevel) - EYE_HEIGHT
        lastCamX = orbitX - x
        lastCamY = targetY - y
        lastCamZ = orbitZ - z
        lastCamLevel = ents.minusedlevel
    }

    /**
     * The shell's pinch render zoom (v0.31.35, user: "zooming also zooms the
     * bank interface"). Zoom >1 used to be a centre crop at BLIT time, which
     * scaled the interface overlay layer (bank modals) along with the 3D
     * scene; the shell now hands the factor here and crops the WORLD inside
     * the frame, after the scene/entity passes and before
     * [drawInterfaceOverlays], so modals stay pixel-fixed like the TS
     * viewport zoom. Zoom <1 keeps enlarging the render viewport (shell
     * `setViewport` adoption) — unchanged.
     */
    @Volatile var renderZoom = 1f

    private var zoomScratch: IntArray? = null

    /** Nearest centre crop+scale of the world pixels already in [out]. */
    private fun applyWorldZoom(out: IntArray) {
        val z = renderZoom
        if (z <= 1.01f) return
        val w = viewWidth
        val h = viewHeight
        val cw = (w / z).toInt().coerceIn(32, w)
        val chh = (h / z).toInt().coerceIn(32, h)
        if (cw == w && chh == h) return
        val x0 = (w - cw) / 2
        val y0 = (h - chh) / 2
        val scratch = zoomScratch?.takeIf { it.size == out.size }
            ?: IntArray(out.size).also { zoomScratch = it }
        for (y in 0 until h) {
            val sy = y0 + (y.toLong() * chh / h).toInt()
            val rowS = sy * w
            val rowD = y * w
            for (x in 0 until w) {
                scratch[rowD + x] = out[rowS + x0 + (x.toLong() * cw / w).toInt()]
            }
        }
        System.arraycopy(scratch, 0, out, 0, out.size)
    }

    /** Render one frame at the current camera (TS `mainredraw`). */
    fun renderScene(): IntArray? {
        renderBeats.incrementAndGet()
        val w = world ?: return null
        val ents = entities ?: return null

        // TS `sceneState` render gate (v0.32.4, user: "momentary teleport as
        // the chunk loads"): the reference stops redrawing the world while a
        // zone rebuild streams (Client.ts 2409/4039 skip gameDrawMain unless
        // sceneState === 2) and stamps 'Loading - please wait.' over the
        // frozen viewport (Client.ts 7200). Do the same: hand back the last
        // committed frame untouched — the renderer only mutates its buffer
        // when it actually draws, and gameCycle() runs OUTSIDE this method,
        // so the pump, checkScene gate and NO_TIMEOUT stay live. Without
        // this, the ~300 ms fetch+build window renders the OLD scene under
        // the already-rebuilt player/camera anchor: a one-frame "teleport".
        // Also gate on zoneChanged(): the wire thread rebases the anchor the
        // MOMENT REBUILD decodes, but sceneState only arms in the NEXT
        // gameCycle — without this the renderer could paint one frame of the
        // old world under the new anchor before the freeze even starts (the
        // residual one-tile "teleport" users still saw at the freeze edge).
        if (sceneState == 1 || zoneChanged()) {
            val lf = lastFrame
            if (lf != null) {
                if (!freezeLogged) {
                    freezeLogged = true
                    android.util.Log.i("LC377", "render frozen (scene load window)")
                }
                return lf
            }
            // Breadcrumb: gate hit but no committed frame yet — the freeze
            // cannot hold (diagnostic for the crossing that never froze).
            if (!freezeLogged) {
                freezeLogged = true
                android.util.Log.w("LC377", "sceneState=1 but lastFrame null")
            }
        }

        renderPhase = "render:wait-lock"
        synchronized(ents) {
            renderPhase = "render:scene"
            syncCameraEye(ents, stepOrbit = true)
            lastYaw = camera.yaw
            lastPitch = camera.pitch
            val camX = lastCamX
            val camY = lastCamY
            val camZ = lastCamZ
            val yaw = camera.yaw
            val pitch = camera.pitch
            // TS draws into an RGBX canvas (alpha ignored); ARGB bitmaps
            // need the opaque alpha set or the whole frame blits invisible
            // (the shell's home preview does the same at AppRoot).
            // v0.31.11: NO copy here anymore — `.copyOf()` duplicated the
            // whole frame (~1.5 MB LOS) EVERY frame (bug #12: GC reaping
            // ~140 MB of LOS objects every couple of seconds, 145 ms
            // WaitForGcToComplete hitches). The buffer is safe to share:
            // the only consumer (GameEngine publish) copies it into the
            // back bitmap immediately, single-threaded, before the next
            // render starts.
            val out = renderer.render(w, camX, camY, camZ, roofCheck(ents), yaw, pitch, pre = {
                ents.drawEntities()
            })
            drawOverlays(out, ents)
            applyWorldZoom(out)
            drawInterfaceOverlays(out)
            var i = 0
            while (i < out.size) {
                out[i] = out[i] or 0xff000000.toInt()
                i++
            }
            // TS minimap pass (separate Pix2D target; the shell floats it
            // over the world's top-left corner)
            val mw = world
            val mp = mapl
            if (mw != null && mp != null && ents.baseX == mapBaseX && ents.baseZ == mapBaseZ) {
                // Base/arrays pairing: during a zone change the pump has
                // already swapped ents.baseX/Z but loadWorld has not
                // replaced the arrays yet — building now would lock the
                // old zone's content under the new base (offset raster).
                // Skipping freezes the dial for the load window, like TS's
                // synchronous mapBuild; the next frame rebuilds correctly.
                miniMap.ensureBuilt(mw, mp, ents.minusedlevel, ents.baseX, ents.baseZ, collision)
                miniMap.draw(ents, yaw)
                miniDrawn = true
            }
            lastFrame = out
            return out
        }
    }

    /** Last fully drawn frame — replayed while [sceneState] is 1 (TS freeze). */
    private var lastFrame: IntArray? = null

    /** One breadcrumb per freeze episode (crossing diagnostics). */
    private var freezeLogged = false

    /**
     * Interface layer over the 3D frame (TS drawMainModal + main-overlay +
     * chat-area modals): the main modal and overlay are full-viewport (the TS
     * game area == the canvas), chat/tut modals ride the foot of the canvas
     * where the chat box lives. Requires [ifaces]; no-op before login.
     */
    private fun drawInterfaceOverlays(out: IntArray) {
        val st = ifaces ?: return
        val cycle = (renderBeats.get() and 0x7fffffff).toInt()
        rs.lostcity.client377.game.graphics.Pix2D.setPixels(out, viewWidth, viewHeight)
        // TS order: overlay under modal under chat-modal (Client 11648+).
        if (st.mainOverlayId != -1) {
            rs.lostcity.client377.game.config.IfType.list.getOrNull(st.mainOverlayId)?.let {
                if (st.legacy) {
                    // 289 overlays carry the fixed 2004 screen's geometry:
                    // scale-fit them like the main modal, never clipped.
                    val r = legacyModalRect(it)
                    if (r[2] != it.width || r[3] != it.height) {
                        drawLegacyScaledModal(out, st, it, r, cycle)
                        return@let
                    }
                    InterfaceRenderer.drawInterface(st, it, r[0], r[1], 0, cycle)
                    return@let
                }
                InterfaceRenderer.drawInterface(st, it, (viewWidth - it.width) / 2, (viewHeight - it.height) / 2, 0, cycle, topLevel = true)
            }
        }
        mainModalRoot()?.let {
            if (st.legacy) {
                val r = legacyModalRect(it)
                if (r[2] != it.width || r[3] != it.height) {
                    drawLegacyScaledModal(out, st, it, r, cycle)
                    return@let
                }
                InterfaceRenderer.drawInterface(st, it, r[0], r[1], 0, cycle)
                return@let
            }
            InterfaceRenderer.drawInterface(st, it, (viewWidth - it.width) / 2, (viewHeight - it.height) / 2, 0, cycle, topLevel = true)
        }
        // Chat-console modals ride the chat strip at the world's foot — or the
        // dock panel, when the shell draws the dock (avoids double rendering).
        val chatY = viewHeight - Panel.CHAT_H
        val chatModal = if (dockOwnsChatModal) null else chatRoot()
        if (chatModal != null) {
            val (anchX, anchY) = if (st.legacy) {
                // 2004 dialog: anchored to its chat-box coordinates (measured
                // child block, centered + bottom-anchored), never off-screen.
                val r = legacyChatRect(chatModal)
                r[0] to r[1]
            } else {
                (viewWidth - chatModal.width) / 2 to (chatY - chatModal.height).coerceAtLeast(0)
            }
            // v0.32.1 (user: "dialogue background should be khaki"): the
            // fork draws the modal over the classic khaki `chatback` chat
            // panel (TS 11697 plotSprite) — without it the option text
            // floats on the world map. Both modes get it now.
            // v0.32.7: the plate is the LOCKED window rect (constant for
            // every dialogue, user: "all dialogue boxes ... should be locked
            // to the same position"), not a per-modal child scan that
            // changed size between beats. 289/legacy keeps its measured
            // 2004-geometry block.
            val pad = 10
            var minX: Int
            var minY: Int
            var maxX: Int
            var maxY: Int
            if (st.legacy) {
                minX = Int.MAX_VALUE; minY = Int.MAX_VALUE; maxX = -1; maxY = 0
                val ks = chatModal.children
                if (ks != null) {
                    for (i in ks.indices) {
                        val c = rs.lostcity.client377.game.config.IfType.list.getOrNull(ks[i]) ?: continue
                        val cx = (chatModal.childX?.getOrNull(i) ?: 0) + c.x
                        val cy = (chatModal.childY?.getOrNull(i) ?: 0) + c.y
                        if (cx < minX) minX = cx
                        if (cy < minY) minY = cy
                        if (cx + c.width > maxX) maxX = cx + c.width
                        if (cy + c.height > maxY) maxY = cy + c.height
                    }
                }
            } else {
                minX = ChatModalRender.PLATE_X
                minY = ChatModalRender.PLATE_Y
                maxX = ChatModalRender.PLATE_X + ChatModalRender.PLATE_W
                maxY = ChatModalRender.PLATE_Y + ChatModalRender.PLATE_H
            }
            run {
                val plateL = anchX + minX - pad
                val plateT = anchY + minY - pad
                val plateW = (maxX - minX) + pad * 2
                val plateH = (maxY - minY) + pad * 2
                rs.lostcity.client377.game.graphics.Pix2D.fillRect(
                    plateL, plateT, plateW, plateH, 0xB9A887,
                )
                st.chatBack?.let { back ->
                    val px = rs.lostcity.client377.game.graphics.Pix2D
                    val sx1 = px.clipMinX
                    val sy1 = px.clipMinY
                    val sx2 = px.clipMaxX
                    val sy2 = px.clipMaxY
                    px.setClipping(plateL, plateT, plateL + plateW, plateT + plateH)
                    back.plotSprite(
                        plateL + (plateW - back.owi) / 2,
                        plateT + (plateH - back.ohi) / 2,
                    )
                    px.setClipping(sx1, sy1, sx2, sy2)
                }
                rs.lostcity.client377.game.graphics.Pix2D.drawRect(
                    plateL, plateT, plateW, plateH, 0x6B5B3A,
                )
            }
            InterfaceRenderer.drawInterface(st, chatModal, anchX, anchY, 0, cycle)
        }
        // (the tutorial overlay, st.tutComId, rides the dock content box —
        // GameEngine.drawUiDock via DockRenderer.panel)
    }

    /** Head-icon / quest-arrow sprites (`headicons_prayer`/`headicons_hint`). */
    private var headicons: Array<rs.lostcity.client377.game.graphics.Pix32?> = arrayOfNulls(20)

    /** Hitsplat sprites (`hitmarks` media pack, TS 0..19) + the p11 number font. */
    private var hitmarks: Array<rs.lostcity.client377.game.graphics.Pix32?> = arrayOfNulls(20)
    private var splatFont: rs.lostcity.client377.game.graphics.PixFont? = null

    private var projX = -1
    private var projY = -1

    /** TS `getOverlayPos`: world XZ + height above ground → screen coords. */
    private fun projectOverlay(ents: EntityUpdates, x: Int, z: Int, height: Int) {
        projX = -1
        projY = -1
        if (x < 128 || z < 128 || x > 13056 || z > 13056) return
        val y = ents.getAvH(x, z, ents.minusedlevel) - height
        var dx = x - lastCamX
        var dy = y - lastCamY
        var dz = z - lastCamZ
        val sinPitch = rs.lostcity.client377.game.dash3d.Pix3D.sinTable[camera.pitch]
        val cosPitch = rs.lostcity.client377.game.dash3d.Pix3D.cosTable[camera.pitch]
        val sinYaw = rs.lostcity.client377.game.dash3d.Pix3D.sinTable[camera.yaw]
        val cosYaw = rs.lostcity.client377.game.dash3d.Pix3D.cosTable[camera.yaw]
        var tmp = (dz * sinYaw + dx * cosYaw) shr 16
        dz = (dz * cosYaw - dx * sinYaw) shr 16
        dx = tmp
        tmp = (dy * cosPitch - dz * sinPitch) shr 16
        dz = (dy * sinPitch + dz * cosPitch) shr 16
        dy = tmp
        if (dz >= 50) {
            projX = rs.lostcity.client377.game.dash3d.Pix3D.originX + ((dx shl 9) / dz)
            projY = rs.lostcity.client377.game.dash3d.Pix3D.originY + ((dy shl 9) / dz)
        }
    }

    /**
     * TS `entityOverlays` + `coordArrow` (arrow slice): prayer/head icons and
     * the blinking quest arrow over the hinted npc/player/tile. Drawn into the
     * frame via `Pix2D` right after the 3D pass, before alpha is stamped on.
     */
    private fun drawOverlays(out: IntArray, ents: EntityUpdates) {
        val hintArrow = headicons[2]
        val playerArrow = headicons[7]
        splatCount = 0
        rs.lostcity.client377.game.graphics.Pix2D.setPixels(
            out,
            viewWidth,
            viewHeight,
        )

        // TS `coordArrow`: tile hint (type 2), blink every other half-second
        if (ents.hintType == 2 && hintArrow != null) {
            projectOverlay(
                ents,
                ((ents.hintTileX - ents.baseX) shl 7) + ents.hintOffsetX,
                ((ents.hintTileZ - ents.baseZ) shl 7) + ents.hintOffsetZ,
                ents.hintHeight * 2,
            )
            if (projX > -1 && ents.loopCycle % 20 < 10) {
                hintArrow.plotSprite(projX - 12, projY - 28)
            }
        }

        for (index in -1 until ents.playerCount + ents.npcCount) {
            val entity: rs.lostcity.client377.game.dash3d.ClientEntity? = when {
                index == -1 -> ents.localPlayer
                index < ents.playerCount -> ents.players[ents.playerIds[index]]
                else -> ents.npc[ents.npcIds[index - ents.playerCount]]
            }
            if (entity == null || !entity.isReady()) continue

            if (index >= ents.playerCount) {
                val type = (entity as rs.lostcity.client377.game.dash3d.ClientNpc).type
                if (type != null && type.headicon >= 0 && type.headicon < headicons.size) {
                    projectOverlay(ents, entity.x, entity.z, entity.height + 15)
                    if (projX > -1) headicons[type.headicon]?.plotSprite(projX - 12, projY - 30)
                }
                if (hintArrow != null && ents.hintType == 1 &&
                    ents.hintNpc == ents.npcIds[index - ents.playerCount] &&
                    ents.loopCycle % 20 < 10
                ) {
                    projectOverlay(ents, entity.x, entity.z, entity.height + 15)
                    if (projX > -1) hintArrow.plotSprite(projX - 12, projY - 28)
                }
            } else {
                var yOff = 30
                val player = entity as rs.lostcity.client377.game.dash3d.ClientPlayer
                if (player.headicons != 0) {
                    projectOverlay(ents, entity.x, entity.z, entity.height + 15)
                    if (projX > -1) {
                        for (icon in 0 until 8) {
                            if (player.headicons and (1 shl icon) != 0) {
                                headicons[icon]?.plotSprite(projX - 12, projY - yOff)
                                yOff -= 25
                            }
                        }
                    }
                }
                if (index >= 0 && playerArrow != null && ents.hintType == 10 &&
                    ents.hintPlayer == ents.playerIds[index]
                ) {
                    projectOverlay(ents, entity.x, entity.z, entity.height + 15)
                    if (projX > -1) playerArrow.plotSprite(projX - 12, projY - yOff)
                }
            }

            // TS `entityOverlays` health bar: 30px green/red bar while in
            // combat (`combatCycle = loopCycle + 300` on every hitmark).
            if (entity.combatCycle > ents.loopCycle && entity.totalHealth > 0) {
                projectOverlay(ents, entity.x, entity.z, entity.height + 15)
                if (projX > -1) {
                    var w = (entity.health * 30) / entity.totalHealth
                    if (w > 30) w = 30
                    if (w < 0) w = 0
                    rs.lostcity.client377.game.graphics.Pix2D.fillRect(
                        projX - 15, projY - 3, w, 5,
                        rs.lostcity.client377.game.graphics.Colour.GREEN,
                    )
                    rs.lostcity.client377.game.graphics.Pix2D.fillRect(
                        projX - 15 + w, projY - 3, 30 - w, 5,
                        rs.lostcity.client377.game.graphics.Colour.RED,
                    )
                }
            }

            // TS `entityOverlays` hitsplat record: up to 4 splats, offset
            // fan-out so simultaneous hits stay readable; painted after the
            // loop (below) so no later entity occludes them.
            for (slot in 0 until 4) {
                if (entity.damageCycles[slot] <= ents.loopCycle) continue
                projectOverlay(ents, entity.x, entity.z, entity.height / 2)
                if (projX <= -1) continue
                var sx = projX
                var sy = projY
                when (slot) {
                    1 -> sy -= 20
                    2 -> {
                        sx -= 15; sy -= 10
                    }
                    3 -> {
                        sx += 15; sy -= 10
                    }
                }
                if (splatCount < 64) {
                    splatX[splatCount] = sx
                    splatY[splatCount] = sy
                    splatType[splatCount] = entity.damageTypes[slot]
                    splatValue[splatCount] = entity.damageValues[slot]
                    splatCount++
                }
            }
        }

        // TS paints the recorded splats after the entity pass: hitmark sprite
        // + black/white offset number (p11).
        for (i in 0 until splatCount) {
            val type = splatType[i]
            if (type in hitmarks.indices) {
                hitmarks[type]?.plotSprite(splatX[i] - 12, splatY[i] - 12)
            }
            val num = splatValue[i].toString()
            splatFont?.centreString(num, splatX[i], splatY[i] + 4, rs.lostcity.client377.game.graphics.Colour.BLACK)
            splatFont?.centreString(num, splatX[i] - 1, splatY[i] + 3, rs.lostcity.client377.game.graphics.Colour.WHITE)
        }
    }

    // TS `entityOverlays` two-pass splat buffer (chat pass rides along later)
    private var splatCount = 0
    private val splatX = IntArray(64)
    private val splatY = IntArray(64)
    private val splatType = IntArray(64)
    private val splatValue = IntArray(64)

    /** One full frame (cycle + render) for tests and utility paths. */
    fun cycleAndRender(): IntArray? {
        gameCycle()
        return renderScene()
    }

    /** True when `REBUILD_NORMAL` reported a centre zone other than the built one. */
    fun zoneChanged(): Boolean =
        (zoneX != 0 || zoneZ != 0) && (zoneX != centreZoneX || zoneZ != centreZoneZ)

    /**
     * TS `Client.noTimeoutTimer`: one `NO_TIMEOUT` per second keeps
     * `lastConnected` fresh — without it the engine flags idle logout at
     * 30 s and force-logouts 30 s later (session vanishes silently).
     */
    private var lastHeartBeat = 0L
    private fun heartBeat() {
        val now = System.currentTimeMillis()
        if (now - lastHeartBeat < 1_000) return
        lastHeartBeat = now
        runCatching {
            session?.login?.beginOut(rs.lostcity.client377.game.constants.ClientProt.NO_TIMEOUT)
            session?.login?.flushOut()
        }
    }

    // last camera used by [cycleAndRender] — the pick pass must match it
    private var lastCamX = 0

    /** Rotation of the last RENDERED frame (tap picking projects against
     * these, not the live camera — see [menuAt]). */
    private var lastYaw = 0
    private var lastPitch = 0
    private var lastCamY = 0
    private var lastCamZ = 0
    private var lastCamLevel = 0

    /**
     * TS chat send (`MESSAGE_PUBLIC`): sanitize + filter, packet out
     * (size1, colour, effect, WordPack payload), and echo locally —
     * bubble fields on the local player plus the console queue, like TS.
     */
    fun say(message: String) {
        val login = session?.login ?: return
        if (message.startsWith("::")) {
            // dev console (CLIENT_CHEAT, TS `con_cmd`): engine treats a
            // non-production login as dev staff, so `::tele …` etc. work on
            // the local world — the mobile shell's only admin channel.
            runCatching {
                val out = login.beginOut(ClientProt.CLIENT_CHEAT)
                out.p1(0) // size placeholder, stamped below (size -1 prot)
                val start = out.pos // AFTER the placeholder — psize1 stamps the byte before it
                out.pjstr(message.substring(2))
                out.psize1(out.pos - start)
                login.flushOut()
                android.util.Log.i("LC377DBG", "console sent: $message")
            }.onFailure { android.util.Log.e("LC377DBG", "console send failed", it) }
            entities?.let { ents ->
                synchronized(ents) { ents.addChat(2, message, "") }
            }
            return
        }
        val filtered = runCatching {
            rs.lostcity.client377.game.wordfilter.WordFilter.filter(
                rs.lostcity.client377.game.wordfilter.WordPack.sanitize(message),
            )
        }.getOrDefault(message)
        val out = login.beginOut(ClientProt.MESSAGE_PUBLIC)
        out.p1(0) // size placeholder, stamped below
        val start = out.pos
        out.p1(0) // colour (input-bar picker lands with the phase-5 keyboard)
        out.p1(0) // effect
        rs.lostcity.client377.game.wordfilter.WordPack.pack(out, filtered)
        out.psize1(out.pos - start)
        login.flushOut()

        entities?.let { ents ->
            synchronized(ents) {
                val lp = ents.localPlayer
                lp.chatMessage = filtered
                lp.chatColour = 0
                lp.chatEffect = 0
                lp.chatTimer = 150
                ents.addChat(2, filtered, lp.name)
            }
        }
    }

    /** Newest console lines for the chat overlay (oldest first). */
    fun chatLines(max: Int = 5): List<String> {
        val ents = entities ?: return emptyList()
        synchronized(ents) { return ents.chatLines(max) }
    }

    /**
     * TS `updateMousePicking` + the click→`tryMove` handler: run a picking
     * render at the current camera for a viewport point (in the loop's
     * current render-viewport space), then walk to the picked ground tile.
     * Returns the TS
     * `tryMoveNearest` flag (0/1) or -1 when nothing was picked / routed.
     */
    fun tapToWalk(viewX: Int, viewY: Int): Int {
        val w = world ?: return -1
        val ents = entities ?: return -1
        if (session == null || groundh == null) return -1
        synchronized(ents) {
            World.updateMousePicking(viewX, viewY)
            renderer.render(
                w, lastCamX, lastCamY, lastCamZ, lastCamLevel,
                lastYaw, lastPitch, pre = { ents.drawEntities() },
            )
            val gx = World.groundX
            val gz = World.groundZ
            if (gx == -1 || gz == -1) {
                android.util.Log.i("LC377DBG", "tapToWalk picking miss view=$viewX,$viewY")
                return -1
            }
            return walkTo(gx, gz)
        }
    }

    // ---- world click menu (TS `addWorldOptions` subset, phase 5) ----

    /** Menu actions this slice can execute (TS `MiniMenuAction` subset). */
    enum class WorldAction {
        WALK,
        OP_NPC1, OP_NPC2, OP_NPC3, OP_NPC4, OP_NPC5, OP_NPC_EXAMINE,
        OP_PLAYER1, OP_PLAYER2, OP_PLAYER3, OP_PLAYER4, OP_PLAYER5,
        OP_OBJ1, OP_OBJ2, OP_OBJ3, OP_OBJ4, OP_OBJ5, OP_OBJ_EXAMINE,
        OP_LOC1, OP_LOC2, OP_LOC3, OP_LOC4, OP_LOC5, OP_LOC_EXAMINE,
        OP_USE_NPC, OP_USE_LOC,
        TGT_NPC, TGT_PLAYER, TGT_OBJ, TGT_LOC,
    }

    /** One menu row: action + TS `menuParam*` payload + display label. */
    data class WorldMenuItem(val action: WorldAction, val paramA: Int, val paramB: Int, val paramC: Int, val label: String)

    /**
     * Project a world point to viewport pixels for use with [menuAt], using
     * the same `Model.worldRender` camera math the draw pass runs. Returns
     * null when the point is behind the camera.
     */
    fun screenPoint(x: Int, y: Int, z: Int): Pair<Int, Int>? {
        val sinPitch = rs.lostcity.client377.game.dash3d.Pix3D.sinTable[camera.pitch]
        val cosPitch = rs.lostcity.client377.game.dash3d.Pix3D.cosTable[camera.pitch]
        val sinYaw = rs.lostcity.client377.game.dash3d.Pix3D.sinTable[camera.yaw]
        val cosYaw = rs.lostcity.client377.game.dash3d.Pix3D.cosTable[camera.yaw]

        val relX = x - lastCamX
        val relY = y - lastCamY
        val relZ = z - lastCamZ
        val zPrime = (relZ * cosYaw - relX * sinYaw) shr 16
        val midX = (relZ * sinYaw + relX * cosYaw) shr 16
        val midZ = (relY * sinPitch + zPrime * cosPitch) shr 16
        if (midZ <= 50) {
            return null
        }
        val midY = (relY * cosPitch - zPrime * sinPitch) shr 16
        val sx = rs.lostcity.client377.game.dash3d.Pix3D.originX +
            rs.lostcity.client377.game.dash3d.Model.jsDiv(midX shl 9, midZ) + 4
        val sy = rs.lostcity.client377.game.dash3d.Pix3D.originY +
            rs.lostcity.client377.game.dash3d.Model.jsDiv(midY shl 9, midZ) + 4
        return sx to sy
    }

    /** The ground-layer loc typecode on a tile (0 when free; live-test probe). */
    fun menuSceneTypeCode(x: Int, z: Int): Int {
        val w = world ?: return 0
        val ents = entities ?: return 0
        synchronized(ents) {
            return w.sceneType(ents.minusedlevel, x, z)
        }
    }

    /**
     * True when no loc with id [locId] currently occupies the ground layer of
     * the tile (live-test re-injection guard; takes the entities lock).
     */
    fun menuLocAbsent(locId: Int, x: Int, z: Int): Boolean {
        val w = world ?: return true
        val ents = entities ?: return true
        synchronized(ents) {
            val typecode = w.sceneType(ents.minusedlevel, x, z)
            return typecode == 0 || ((typecode ushr 14) and 0x7fff) != locId
        }
    }

    /**
     * Run a picking render at the live camera and build the world click menu
     * (TS `addWorldOptions`): walk + npc/player options via `Model.picked*`
     * model picking. Loc/ground-item options land with their object layers.
     */
    fun menuAt(viewX: Int, viewY: Int, alsoGroundOnTile: Boolean = false): List<WorldMenuItem> {
        val w = world ?: return emptyList()
        val ents = entities ?: return emptyList()
        if (session == null || groundh == null) return emptyList()
        synchronized(ents) {
            // pick pass: ground + model picking armed for this frame. The eye
            // AND rotation come from the last RENDERED frame (lastCam*/lastYaw
            // + lastPitch), never the live camera: taps land on the picture
            // the user is looking at, and mid-turn the live camera is ahead
            // of it (picks projected onto the wrong tile/entity — "tap the
            // NPC, get a walk").
            World.updateMousePicking(viewX, viewY)
            rs.lostcity.client377.game.dash3d.Model.mouseCheck = true
            rs.lostcity.client377.game.dash3d.Model.pickedCount = 0
            rs.lostcity.client377.game.dash3d.Model.mouseX = viewX - 4
            rs.lostcity.client377.game.dash3d.Model.mouseY = viewY - 4
            renderer.render(
                w, lastCamX, lastCamY, lastCamZ, lastCamLevel,
                lastYaw, lastPitch, pre = { ents.drawEntities() },
            )
            rs.lostcity.client377.game.dash3d.Model.mouseCheck = false

            // Spell target mode (TS targetMode == 1): replace the pick menu
            // with "Cast X on Y" entries, gated per entity class by the
            // spell's targetMask (TS add{Loc,Npc,Player,Obj}Options target
            // branches). "Walk here" and Examine vanish (TS addWorldOptions
            // guard: useMode/targetMode suppress the default menu).
            run {
                val st = ifaces
                if (st != null && st.targetMode) {
                    val picked = rs.lostcity.client377.game.dash3d.Model.pickedCount
                    val codes = rs.lostcity.client377.game.dash3d.Model.pickedEntityTypecode
                    val tgt = ArrayList<WorldMenuItem>()
                    var lastTc = -1
                    for (p in 0 until picked) {
                        val tc = codes[p]
                        if (tc == lastTc) continue
                        lastTc = tc
                        val tx = tc and 0x7f
                        val tz = (tc ushr 7) and 0x7f
                        val etype = (tc ushr 29) and 0x3
                        val tid = (tc ushr 14) and 0x7fff
                        when (etype) {
                            1 -> if (st.targetMask and 0x2 != 0) {
                                val npc = ents.npc[tid] ?: continue
                                val nm = npc.type?.name ?: continue
                                tgt += WorldMenuItem(WorldAction.TGT_NPC, tid, tx, tz, st.targetOp + " @yel@$nm")
                            }
                            0 -> if (st.targetMask and 0x8 != 0) {
                                val pl = ents.players[tid] ?: continue
                                tgt += WorldMenuItem(WorldAction.TGT_PLAYER, tid, tx, tz, st.targetOp + " @whi@${pl.name}")
                            }
                            2 -> if (st.targetMask and 0x4 != 0 && w.typeCode2(ents.minusedlevel, tx, tz, tc) >= 0) {
                                val loc = rs.lostcity.client377.game.config.LocType.list(tid)
                                tgt += WorldMenuItem(WorldAction.TGT_LOC, tc, tx, tz, st.targetOp + " @cya@${loc.name}")
                            }
                            3 -> if (st.targetMask and 0x1 != 0) {
                                val stack = ents.groundObj[ents.minusedlevel][tx][tz] ?: continue
                                for (i in stack.items.indices.reversed()) {
                                    val obj = stack.items[i]
                                    val nm = rs.lostcity.client377.game.config.ObjType.list(obj.id).name
                                    tgt += WorldMenuItem(WorldAction.TGT_OBJ, obj.id, tx, tz, st.targetOp + " @lre@$nm")
                                }
                            }
                        }
                    }
                    return tgt
                }
            }

            val entries = ArrayList<WorldMenuItem>()
            entries += WorldMenuItem(
                WorldAction.WALK, 0, World.groundX, World.groundZ, "Walk here",
            )
            // Held item (Use-armed): TS objSelected* puts "Use X with Y" on
            // every pickable npc/loc, above the regular ops.
            val heldName = ifaces?.usedItemName

            var lastTypecode = -1
            for (picked in 0 until rs.lostcity.client377.game.dash3d.Model.pickedCount) {
                val typecode = rs.lostcity.client377.game.dash3d.Model.pickedEntityTypecode[picked]
                val x = typecode and 0x7f
                val z = (typecode ushr 7) and 0x7f
                val entityType = (typecode ushr 29) and 0x3
                val typeId = (typecode ushr 14) and 0x7fff
                if (typecode == lastTypecode) continue
                lastTypecode = typecode

                if (entityType == 2) {
                    // TS `addWorldOptions` loc branch (use/target modes land
                    // with the interface layer). multiloc resolution needs the
                    // var-store (interface layer), so the raw config is used.
                    if (w.typeCode2(ents.minusedlevel, x, z, typecode) < 0) continue
                    val loc = rs.lostcity.client377.game.config.LocType.list(typeId)
                    if (heldName != null) {
                        entries += WorldMenuItem(
                            WorldAction.OP_USE_LOC, typecode, x, z,
                            "Use $heldName with @cya@" + loc.name,
                        )
                    }
                    val ops = loc.op
                    if (ops != null) {
                        var i = 4
                        while (i >= 0) {
                            val label = ops[i]
                            if (label != null) {
                                entries += WorldMenuItem(
                                    when (i) {
                                        0 -> WorldAction.OP_LOC1
                                        1 -> WorldAction.OP_LOC2
                                        2 -> WorldAction.OP_LOC3
                                        3 -> WorldAction.OP_LOC4
                                        else -> WorldAction.OP_LOC5
                                    },
                                    typecode, x, z, label + " @cya@" + loc.name,
                                )
                            }
                            i--
                        }
                    }
                    entries += WorldMenuItem(
                        WorldAction.OP_LOC_EXAMINE, loc.id shl 14, x, z, "Examine @cya@" + loc.name,
                    )
                } else if (entityType == 1) {
                    val npc = ents.npc[typeId]
                    if (npc != null && npc.type != null && npc.type!!.size == 1 &&
                        (npc.x and 0x7f) == 64 && (npc.z and 0x7f) == 64
                    ) {
                        for (i in 0 until ents.npcCount) {
                            val other = ents.npc[ents.npcIds[i]]
                            if (other !== npc && other != null && other.type != null &&
                                other.type!!.size == 1 && other.x == npc.x && other.z == npc.z
                            ) {
                                addNpcOptions(other.type!!, ents.npcIds[i], x, z, entries)
                            }
                        }
                        for (i in 0 until ents.playerCount) {
                            val other = ents.players[ents.playerIds[i]]
                            if (other != null && other.x == npc.x && other.z == npc.z) {
                                addPlayerOptions(other, ents.playerIds[i], x, z, entries)
                            }
                        }
                    }
                    if (npc?.type != null) {
                        addNpcOptions(npc.type!!, typeId, x, z, entries)
                        if (heldName != null) {
                            entries.add(
                                1,
                                WorldMenuItem(
                                    WorldAction.OP_USE_NPC, typeId, x, z,
                                    "Use $heldName with @yel@" + npc.type!!.name,
                                ),
                            )
                        }
                    }
                } else if (entityType == 0) {
                    val player = ents.players[typeId]
                    if (player != null && (player.x and 0x7f) == 64 && (player.z and 0x7f) == 64) {
                        for (i in 0 until ents.npcCount) {
                            val other = ents.npc[ents.npcIds[i]]
                            if (other != null && other.type != null && other.type!!.size == 1 &&
                                other.x == player.x && other.z == player.z
                            ) {
                                addNpcOptions(other.type!!, ents.npcIds[i], x, z, entries)
                            }
                        }
                        for (i in 0 until ents.playerCount) {
                            val other = ents.players[ents.playerIds[i]]
                            if (other !== player && other != null && other.x == player.x && other.z == player.z) {
                                addPlayerOptions(other, ents.playerIds[i], x, z, entries)
                            }
                        }
                    }
                    if (player != null) addPlayerOptions(player, typeId, x, z, entries)
                } else if (entityType == 3) {
                    // TS `addWorldOptions` ground-object branch (use/target
                    // modes land with the interface layer)
                    val objs = ents.groundObj[ents.minusedlevel][x][z] ?: continue
                    for (i in objs.items.indices.reversed()) {
                        val obj = objs.items[i]
                        val type = rs.lostcity.client377.game.config.ObjType.list(obj.id)
                        val ops = type.op
                        var op = 4
                        while (op >= 0) {
                            val label = ops?.get(op)
                            if (label != null) {
                                entries += objOpEntry(op, label + " @lre@" + type.name, obj.id, x, z)
                            } else if (op == 2) {
                                entries += WorldMenuItem(WorldAction.OP_OBJ3, obj.id, x, z, "Take @lre@" + type.name)
                            }
                            op--
                        }
                        entries += WorldMenuItem(WorldAction.OP_OBJ_EXAMINE, obj.id, x, z, "Examine @lre@" + type.name)
                    }
                }
                // entityType 2 (loc): ports with the loc-change layer
            }

            // Long-press ("show all") affordance: coins on a tile whose model
            // is tiny never win the 9px picking box, and the shell has no
            // right-click to reach the second entity — append the picked
            // tile's ground stacks so Take always appears under the finger.
            if (alsoGroundOnTile && entries.none {
                    it.action.name.startsWith("OP_OBJ")
                }
            ) {
                val gx = World.groundX
                val gz = World.groundZ
                val objs = if (gx != -1 && gz != -1) {
                    ents.groundObj[ents.minusedlevel][gx][gz]
                } else {
                    null
                }
                if (objs != null) {
                    for (i in objs.items.indices.reversed()) {
                        val obj = objs.items[i]
                        val type = rs.lostcity.client377.game.config.ObjType.list(obj.id)
                        val ops = type.op
                        var op = 4
                        while (op >= 0) {
                            val label = ops?.get(op)
                            if (label != null) {
                                entries += objOpEntry(op, label + " @lre@" + type.name, obj.id, gx, gz)
                            } else if (op == 2) {
                                entries += WorldMenuItem(WorldAction.OP_OBJ3, obj.id, gx, gz, "Take @lre@" + type.name)
                            }
                            op--
                        }
                        entries += WorldMenuItem(WorldAction.OP_OBJ_EXAMINE, obj.id, gx, gz, "Examine @lre@" + type.name)
                    }
                }
            }

            // Touch fallback: model picking is pixel-precise, which is cruel
            // to fat fingers on small distant sprites. If NOTHING pickable was
            // hit, offer the nearest npc whose projected sprite is close.
            // Only on an otherwise-empty pick: when the finger accurately
            // landed on another model (a tree), the TS menu (and its default)
            // belongs to that model, and the fallback must not steal it.
            if (entries.size <= 1) {
                var best: rs.lostcity.client377.game.dash3d.ClientNpc? = null
                var bestId = -1
                var bestDx = 0
                var bestDy = 0
                var bestDist = 34 * 34
                for (pi in 0 until ents.playerCount) {
                    val pid = ents.playerIds[pi]
                    val pl = ents.players[pid] ?: continue
                    if (!pl.isReady()) continue
                    projectOverlay(ents, pl.x, pl.z, pl.height + 15)
                    val dxp = projX - viewX
                    val dyp = projY - 12 - viewY
                    if (projX > -1 && dxp * dxp + dyp * dyp < 34 * 34) {
                        addPlayerOptions(pl, pid, pl.x and 0x7f, pl.z and 0x7f, entries)
                        break
                    }
                }
                for (i in 0 until ents.npcCount) {
                    val nid = ents.npcIds[i]
                    val npc = ents.npc[nid] ?: continue
                    if (!npc.isReady()) continue
                    projectOverlay(ents, npc.x, npc.z, npc.height + 15)
                    val dx0 = projX
                    if (projX <= -1) continue
                    val dx = projX - viewX
                    val dy = projY - 12 - viewY
                    val d = dx * dx + dy * dy
                    if (d < bestDist) {
                        bestDist = d
                        best = npc
                        bestId = nid
                        bestDx = dx
                        bestDy = dy
                    }
                }
                if (best != null) {
                    addNpcOptions(best.type!!, bestId, best.x and 0x7f, best.z and 0x7f, entries)
                } else if (ents.hintType == 1 && ents.hintNpc != -1) {
                    // Tutorial flow: the hinted npc is what the player aims at;
                    // its wandering sprite is small onscreen, so accept a
                    // generous radius around the projected position.
                    val hinted = ents.npc[ents.hintNpc]
                    if (hinted != null && hinted.isReady()) {
                        projectOverlay(ents, hinted.x, hinted.z, hinted.height + 15)
                        val hx = projX - viewX
                        val hy = projY - 12 - viewY
                        if (projX > -1 && hx * hx + hy * hy < 130 * 130) {
                            addNpcOptions(
                                hinted.type!!,
                                ents.hintNpc,
                                hinted.x and 0x7f,
                                hinted.z and 0x7f,
                                entries,
                            )
                        }
                    }
                }
            }
            // TS menu fix-up (Client.ts bubble loop after `addWorldOptions`):
            // rows whose MiniMenuAction code exceeds 1000 — every Examine row
            // (LOC6=1381, NPC6=1714, OBJ6=1152) and OP_LOC5 (1071) — bubble to
            // the FRONT of the list (stable, never swapping with each other).
            // The engine left-click then runs the LAST row
            // (`doAction(menuNumEntries - 1)`): the PRIMARY op of the LAST
            // PICKED entity, i.e. the FRONTMOST one under the finger. Without
            // this order, a tap on an NPC standing in front of a tree ran the
            // tree's op (far entity first) — the "client actions
            // inconsistent" report.
            val (prio, rest) = entries.partition {
                it.action == WorldAction.OP_NPC_EXAMINE ||
                    it.action == WorldAction.OP_LOC_EXAMINE ||
                    it.action == WorldAction.OP_OBJ_EXAMINE ||
                    it.action == WorldAction.OP_LOC5
            }
            return prio + rest
        }
    }

    private fun objOpEntry(op: Int, label: String, id: Int, x: Int, z: Int): WorldMenuItem = WorldMenuItem(
        when (op) {
            0 -> WorldAction.OP_OBJ1
            1 -> WorldAction.OP_OBJ2
            2 -> WorldAction.OP_OBJ3
            3 -> WorldAction.OP_OBJ4
            else -> WorldAction.OP_OBJ5
        },
        id, x, z, label,
    )

    /** TS `addNpcOptions` (non-use/target modes). */
    private fun addNpcOptions(
        type: rs.lostcity.client377.game.config.NpcType,
        id: Int,
        x: Int,
        z: Int,
        out: MutableList<WorldMenuItem>,
    ) {
        val ents = entities ?: return
        val lp = ents.localPlayer
        var tooltip: String? = type.name
        if (type.vislevel != 0) {
            tooltip = tooltip + ents.combatColourCode(lp.combatLevel, type.vislevel) + " (level-" + type.vislevel + ")"
        }
        val op = type.op
        if (op != null) {
            for (i in 4 downTo 0) {
                val label = op[i] ?: continue
                if (label.lowercase() == "attack") continue
                out += npcOpEntry(i, label + " @yel@" + tooltip, id, x, z)
            }
            for (i in 4 downTo 0) {
                val label = op[i] ?: continue
                if (label.lowercase() != "attack") continue
                out += npcOpEntry(i, label + " @yel@" + tooltip, id, x, z)
            }
        }
        out += WorldMenuItem(WorldAction.OP_NPC_EXAMINE, id, x, z, "Examine @yel@" + tooltip)
    }

    private fun npcOpEntry(i: Int, label: String, id: Int, x: Int, z: Int): WorldMenuItem = WorldMenuItem(
        when (i) {
            0 -> WorldAction.OP_NPC1
            1 -> WorldAction.OP_NPC2
            2 -> WorldAction.OP_NPC3
            3 -> WorldAction.OP_NPC4
            else -> WorldAction.OP_NPC5
        },
        id, x, z, label,
    )

    /** TS `addPlayerOptions` (non-use/target modes). */
    private fun addPlayerOptions(
        player: rs.lostcity.client377.game.dash3d.ClientPlayer,
        id: Int,
        x: Int,
        z: Int,
        out: MutableList<WorldMenuItem>,
    ) {
        val ents = entities ?: return
        val lp = ents.localPlayer
        if (player === lp || out.size >= 400) return
        val tooltip = if (player.skillLevel == 0) {
            player.name + ents.combatColourCode(lp.combatLevel, player.combatLevel) + " (level-" + player.combatLevel + ")"
        } else {
            player.name + " (skill-" + player.skillLevel + ")"
        }
        for (i in 4 downTo 0) {
            val op = ents.playerOps[i] ?: continue
            out += WorldMenuItem(
                when (i) {
                    0 -> WorldAction.OP_PLAYER1
                    1 -> WorldAction.OP_PLAYER2
                    2 -> WorldAction.OP_PLAYER3
                    3 -> WorldAction.OP_PLAYER4
                    else -> WorldAction.OP_PLAYER5
                },
                id, x, z, op + " @whi@" + tooltip,
            )
        }
        // TS renames the walk row to the player's tooltip
        for (i in out.indices) {
            if (out[i].action == WorldAction.WALK) {
                out[i] = out[i].copy(label = "Walk here @whi@" + tooltip)
                break
            }
        }
    }

    /**
     * Execute a menu row: TS order is op-click route attempt (`MOVE_OPCLICK`,
     * never-nearest) + the entity-op packet; examine lands in the console.
     */
    fun runMenuItem(item: WorldMenuItem) {
        android.util.Log.i("LC377DBG", "runMenuItem ${item.action} '${item.label}'")
        val ents = entities ?: return
        synchronized(ents) {
            if (item.action == WorldAction.WALK) {
                if (item.paramB >= 0 && item.paramC >= 0) walkTo(item.paramB, item.paramC)
                return
            }
            if (item.action == WorldAction.OP_NPC_EXAMINE) {
                val type = ents.npc[item.paramA]?.type ?: return
                val desc = type.desc
                ents.addChat(0, desc ?: ("It's " + type.name + "."), null)
                return
            }
            if (item.action == WorldAction.OP_OBJ_EXAMINE) {
                val type = rs.lostcity.client377.game.config.ObjType.list(item.paramA)
                val desc = type.desc
                ents.addChat(0, desc ?: ("It's a " + type.name + "."), null)
                return
            }
            if (item.action == WorldAction.OP_LOC_EXAMINE) {
                // TS OP_LOC6: client-side examine, no packet
                val loc = rs.lostcity.client377.game.config.LocType.list((item.paramA shr 14) and 0x7fff)
                val examine = loc.desc ?: ("It's a " + loc.name + ".")
                ents.addChat(0, examine, null)
                return
            }
            if (item.action == WorldAction.OP_USE_NPC) {
                useHeldOnNpc(ents, item.paramA)
                return
            }
            if (item.action == WorldAction.OP_USE_LOC) {
                useHeldOnLoc(ents, item.paramB, item.paramC, item.paramA)
                return
            }
            if (item.action.name.startsWith("TGT_")) {
                runTargetItem(ents, item)
                return
            }
            if (item.action.name.startsWith("OP_LOC")) {
                val opcode = when (item.action) {
                    WorldAction.OP_LOC1 -> ClientProt.OPLOC1
                    WorldAction.OP_LOC2 -> ClientProt.OPLOC2
                    WorldAction.OP_LOC3 -> ClientProt.OPLOC3
                    WorldAction.OP_LOC4 -> ClientProt.OPLOC4
                    else -> ClientProt.OPLOC5
                }
                interactWithLoc(ents, item.paramB, item.paramC, item.paramA, opcode)
                return
            }
            if (item.action.name.startsWith("OP_OBJ")) {
                // TS 8997-9071: route to the item tile (never nearest; plain
                // adjacency first, 1-tile box as fallback), then the OPOBJn
                // packet — payload writer variants per op.
                val objOp = item.action.ordinal - WorldAction.OP_OBJ1.ordinal // 0..4
                val success = tryMoveClick(ents, item.paramB, item.paramC, false, 0, 0, 0, 0, 0, ClientProt.MOVE_OPCLICK)
                if (!success) {
                    tryMoveClick(ents, item.paramB, item.paramC, false, 1, 1, 0, 0, 0, ClientProt.MOVE_OPCLICK)
                }
                val login = session?.login ?: return
                val out = login.beginOut(
                    intArrayOf(ClientProt.OPOBJ1, ClientProt.OPOBJ2, ClientProt.OPOBJ3, ClientProt.OPOBJ4, ClientProt.OPOBJ5)[objOp],
                )
                val gx = item.paramB + ents.baseX
                val gz = item.paramC + ents.baseZ
                val a = item.paramA
                if (session?.legacy == true) {
                    // 289: plain x, z, obj for every OPOBJn
                    out.p2(gx); out.p2(gz); out.p2(a)
                } else when (objOp) {
                    0 -> {
                        out.p2_alt2(gx); out.p2(gz); out.p2_alt3(a)
                    }
                    1 -> {
                        out.p2(gx); out.p2_alt2(gz); out.p2_alt3(a)
                    }
                    2 -> {
                        out.p2_alt3(a); out.p2_alt3(gx); out.p2_alt2(gz)
                    }
                    3 -> {
                        out.p2_alt2(a); out.p2_alt1(gz); out.p2(gx)
                    }
                    else -> {
                        out.p2_alt1(a); out.p2_alt2(gx); out.p2(gz)
                    }
                }
                login.flushOut()
                return
            }
            val isNpc = item.action.name.startsWith("OP_NPC")
            val opIndex = when (item.action) {
                WorldAction.OP_NPC1, WorldAction.OP_PLAYER1 -> 0
                WorldAction.OP_NPC2, WorldAction.OP_PLAYER2 -> 1
                WorldAction.OP_NPC3, WorldAction.OP_PLAYER3 -> 2
                WorldAction.OP_NPC4, WorldAction.OP_PLAYER4 -> 3
                else -> 4
            }
            val targetX: Int
            val targetZ: Int
            if (isNpc) {
                val npc = ents.npc[item.paramA] ?: return
                targetX = npc.routeX[0]
                targetZ = npc.routeZ[0]
            } else {
                val player = ents.players[item.paramA] ?: return
                targetX = player.routeX[0]
                targetZ = player.routeZ[0]
            }
            // No client-side approach walk for NPC/player ops: the engine
            // walk-ranges the player itself in setInteraction (OpNpcHandler),
            // and a client MOVE_OPCLICK to the target tile makes it answer
            // "I can't reach that!" and drop the interaction instead.
            if (kotlin.math.max(
                    kotlin.math.abs(targetX - ents.localPlayer.routeX[0]),
                    kotlin.math.abs(targetZ - ents.localPlayer.routeZ[0]),
                ) > 3
            ) {
                // far: pre-walk toward it client-side (saves an engine
                // round-trip); failures are fine, the engine closes the rest
                tryMoveClick(ents, targetX, targetZ, true, 1, 1, 0, 0, 0, ClientProt.MOVE_OPCLICK)
            }
            val login = session?.login ?: return
            val out = login.beginOut(
                if (isNpc) {
                    intArrayOf(ClientProt.OPNPC1, ClientProt.OPNPC2, ClientProt.OPNPC3, ClientProt.OPNPC4, ClientProt.OPNPC5)[opIndex]
                } else {
                    intArrayOf(ClientProt.OPPLAYER1, ClientProt.OPPLAYER2, ClientProt.OPPLAYER3, ClientProt.OPPLAYER4, ClientProt.OPPLAYER5)[opIndex]
                },
            )
            // TS per-op packet writer variants; 289: plain g2 slot
            if (session?.legacy == true) {
                out.p2(item.paramA)
            } else when {
                isNpc && opIndex == 0 -> out.p2_alt1(item.paramA)
                isNpc && opIndex == 1 -> out.p2_alt2(item.paramA)
                isNpc && opIndex == 2 -> out.p2_alt3(item.paramA)
                isNpc -> out.p2_alt1(item.paramA)
                opIndex == 0 -> out.p2_alt3(item.paramA)
                opIndex == 1 -> out.p2_alt2(item.paramA)
                opIndex == 2 -> out.p2_alt1(item.paramA)
                opIndex == 3 -> out.p2_alt1(item.paramA)
                else -> out.p2_alt2(item.paramA)
            }
            login.flushOut()
        }
    }

    /**
     * Pump cycles until the local player has an actual tile (first
     * `PLAYER_INFO` teleport after the map build). The engine streams the
     * position only once it leaves the rebuild stage, which lands a few
     * server cycles after the build finishes. Returns true when positioned.
     */
    suspend fun pumpUntilSpawned(timeoutMs: Long = 10_000): Boolean {
        val lp = entities?.localPlayer ?: return false
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < timeoutMs) {
            cycleAndRender()
            if (lp.routeX[0] != 0 || lp.routeZ[0] != 0) return true
            kotlinx.coroutines.delay(20)
        }
        return lp.routeX[0] != 0 || lp.routeZ[0] != 0
    }

    /**
     * TS `tryMove` + `MOVE_GAMECLICK` (type 0): route from the local player's
     * tile to the clicked tile, encode the packet and send it. Movement is
     * server-authoritative (the engine runs its own `findPath` and the local
     * player walks from the `PLAYER_INFO` `moveCode`s), so the route is not
     * applied locally — matching the TS client, which only sends and draws a
     * minimap flag. Returns the nearest-approach flag (TS `tryMoveNearest`),
     * or -1 when no route exists / the world is not ready.
     */
    fun walkTo(dstX: Int, dstZ: Int): Int {
        val ents = entities ?: return -1
        synchronized(ents) {
            val ok = tryMoveClick(ents, dstX, dstZ, true, 0, 0, 0, 0, 0, ClientProt.MOVE_GAMECLICK)
            android.util.Log.i(
                "LC377DBG",
                "walkTo dst=$dstX,$dstZ lp=${ents.localPlayer.routeX[0]},${ents.localPlayer.routeZ[0]} " +
                    "queue=${ents.localPlayer.routeLength} ok=$ok",
            )
            return if (ok) walker.tryMoveNearest else -1
        }
    }

    /**
     * Minimap tap → walk (TS: a minimap click outside the compass box walks
     * via MOVE_GAMECLICK; suppressed while a spell target is armed). [sx]/
     * [sy] are pixels in the 171×156 minimap frame.
     */
    fun minimapTap(
        sx: Float,
        sy: Float,
    ) {
        val ents = entities ?: return
        if (ifaces?.targetMode == true) return
        // Interactive widget (user): EVERY tap on the minimap walks,
        // including the compass corner — the tap's bearing from the dial
        // centre (98, 80.5) picks the walk direction, so off-disc taps
        // project to the disc edge instead of being ignored.
        var ddx = sx - 98f
        var ddz = sy - 80.5f
        val len = kotlin.math.sqrt(ddx * ddx + ddz * ddz)
        if (len < 2f) return
        if (len > 69f) {
            ddx *= 69f / len
            ddz *= 69f / len
        }
        val angle = camera.yaw and 0x7ff
        val sinA = rs.lostcity.client377.game.dash3d.Pix3D.sinTable[angle].toLong()
        val cosA = rs.lostcity.client377.game.dash3d.Pix3D.cosTable[angle].toLong()
        // invert the dot rotation (TS minimapDrawDot): dot px = rot of the
        // 4-px-per-tile offset by the camera yaw
        val x = (ddx * 65536f).toLong()
        val y = (-ddz * 65536f).toLong()
        val dx = (x * cosA - y * sinA) shr 16
        val dy = (x * sinA + y * cosA) shr 16
        val dTileX = ((dx shr 16) / 4).toInt()
        val dTileZ = ((dy shr 16) / 4).toInt()
        val p = ents.localPlayer
        walkTo((p.x shr 7) + dTileX, (p.z shr 7) + dTileZ)
    }

    /**
     * TS `Client.interactWithLoc`: route to the loc (shape/forceapproach aware),
     * then write the `OPLOCn` payload. Returns false when the loc is gone.
     * Caller must hold the entities lock.
     */
    /** Use-armed item on an npc: OPNPCU (TS objSelected* → opheldt family). */
    private fun useHeldOnNpc(ents: EntityUpdates, npcSlot: Int) {
        val st = ifaces ?: return
        val obj = st.usedItemObj
        val com = st.usedItemCom
        val slot = st.usedItemSlot
        st.clearHeldItem()
        val npc = ents.npc[npcSlot] ?: return
        if (kotlin.math.max(
                kotlin.math.abs(npc.routeX[0] - ents.localPlayer.routeX[0]),
                kotlin.math.abs(npc.routeZ[0] - ents.localPlayer.routeZ[0]),
            ) > 3
        ) {
            tryMoveClick(ents, npc.routeX[0], npc.routeZ[0], true, 1, 1, 0, 0, 0, ClientProt.MOVE_OPCLICK)
        }
        val login = session?.login ?: return
        val out = login.beginOut(ClientProt.OPNPCU)
        if (session?.legacy == true) {
            // 289: npcSlot, obj, slot, com all plain
            out.p2(npcSlot); out.p2(obj); out.p2(slot); out.p2(com)
        } else {
            out.p2(npcSlot); out.p2_alt1(obj); out.p2_alt3(com); out.p2(slot)
        }
        login.flushOut()
    }

    /** Use-armed item on a loc: OPLOCU (decode order loc,com,obj,z,slot,x). */
    private fun useHeldOnLoc(ents: EntityUpdates, x: Int, z: Int, typecode: Int) {
        val st = ifaces ?: return
        val obj = st.usedItemObj
        val com = st.usedItemCom
        val slot = st.usedItemSlot
        st.clearHeldItem()
        val locId = (typecode shr 14) and 0x7fff
        tryMoveClick(ents, x, z, false, 1, 1, 0, 0, 0, ClientProt.MOVE_OPCLICK)
        val login = session?.login ?: return
        val out = login.beginOut(ClientProt.OPLOCU)
        if (session?.legacy == true) {
            // 289: x, z, loc, obj, slot, com all plain
            out.p2(x + ents.baseX); out.p2(z + ents.baseZ); out.p2(locId)
            out.p2(obj); out.p2(slot); out.p2(com)
        } else {
            out.p2_alt1(locId); out.p2_alt1(com); out.p2_alt1(obj); out.p2_alt1(z + ents.baseZ)
            out.p2(slot); out.p2_alt3(x + ents.baseX)
        }
        login.flushOut()
    }

    /**
     * Cast the armed spell on an entity (TS TGT_* actions, 9086-9405):
     * approach, then OPNPCT / OPPLAYERT / OPOBJT / OPLOCT with the spell's
     * com id appended. Any pick disarms the target (TS handler-tail reset).
     * Caller must hold the entities lock.
     */
    private fun runTargetItem(ents: EntityUpdates, item: WorldMenuItem) {
        val st = ifaces ?: return
        val com = st.targetComId
        st.clearTarget()
        val login = session?.login ?: return
        when (item.action) {
            WorldAction.TGT_NPC -> {
                val npc = ents.npc[item.paramA] ?: return
                if (kotlin.math.max(
                        kotlin.math.abs(npc.routeX[0] - ents.localPlayer.routeX[0]),
                        kotlin.math.abs(npc.routeZ[0] - ents.localPlayer.routeZ[0]),
                    ) > 3
                ) {
                    tryMoveClick(ents, npc.routeX[0], npc.routeZ[0], true, 1, 1, 0, 0, 0, ClientProt.MOVE_OPCLICK)
                }
                val out = login.beginOut(ClientProt.OPNPCT)
                out.p2(item.paramA); out.p2(com)
            }
            WorldAction.TGT_PLAYER -> {
                val player = ents.players[item.paramA] ?: return
                if (kotlin.math.max(
                        kotlin.math.abs(player.routeX[0] - ents.localPlayer.routeX[0]),
                        kotlin.math.abs(player.routeZ[0] - ents.localPlayer.routeZ[0]),
                    ) > 3
                ) {
                    tryMoveClick(ents, player.routeX[0], player.routeZ[0], true, 1, 1, 0, 0, 0, ClientProt.MOVE_OPCLICK)
                }
                val out = login.beginOut(ClientProt.OPPLAYERT)
                out.p2(item.paramA); out.p2(com)
            }
            WorldAction.TGT_OBJ -> {
                val success = tryMoveClick(ents, item.paramB, item.paramC, false, 0, 0, 0, 0, 0, ClientProt.MOVE_OPCLICK)
                if (!success) {
                    tryMoveClick(ents, item.paramB, item.paramC, false, 1, 1, 0, 0, 0, ClientProt.MOVE_OPCLICK)
                }
                val out = login.beginOut(ClientProt.OPOBJT)
                out.p2(item.paramB + ents.baseX); out.p2(item.paramC + ents.baseZ)
                out.p2(item.paramA); out.p2(com)
            }
            WorldAction.TGT_LOC -> {
                interactWithLoc(ents, item.paramB, item.paramC, item.paramA, ClientProt.OPLOCT, com)
                return
            }
            else -> return
        }
        login.flushOut()
    }

    private fun interactWithLoc(ents: EntityUpdates, x: Int, z: Int, typecode: Int, opcode: Int, tgtComId: Int = -1): Boolean {
        val w = world ?: return false
        val locId = (typecode shr 14) and 0x7fff
        val info = w.typeCode2(ents.minusedlevel, x, z, typecode)
        if (info == -1) return false

        val shape = info and 0x1f
        val angle = (info shr 6) and 0x3

        if (shape == LocShape.CENTREPIECE_STRAIGHT || shape == LocShape.CENTREPIECE_DIAGONAL ||
            shape == LocShape.GROUND_DECOR
        ) {
            val loc = rs.lostcity.client377.game.config.LocType.list(locId)

            val width: Int
            val height: Int
            if (angle == LocAngle.WEST || angle == LocAngle.EAST) {
                width = loc.width
                height = loc.length
            } else {
                width = loc.length
                height = loc.width
            }

            var forceapproach = loc.forceapproach
            if (angle != 0) {
                forceapproach = ((forceapproach shl angle) and 0xf) + (forceapproach shr (4 - angle))
            }

            tryMoveClick(ents, x, z, false, width, height, 0, 0, forceapproach, ClientProt.MOVE_OPCLICK)
        } else {
            tryMoveClick(ents, x, z, false, 0, 0, angle, shape + 1, 0, ClientProt.MOVE_OPCLICK)
        }

        val login = session?.login ?: return false
        val out = login.beginOut(opcode)
        when {
            session?.legacy == true && opcode != ClientProt.OPLOCT -> {
                // 289: x, z, loc plain for every OPLOCn
                out.p2(x + ents.baseX); out.p2(z + ents.baseZ); out.p2(locId)
            }
            opcode == ClientProt.OPLOC1 -> {
                out.p2_alt2(x + ents.baseX); out.p2_alt1(z + ents.baseZ); out.p2_alt1(locId)
            }
            opcode == ClientProt.OPLOC2 -> {
                out.p2(locId); out.p2(x + ents.baseX); out.p2_alt2(z + ents.baseZ)
            }
            opcode == ClientProt.OPLOC3 -> {
                out.p2_alt2(z + ents.baseZ); out.p2_alt1(locId); out.p2_alt3(x + ents.baseX)
            }
            opcode == ClientProt.OPLOC4 -> {
                out.p2(x + ents.baseX); out.p2_alt1(z + ents.baseZ); out.p2(locId)
            }
            opcode == ClientProt.OPLOCT -> {
                // TS interactWithLoc else-branch + the TGT_LOC com suffix
                out.p2(x + ents.baseX); out.p2(z + ents.baseZ); out.p2(locId); out.p2(tgtComId)
            }
            else -> {
                out.p2_alt1(locId); out.p2_alt1(z + ents.baseZ); out.p2(x + ents.baseX)
            }
        }
        login.flushOut()
        return true
    }

    /**
     * TS `tryMove(...type)`: BFS route + click packet (game-click for walks,
     * `MOVE_OPCLICK` for op-targets; the minimap variant's 14 trailing bytes
     * land with the phase-5 minimap). Caller must hold the entities lock.
     */
    private fun tryMoveClick(
        ents: EntityUpdates,
        dstX: Int,
        dstZ: Int,
        tryNearest: Boolean,
        locWidth: Int,
        locLength: Int,
        locAngle: Int,
        locShape: Int,
        forceapproach: Int,
        packet: Int,
    ): Boolean {
        val cmap = collision?.get(ents.minusedlevel) ?: return false
        val login = session?.login ?: return false
        val lp = ents.localPlayer
        if (!walker.tryMove(
                cmap, lp.routeX[0], lp.routeZ[0], dstX, dstZ,
                tryNearest, locWidth, locLength, locAngle, locShape, forceapproach,
            )
        ) {
            android.util.Log.i(
                "LC377DBG",
                "tryMove FAILED src=${lp.routeX[0]},${lp.routeZ[0]} dst=$dstX,$dstZ " +
                    "lvl=${ents.minusedlevel} " +
                        ("srcFlags=" + (cmap.flags.getOrNull((lp.routeX[0] - cmap.startX) * 104 + (lp.routeZ[0] - cmap.startZ)) ?: -999)),
            )
            return false
        }

        val length = walker.resultLength
        // TS packet order: start = route[len-1] (turn nearest the source;
        // for a straight route this is the clicked tile itself), then
        // route[len-2] down to route[len-bufferSize]
        val bufferSize = minOf(length, 25)
        var idx = length - 1
        val startX = walker.resultX[idx]
        val startZ = walker.resultZ[idx]

        if (packet == ClientProt.MOVE_GAMECLICK) {
            // TS `sendMoveClick` (6110): the red destination flag rides on
            // route[0] (the goal tile after approach adjustment); OPCLICK
            // interactions never touch it.
            ents.minimapFlagX = walker.resultX[0]
            ents.minimapFlagZ = walker.resultZ[0]
        }

        android.util.Log.i(
            "LC377DBG",
            "moveClick start=${walker.resultX[length - 1]},${walker.resultZ[length - 1]} " +
                "abs=${walker.resultX[length - 1] + ents.baseX},${walker.resultZ[length - 1] + ents.baseZ} " +
                "base=${ents.baseX},${ents.baseZ} n=$bufferSize",
        )
        val out = login.beginOut(packet)
        out.p1(bufferSize + bufferSize + 3)
        if (session?.legacy == true) {
            // 289 fork MoveClickDecoder: ctrl byte FIRST, then plain x, z;
            // waypoints plain signed dx, dz
            out.p1(0) // ctrl-hold modifier
            out.p2(startX + ents.baseX)
            out.p2(startZ + ents.baseZ)
            var i = 1
            while (i < bufferSize) {
                idx--
                out.p1(walker.resultX[idx] - startX)
                out.p1(walker.resultZ[idx] - startZ)
                i++
            }
            login.flushOut()
            return true
        }
        out.p2_alt3(startX + ents.baseX)
        out.p1(0) // ctrl-hold modifier (phase 5 input)
        out.p2_alt3(startZ + ents.baseZ)
        var i = 1
        while (i < bufferSize) {
            idx--
            out.p1(walker.resultX[idx] - startX)
            out.p1_alt3(walker.resultZ[idx] - startZ)
            i++
        }
        login.flushOut()
        return true
    }

    /**
     * Advance one loop tick: pump a message if one is buffered, and reload
     * when the centre zone changed (`REBUILD_NORMAL`).
     */
    suspend fun tick(): Boolean {
        val game = session ?: return false
        // drain to catch REBUILD_NORMAL promptly (the server queues many
        // messages per tick; TS reads until the socket empties)
        var pumped = 0
        while (pumped < 500 && game.pumpNowait()) pumped++
        if (pumped == 0) return false
        if ((zoneX != 0 || zoneZ != 0) && (zoneX != centreZoneX || zoneZ != centreZoneZ)) {
            loadWorld()
            return true
        }
        return false
    }

    /** Single frame without the movement tick (tests / static previews). */
    fun renderFrame(): IntArray? = cycleAndRender()

    /** Why [renderFrame] currently yields no frame (diagnostics; empty = ready). */
    fun renderDiag(): String = buildString {
        if (world == null) append("world ")
        if (groundh == null) append("ground ")
        if (entities == null) append("entities ")
        if (session == null) append("session ")
    }.trim()

    /** Set once by [close]; the stall watchdog retires itself when seen. */
    @Volatile var closed = false

    fun close() {
        // 377 has no client-side logout packet: closing the socket makes the
        // world flush the player (TS `logout()` does the same).
        closed = true
        session?.close()
        session = null
        entities = null
        world = null
        groundh = null
        mapl = null
        collision = null
        sceneJob?.cancel()
        sceneJob = null
        pendingScene = null
        fetchingZone = null
        sceneState = 0
        loginPrefetchDone = false
        lastBuild = null
        runCatching { od?.close() }
        od = null
        fetcher?.stop()
        fetcher = null
        closeAudio()
    }

    companion object {
        private const val EYE_HEIGHT = 50

        /** TS `followCamera` orbit lerp: snap past 500 units, else 1/16 step. */
        private fun followStep(current: Int, target: Int): Int {
            if (current - target < -500 || current - target > 500) {
                return target
            }
            return if (current != target) current + ((target - current) / 16) else current
        }
    }
}
