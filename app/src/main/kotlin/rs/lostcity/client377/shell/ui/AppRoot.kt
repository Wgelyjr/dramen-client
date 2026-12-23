package rs.lostcity.client377.shell.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import rs.lostcity.client377.game.cache.CacheStore
import rs.lostcity.client377.game.constants.ClientProt
import rs.lostcity.client377.game.net.GameSession
import rs.lostcity.client377.game.net.LoginResult
import rs.lostcity.client377.game.net.LoginSession
import rs.lostcity.client377.game.graphics.TitlePreview
import rs.lostcity.client377.shell.MainActivity
import rs.lostcity.client377.shell.BuildConfig
import rs.lostcity.client377.shell.data.MinimapSide
import rs.lostcity.client377.shell.data.RightClickMode
import rs.lostcity.client377.shell.data.SettingsRepository
import rs.lostcity.client377.shell.fold.HingeAxis
import rs.lostcity.client377.shell.fold.LayoutProfile
import rs.lostcity.client377.shell.fold.ProfileLogic
import rs.lostcity.client377.shell.fold.foldStateFlow
import rs.lostcity.client377.shell.fold.FoldState
import rs.lostcity.client377.shell.game.EngineStatus
import rs.lostcity.client377.shell.game.GameEngine
import rs.lostcity.client377.shell.game.InputStats
import rs.lostcity.client377.shell.net.WorldProbe

/**
 * Shell root (plan §6): first-run server entry → home (status/settings) →
 * game view. Size-class classification runs here and feeds the engine; the
 * actual per-profile interface layouts arrive with the phase-5 port.
 */
/**
 * Shell root entry. v1.2.0: the interface-scale option was removed — the
 * whole UI renders at native size (the slider taught us 2003 chrome wants
 * exactly one scale).
 */
@Composable
fun AppRoot(activity: MainActivity, settings: SettingsRepository, engine: GameEngine) {
    AppRootInner(activity, settings, engine)
}

@Composable
private fun AppRootInner(
    activity: MainActivity,
    settings: SettingsRepository,
    engine: GameEngine,
) {
    val scope = rememberCoroutineScope()

    val server by settings.server.collectAsStateWithLifecycle(initialValue = null)
    val remembered by settings.rememberedAccount.collectAsStateWithLifecycle(initialValue = null)
    // v1.1.0: the keystore-sealed password arrives after one decrypt; the
    // login form pre-fills as soon as it lands.
    var rememberedPass by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { rememberedPass = settings.loadLogin()?.password }
    val keepAwake by settings.keepAwake.collectAsStateWithLifecycle(initialValue = true)
    val rightClickMode by settings.rightClickMode.collectAsStateWithLifecycle(initialValue = RightClickMode.LONG_PRESS)
    val showFps by settings.showFps.collectAsStateWithLifecycle(initialValue = false)
    val hideRoofs by settings.hideRoofs.collectAsStateWithLifecycle(initialValue = false)
    val keepConnected by settings.keepConnected.collectAsStateWithLifecycle(initialValue = true)
    val debugTools by settings.debugTools.collectAsStateWithLifecycle(initialValue = false)
    val classicLogin by settings.classicLogin.collectAsStateWithLifecycle(initialValue = false)
    val notchDodge by settings.notchDodge.collectAsStateWithLifecycle(initialValue = true)
    val minimapSide by settings.minimapSide.collectAsStateWithLifecycle(initialValue = MinimapSide.RIGHT)
    val foldState by foldStateFlow(activity).collectAsStateWithLifecycle(initialValue = FoldState())
    val rootView = LocalView.current

    val engineStatus by engine.status.collectAsStateWithLifecycle(EngineStatus.DISCONNECTED)
    LaunchedEffect(keepAwake, engineStatus) {
        engine.keepAwake = keepAwake
        // Zone loads can outlast the screen timeout: never sleep while a
        // world session is live, even if the user setting is off.
        if (keepAwake || engineStatus != EngineStatus.DISCONNECTED) {
            activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    LaunchedEffect(rightClickMode) { engine.rightClickMode = rightClickMode }
    LaunchedEffect(showFps) { engine.showFps = showFps }
    LaunchedEffect(hideRoofs) { engine.hideRoofs = hideRoofs }
    LaunchedEffect(keepConnected) { engine.keepConnected = keepConnected }
    LaunchedEffect(debugTools) { engine.showDebugOverlay = debugTools }
    LaunchedEffect(notchDodge) { engine.notchDodge = notchDodge }
    LaunchedEffect(minimapSide) { engine.minimapSide = minimapSide }
    LaunchedEffect(foldState) {
        engine.posture.value = foldState.posture
        engine.hingeRect = foldState.hingeBounds
        // Keep system gesture handling off the crease when folded (plan §5.3).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            rootView.systemGestureExclusionRects = listOfNotNull(foldState.hingeBounds)
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(LostBackground),
    ) {
        val widthDp = maxWidth.value
        val heightDp = maxHeight.value
        val profile = remember(widthDp, heightDp, foldState.posture) {
            ProfileLogic.compute(widthDp, heightDp, foldState.posture)
        }
        LaunchedEffect(profile) { engine.profile.value = profile }

        var inGame by rememberSaveable { mutableStateOf(false) }
        var editingServer by rememberSaveable { mutableStateOf(false) }
        val srv = server

        // v1.2.0: a failure releases the half-dead session wherever it
        // happens — mid-game it falls back to the title, from the form it
        // stays put so the reason (engine.lastLoginFailure) reads on-screen.
        LaunchedEffect(engineStatus, inGame) {
            if (engineStatus == EngineStatus.FAILED) {
                engine.stopWorld()
                inGame = false
            }
        }

        // v1.2.0: GameScreen only takes over once the world is actually up —
        // while CONNECTING the form itself shows step + cancel.
        LaunchedEffect(engineStatus, editingServer) {
            if (!inGame && !editingServer && engineStatus == EngineStatus.CONNECTED) {
                inGame = true
            }
        }

        // Pre-warm the world connection while the title is up (jag checksums
        // + OkHttp cold start), so the Play tap logs in on a warm path. With
        // the classic screen on, also prefetch its `title` jag (v1.2.0).
        LaunchedEffect(srv, editingServer, inGame, classicLogin) {
            if (!srv.isNullOrBlank() && !editingServer && !inGame) {
                engine.warmUp(srv, classicLogin, activity.cacheDir)
            }
        }

        // Classic title screen art (prefetched above); the modern form keeps
        // showing until the backdrop lands, then the flip is instant.
        val classicBackdrop by engine.classicTitle.collectAsStateWithLifecycle(initialValue = null)
        val classicButton by engine.classicTitleButton.collectAsStateWithLifecycle(initialValue = null)
        val classicJag by engine.classicTitleJag.collectAsStateWithLifecycle(initialValue = null)

        when {
            srv.isNullOrBlank() || editingServer -> FirstRunScreen(
                initial = srv.orEmpty(),
                onSave = {
                    settings.setServer(it)
                    editingServer = false
                },
                canCancel = !srv.isNullOrBlank(),
                onCancel = { editingServer = false },
            )

            inGame -> GameScreen(activity = activity, engine = engine, profile = profile, showDebug = debugTools, onExit = {
                engine.stopWorld()
                engine.disconnect()
                inGame = false
            })

            classicLogin && classicBackdrop != null -> ClassicTitleScreen(
                backdrop = requireNotNull(classicBackdrop),
                buttonSprite = classicButton,
                titleJag = classicJag,
                server = srv,
                rememberedAccount = remembered,
                rememberedPassword = rememberedPass,
                engine = engine,
                onPlay = { user, pass, remember ->
                    settings.setAccount(user, remember)
                    if (remember) settings.saveLogin(user, pass)
                    engine.startWorld(srv, user, pass, activity.cacheDir)
                },
                onCancelLogin = { engine.stopWorld() },
                onUseModern = { settings.setClassicLogin(false) },
            )

            else -> HomeScreen(
                server = srv,
                rememberedAccount = remembered,
                rememberedPassword = rememberedPass,
                profile = profile,
                foldState = foldState,
                engine = engine,
                keepAwake = keepAwake,
                rightClickMode = rightClickMode,
                showFps = showFps,
                hideRoofs = hideRoofs,
                keepConnected = keepConnected,
                showDebug = debugTools,
                classicLogin = classicLogin,
                notchDodge = notchDodge,
                minimapSide = minimapSide,
                classicReady = classicBackdrop != null,
                onPlay = { user, pass, remember ->
                    settings.setAccount(user, remember)
                    if (remember) settings.saveLogin(user, pass)
                    engine.startWorld(srv, user, pass, activity.cacheDir)
                },
                onCancelLogin = { engine.stopWorld() },
                onProbe = { engine.probeWorld(srv) },
                onEditServer = { editingServer = true },
                onSetKeepAwake = { v -> settings.setKeepAwake(v) },
                onSetRightClick = { m -> settings.setRightClickMode(m) },
                onSetShowFps = { v -> settings.setShowFps(v) },
                onSetHideRoofs = { v -> settings.setHideRoofs(v) },
                onSetKeepConnected = { v -> settings.setKeepConnected(v) },
                onSetDebug = { v -> settings.setDebugTools(v) },
                onSetClassicLogin = { v -> settings.setClassicLogin(v) },
                onSetNotchDodge = { v -> settings.setNotchDodge(v) },
                onSetMinimapSide = { v -> settings.setMinimapSide(v) },
            )
        }
    }
}

@Composable
private fun FirstRunScreen(initial: String, onSave: (String) -> Unit, canCancel: Boolean, onCancel: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    val host = WorldProbe.normalizeServer(text).first

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "DRAMEN",
            color = LostGreen,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 26.sp,
        )
        Text(
            "native android client",
            color = LostTextDim,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            modifier = Modifier.padding(bottom = 28.dp),
        )
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("World address") },
            placeholder = { Text("192.168.1.20:${WorldProbe.DEFAULT_PORT}") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "LAN host defaults to port ${WorldProbe.DEFAULT_PORT} (ws); a public domain defaults to 443 (wss). Or type a full wss://host.",
            color = LostTextDim,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 6.dp, bottom = 18.dp),
        )
        Button(
            onClick = { onSave(text) },
            enabled = host.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Continue")
        }
        if (canCancel) {
            TextButton(onClick = onCancel) { Text("Back") }
        }
    }
}

@Composable
private fun HomeScreen(
    server: String,
    rememberedAccount: String?,
    rememberedPassword: String?,
    profile: LayoutProfile,
    foldState: FoldState,
    engine: GameEngine,
    keepAwake: Boolean,
    rightClickMode: RightClickMode,
    showFps: Boolean,
    hideRoofs: Boolean,
    keepConnected: Boolean,
    showDebug: Boolean,
    classicLogin: Boolean,
    notchDodge: Boolean,
    minimapSide: MinimapSide,
    classicReady: Boolean,
    onPlay: (username: String, password: String, remember: Boolean) -> Unit,
    onCancelLogin: () -> Unit,
    onProbe: () -> Unit,
    onEditServer: () -> Unit,
    onSetKeepAwake: (Boolean) -> Unit,
    onSetRightClick: (RightClickMode) -> Unit,
    onSetShowFps: (Boolean) -> Unit,
    onSetHideRoofs: (Boolean) -> Unit,
    onSetKeepConnected: (Boolean) -> Unit,
    onSetDebug: (Boolean) -> Unit,
    onSetClassicLogin: (Boolean) -> Unit,
    onSetNotchDodge: (Boolean) -> Unit,
    onSetMinimapSide: (MinimapSide) -> Unit,
) {
    val status by engine.status.collectAsStateWithLifecycle(EngineStatus.DISCONNECTED)
    val probe by engine.probe.collectAsStateWithLifecycle(null)
    // v1.2.0: the failure reason and the in-progress step now live ON the
    // form (they used to be debug-canvas-only — a wrong password was a
    // silent bounce back to the title).
    val loginStep by engine.loginStep.collectAsStateWithLifecycle(null)
    val loginFailure by engine.lastLoginFailure.collectAsStateWithLifecycle(null)

    var username by rememberSaveable { mutableStateOf(rememberedAccount.orEmpty()) }
    var password by rememberSaveable { mutableStateOf("") }
    var remember by rememberSaveable { mutableStateOf(!rememberedAccount.isNullOrBlank()) }
    var signInError by rememberSaveable { mutableStateOf<String?>(null) }
    var showPass by rememberSaveable { mutableStateOf(false) }
    val passField = remember { FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    // Keystore decrypt finishes after first frame; fill the field once.
    LaunchedEffect(rememberedPassword) {
        if (!rememberedPassword.isNullOrEmpty() && password.isEmpty()) password = rememberedPassword
    }

    fun clearErrors() {
        if (signInError != null) signInError = null
        engine.clearLoginFailure()
    }

    fun submit() {
        val u = username.trim()
        signInError = validateLogin(u, password)
        if (signInError == null) {
            keyboard?.hide()
            onPlay(u, password, remember)
        }
    }

    val openUrl = rememberOpenUrl()
    val connecting = status == EngineStatus.CONNECTING
    // v1.2.0: open-fold / landscape get the two-column form (plan §3) — the
    // profile was already computed here and previously ignored.
    val twoCol = profile == LayoutProfile.FOLD_EXPANDED || profile == LayoutProfile.PHONE_LANDSCAPE

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "DRAMEN",
                color = LostGreen,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 22.sp,
            )
            Box(Modifier.weight(1f))
            Text("v${BuildConfig.VERSION_NAME}", color = LostTextDim, fontSize = 12.sp)
            // v1.2.0 corner affordance: flip over to the classic title login.
            TextButton(onClick = { onSetClassicLogin(true) }, enabled = classicReady) {
                Text(
                    if (classicReady) "classic" else "classic (art loading…)",
                    color = LostTextDim,
                    fontSize = 12.sp,
                )
            }
        }

        val formCol: @Composable ColumnScope.() -> Unit = {
            ServerCard(server, status, probe, showDebug, profile, foldState, onProbe, onEditServer)
            SignInCard(
                username = username,
                password = password,
                remember = remember,
                showPass = showPass,
                connecting = connecting,
                loginStep = loginStep,
                error = signInError ?: loginFailure,
                serverHost = WorldProbe.authority(server),
                passField = passField,
                onUsername = { username = it; clearErrors() },
                onPassword = { password = it; clearErrors() },
                onRemember = { remember = it },
                onTogglePass = { showPass = !showPass },
                onSubmit = { submit() },
                onCancelLogin = onCancelLogin,
                onCreateAccount = { openUrl(WorldProbe.httpBase(server)) },
            )
            if (showDebug) {
                CacheCard(server = server, engine = engine)
                LoginSessionCard(server = server)
                MapBuildCard(server = server)
                TitlePreviewCard(engine = engine)
            }
        }
        val sideCol: @Composable ColumnScope.() -> Unit = {
            DisplayCard(
                classicLogin,
                notchDodge,
                minimapSide,
                classicReady,
                onSetClassicLogin,
                onSetNotchDodge,
                onSetMinimapSide,
            )
            ControlsCard(
                keepAwake,
                rightClickMode,
                showFps,
                hideRoofs,
                keepConnected,
                showDebug,
                onSetKeepAwake,
                onSetRightClick,
                onSetShowFps,
                onSetHideRoofs,
                onSetKeepConnected,
                onSetDebug,
            )
        }

        if (twoCol) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    content = formCol,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    content = sideCol,
                )
            }
        } else {
            formCol()
            sideCol()
        }
    }
}

/** Server + world status card (with the debug probe strip) — v1.2.0 extract. */
@Composable
private fun ServerCard(
    server: String,
    status: EngineStatus,
    probe: rs.lostcity.client377.shell.net.ProbeResult?,
    showDebug: Boolean,
    profile: LayoutProfile,
    foldState: FoldState,
    onProbe: () -> Unit,
    onEditServer: () -> Unit,
) {
    ShellCard {
        InfoRow("server", server) {
            TextButton(onClick = onEditServer) { Text("change", fontSize = 13.sp) }
        }
        InfoRow("world", status.name.lowercase(), statusColor(status))
        if (showDebug) {
            InfoRow("layout profile", profile.name)
            InfoRow("device posture", postureText(foldState.posture.hinge, foldState.posture.halfOpen))
            TextButton(onClick = onProbe) {
                Text(
                    when {
                        probe?.pending == true -> "probing..."
                        probe == null -> "probe world"
                        probe?.error != null -> "probe: ${probe?.error}"
                        else -> "probe: http=${probe?.httpOk} ws=${probe?.wsOk} ${probe?.latencyMs}ms"
                    },
                    color = LostGreen,
                    fontSize = 13.sp,
                )
            }
            if (probe?.pending == true) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    color = LostGreen,
                    trackColor = LostSurfaceVariant,
                )
            }
        }
    }
}

/**
 * The sign-in card (v1.2.0): keyboard Done submits, the password eye
 * toggles, failures read in red under Play, and while connecting the card
 * itself carries the step + a Cancel (previously a silent flip to a black
 * game frame).
 */
@Composable
private fun SignInCard(
    username: String,
    password: String,
    remember: Boolean,
    showPass: Boolean,
    connecting: Boolean,
    loginStep: String?,
    error: String?,
    serverHost: String,
    passField: FocusRequester,
    onUsername: (String) -> Unit,
    onPassword: (String) -> Unit,
    onRemember: (Boolean) -> Unit,
    onTogglePass: () -> Unit,
    onSubmit: () -> Unit,
    onCancelLogin: () -> Unit,
    onCreateAccount: () -> Unit,
) {
    ShellCard {
        Text(
            "sign in to a 2003 server",
            color = LostGreen,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
        )
        Text(
            "Dramen speaks the old-school login protocol; accounts are created on the fly. " +
                "Blank username + password = the dev account (empty credentials).",
            color = LostTextDim,
            fontSize = 12.sp,
        )
        OutlinedTextField(
            value = username,
            onValueChange = onUsername,
            label = { Text("username (account name)") },
            singleLine = true,
            enabled = !connecting,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = password,
            onValueChange = onPassword,
            label = { Text("password") },
            singleLine = true,
            enabled = !connecting,
            visualTransformation = if (showPass) {
                androidx.compose.ui.text.input.VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            // v1.2.0: the keyboard's Done actually logs in (was a dead end).
            keyboardActions = KeyboardActions(onDone = { onSubmit() }),
            trailingIcon = {
                TextButton(onClick = onTogglePass) {
                    Text(if (showPass) "hide" else "show", color = LostTextDim, fontSize = 12.sp)
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(passField),
        )
        SwitchRow(
            "remember",
            "saves the login, sealed with the Android Keystore (one tap next visit)",
            remember,
        ) { onRemember(it) }
        Button(
            onClick = onSubmit,
            enabled = !connecting,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (username.isBlank()) "Play (dev account)" else "Play")
        }
        error?.let { Text(it, color = LostRed, fontSize = 12.sp) }
        if (connecting) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                color = LostGreen,
                trackColor = LostSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    loginStep ?: "connecting…",
                    color = LostTextDim,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onCancelLogin) {
                    Text("Cancel", color = LostRed, fontSize = 13.sp)
                }
            }
        }
        // v1.2.0: the TS client's create-account page, mobile-accurate —
        // accounts are born on the server's web page.
        TextButton(onClick = onCreateAccount) {
            Text("new account — create one on $serverHost", color = LostGreen, fontSize = 12.sp)
        }
    }
}

/** Display settings (v1.2.0): classic login, notch dodge, minimap side. */
@Composable
private fun DisplayCard(
    classicLogin: Boolean,
    notchDodge: Boolean,
    minimapSide: MinimapSide,
    classicReady: Boolean,
    onSetClassicLogin: (Boolean) -> Unit,
    onSetNotchDodge: (Boolean) -> Unit,
    onSetMinimapSide: (MinimapSide) -> Unit,
) {
    ShellCard {
        Text(
            "display",
            color = LostGreen,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
        )
        SwitchRow(
            "Classic login screen",
            if (classicReady) {
                "TS-client title login (title art cached)"
            } else {
                "title art is downloading — the modern form stays until it lands"
            },
            classicLogin,
        ) { onSetClassicLogin(it) }
        SwitchRow(
            "Dodge camera notch",
            "keep the minimap, rails and menus clear of the cutout, bars and screen corners",
            notchDodge,
            onSetNotchDodge,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Minimap side", fontSize = 14.sp)
                Text("which corner the floating minimap hugs", color = LostTextDim, fontSize = 11.sp)
            }
            MinimapSide.entries.forEach { side ->
                if (side == minimapSide) {
                    Button(
                        onClick = { onSetMinimapSide(side) },
                        modifier = Modifier.padding(start = 6.dp),
                    ) {
                        Text(side.name.lowercase(), fontSize = 13.sp)
                    }
                } else {
                    OutlinedButton(
                        onClick = { onSetMinimapSide(side) },
                        modifier = Modifier.padding(start = 6.dp),
                    ) {
                        Text(side.name.lowercase(), color = LostTextDim, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

/** Gesture/session settings — v1.2.0: the interface-scale slider was removed. */
@Composable
private fun ControlsCard(
    keepAwake: Boolean,
    rightClickMode: RightClickMode,
    showFps: Boolean,
    hideRoofs: Boolean,
    keepConnected: Boolean,
    showDebug: Boolean,
    onSetKeepAwake: (Boolean) -> Unit,
    onSetRightClick: (RightClickMode) -> Unit,
    onSetShowFps: (Boolean) -> Unit,
    onSetHideRoofs: (Boolean) -> Unit,
    onSetKeepConnected: (Boolean) -> Unit,
    onSetDebug: (Boolean) -> Unit,
) {
    ShellCard {
        Text(
            "controls & session",
            color = LostGreen,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
        )
        SwitchRow(
            "Right click: long press",
            "450ms hold on the game frame",
            rightClickMode == RightClickMode.LONG_PRESS,
        ) { onSetRightClick(RightClickMode.LONG_PRESS) }
        SwitchRow(
            "Right click: two-finger tap",
            "tap with two fingers together",
            rightClickMode == RightClickMode.TWO_FINGER,
        ) { onSetRightClick(RightClickMode.TWO_FINGER) }
        SwitchRow("Keep screen awake", "while connected to a world", keepAwake, onSetKeepAwake)
        SwitchRow("Show fps", "in the game frame overlay", showFps, onSetShowFps)
        SwitchRow("Hide roofs", "clip roofs above your level", hideRoofs, onSetHideRoofs)
        SwitchRow(
            "Stay connected in background",
            "keeps the world alive when the app is hidden; shows a notification",
            keepConnected,
            onSetKeepConnected,
        )
        SwitchRow(
            "Debug tools",
            "world probe, bring-up check cards and input counters",
            showDebug,
            onSetDebug,
        )
        val ctx = androidx.compose.ui.platform.LocalContext.current
        var exportMsg by remember { mutableStateOf<String?>(null) }
        TextButtonRow(
            "Export game logs",
            exportMsg ?: "save this session's log + logcat to Downloads",
        ) {
            Thread {
                val msg = rs.lostcity.client377.shell.GameLog.export(ctx)
                exportMsg = msg
            }.start()
        }
    }
}

/** Launch the browser at the server page (account creation); no-op w/o browser. */
@Composable
internal fun rememberOpenUrl(): (String) -> Unit {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    return remember {
        { url ->
            try {
                ctx.startActivity(
                    android.content.Intent(
                        android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse(url),
                    ),
                )
            } catch (_: Exception) {
                // no browser on this device — nothing else to do
            }
        }
    }
}

@Composable
private fun TextButtonRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = LostText, fontFamily = FontFamily.Monospace, fontSize = 14.sp)
            Text(subtitle, color = LostTextDim, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
        }
        Text(
            "SAVE",
            modifier = Modifier.padding(start = 12.dp),
            color = LostGreen,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
        )
    }
}

@Composable
private fun GameScreen(
    activity: MainActivity,
    engine: GameEngine,
    profile: LayoutProfile,
    showDebug: Boolean,
    onExit: () -> Unit,
) {
    val status by engine.status.collectAsStateWithLifecycle(EngineStatus.DISCONNECTED)
    val stats by engine.stats.collectAsStateWithLifecycle(InputStats())
    var chatOpen by rememberSaveable { mutableStateOf(false) }
    // MIN-12: shared by the rail LOGOUT button and the BACK gesture below.
    var logoutConfirm by rememberSaveable { mutableStateOf(false) }

    DisposableEffect(Unit) {
        val window = activity.window
        if (engine.keepAwake) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            engine.detachSurface()
        }
    }
    // MIN-12 (quest run): BACK used to end the session silently. It now pops
    // an open world popup first (same as a click-away) and otherwise asks —
    // an accidental BACK in a pocket should not log the player out.
    BackHandler(onBack = {
        if (engine.worldMenu.isNotEmpty()) {
            engine.closeWorldMenu()
        } else {
            logoutConfirm = true
        }
    })

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // v0.28.12: full-bleed game surface. The root no longer applies
        // `safeDrawingPadding` to the game view, so the world fills the whole
        // viewport (edge-to-edge behind the system bars); the render thread
        // places the world flush-top at full width and docks the leftover.
        // Only the HUD overlays below inset themselves.
        AndroidView(
            factory = { ctx -> GameSurfaceView(ctx, engine) },
            modifier = Modifier.fillMaxSize(),
        )

        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .safeDrawingPadding()
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // The always-on "connected" chip covered the minimap; debug mode
            // keeps it for diagnosing drops (user: remove it).
            if (showDebug) {
                Chip(status.name.lowercase(), statusColor(status))
                Chip(profile.name, LostTextDim)
            }
        }

        if (showDebug) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .safeDrawingPadding()
                    .padding(10.dp),
            ) {
                Chip("tap ${stats.taps}  press ${stats.presses}  drag ${stats.drags}  pinch ${stats.pinches}", LostTextDim)
            }
        }

        // The rail's chat tab (slot 13) and logout tab (slot 10) replaced the
        // old floating chat/disconnect buttons; the engine counts taps here.
        val chatTap by engine.chatTap.collectAsStateWithLifecycle(0)
        LaunchedEffect(chatTap) { if (chatTap > 0) chatOpen = true }
        val logoutTap by engine.logoutTap.collectAsStateWithLifecycle(0)
        LaunchedEffect(logoutTap) { if (logoutTap > 0) logoutConfirm = true }
        if (chatOpen) {
            var draft by rememberSaveable { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { chatOpen = false },
                title = { Text("Say", color = LostGreen) },
                text = {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        placeholder = { Text("chat to the world…") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                engine.sendChat(draft)
                                draft = ""
                                chatOpen = false
                            },
                        ),
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            engine.sendChat(draft)
                            draft = ""
                            chatOpen = false
                        },
                    ) { Text("Send", color = LostGreen) }
                },
                dismissButton = {
                    TextButton(onClick = { chatOpen = false }) { Text("Cancel", color = LostTextDim) }
                },
                containerColor = Color(0xF20A120A),
            )
        }
        if (logoutConfirm) {
            AlertDialog(
                onDismissRequest = { logoutConfirm = false },
                title = { Text("Log out?", color = LostGreen) },
                text = { Text("You will return to the title screen.", color = LostTextDim) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            logoutConfirm = false
                            onExit()
                        },
                    ) { Text("Log out", color = LostRed) }
                },
                dismissButton = {
                    TextButton(onClick = { logoutConfirm = false }) { Text("Stay", color = LostTextDim) }
                },
                containerColor = Color(0xF20A120A),
            )
        }
    }
}

@Composable
private fun ShellCard(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = LostSurface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            content = content,
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String, valueColor: Color? = null, trailing: (@Composable () -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("$label:", color = LostTextDim, fontSize = 14.sp, modifier = Modifier.padding(end = 8.dp))
        Text(
            value,
            color = valueColor ?: LostText,
            fontSize = 14.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke()
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp)
            Text(subtitle, color = LostTextDim, fontSize = 11.sp)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, colors = androidx.compose.material3.SwitchDefaults.colors(checkedThumbColor = LostGreen))
    }
}

@Composable
private fun Chip(text: String, color: Color) {
    Box(
        modifier = Modifier
            .background(LostSurfaceVariant, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(text, color = color, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
    }
}

@Composable
private fun LoginSessionCard(server: String) {
    var username by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var status by remember { mutableStateOf("idle") }
    var messages by remember { mutableStateOf(listOf<String>()) }
    var messageCount by remember { mutableStateOf(0) }
    var zone by remember { mutableStateOf("-") }
    var energy by remember { mutableStateOf("-") }
    var stats by remember { mutableStateOf("-") }
    var history by remember { mutableStateOf(listOf<String>()) }
    var loggedIn by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val sessionHolder = remember { arrayOfNulls<LoginSession>(1) }
    var worker by remember { mutableStateOf<Job?>(null) }

    fun stopSession() {
        worker?.cancel()
        worker = null
        sessionHolder[0]?.close()
        sessionHolder[0] = null
        loggedIn = false
        zone = "-"
        energy = "-"
        stats = "-"
        history = emptyList()
        messages = emptyList()
        messageCount = 0
    }

    DisposableEffect(Unit) { onDispose { stopSession() } }

    ShellCard {
        Text(
            "world session (phase 3)",
            color = LostGreen,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
        )
        OutlinedTextField(
            value = username,
            onValueChange = { username = it },
            label = { Text("username") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("password") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !loggedIn && username.isNotBlank(),
                onClick = {
                    status = "logging in..."
                    worker = scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            try {
                                val authority = WorldProbe.authority(server)
                                val secure = WorldProbe.secure(server)
                                val checksums = LoginSession.fetchJagChecksum(authority, secure)
                                LoginSession.login(authority, username, password, checksums, secure = secure)
                            } catch (e: Exception) {
                                LoginResult.Failed(e.message ?: e.javaClass.simpleName)
                            }
                        }
                        when (result) {
                            is LoginResult.Success -> {
                                sessionHolder[0] = result.session
                                loggedIn = true
                                status = "online (mod ${result.staffmodlevel})"
                                withContext(Dispatchers.IO) {
                                    val game = GameSession(result.session)
                                    // keepalive loop (TS NO_TIMEOUT cadence)
                                    launch(Dispatchers.IO) {
                                        while (isActive && sessionHolder[0] === result.session) {
                                            try {
                                                result.session.beginOut(ClientProt.NO_TIMEOUT)
                                                result.session.flushOut()
                                            } catch (e: Exception) {
                                                break
                                            }
                                            delay(1_000)
                                        }
                                    }
                                    while (game.pump()) {
                                        if (sessionHolder[0] !== result.session) {
                                            break
                                        }
                                        val snap = game.snapshot
                                        messageCount = snap.messageCount
                                        zone = if (snap.zoneX != 0) "${snap.zoneX},${snap.zoneZ}" else "-"
                                        energy = if (snap.runEnergy >= 0) "${snap.runEnergy}%" else "-"
                                        stats = "${snap.statsReceived}/21 ${snap.statSummary(4)}"
                                        history = snap.topOpcodes(5)
                                        val last = snap.messages.lastOrNull()
                                        if (last != null) {
                                            messages = snap.messages.toList().reversed()
                                        }
                                    }
                                    status = "disconnected"
                                    withContext(Dispatchers.Main) { stopSession() }
                                }
                            }
                            is LoginResult.Rejected ->
                                status = "rejected (code ${result.responseCode}: ${LoginResult.describeCode(result.responseCode)})"
                            is LoginResult.Failed -> status = "failed: ${result.reason}"
                        }
                    }
                },
            ) { Text(if (loggedIn) "online" else "Log in") }
            OutlinedButton(onClick = { stopSession(); status = "idle" }) { Text("Disconnect") }
        }
        InfoRow("status", status, if (loggedIn) LostGreen else LostTextDim)
        InfoRow("zone", zone)
        InfoRow("run energy", energy)
        if (stats != "-") {
            InfoRow("skills", stats)
        }
        InfoRow("messages received", messageCount.toString())
        history.forEach { line ->
            Text(line, color = LostTextDim, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
        }
        messages.forEach { line ->
            Text(line, color = LostText, fontSize = 12.sp)
        }
    }
}

/**
 * v0.15 on-demand map build (plan §8 phase 3): fetches the config master +
 * `map_index`, pulls the centre zone's land/loc squares over the world WS
 * and runs the v0.14 [rs.lostcity.client377.game.client.ClientBuild] core,
 * reporting the build counters. Proves the map pipeline end-to-end on
 * device before scene rendering arrives.
 */
@Composable
private fun MapBuildCard(server: String) {
    var status by remember { mutableStateOf("idle") }
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<rs.lostcity.client377.game.client.LiveBuildResult?>(null) }
    var raster by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var scene by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    val scope = rememberCoroutineScope()

    ShellCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "map build (phase 3)",
                color = LostGreen,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                enabled = status != "building…",
                onClick = {
                    status = "building…"
                    result = null
                    error = null
                    raster = null
                    scene = null
                    scope.launch {
                        val built = withContext(Dispatchers.IO) {
                            try {
                                rs.lostcity.client377.game.client.LiveMapBuild.fetchAndBuild(
                                    OkHttpClient(),
                                    WorldProbe.httpBase(server),
                                    WorldProbe.wsUrl(server),
                                    386,
                                    388,
                                    rasterOut = { pixels ->
                                        raster = android.graphics.Bitmap.createBitmap(
                                            pixels,
                                            rs.lostcity.client377.game.dash3d.BuildArea.SIZE,
                                            rs.lostcity.client377.game.dash3d.BuildArea.SIZE,
                                            android.graphics.Bitmap.Config.ARGB_8888,
                                        )
                                    },
                                    sceneOut = { pixels ->
                                        scene = android.graphics.Bitmap.createBitmap(
                                            pixels,
                                            rs.lostcity.client377.game.client.ScenePreview.WIDTH,
                                            rs.lostcity.client377.game.client.ScenePreview.HEIGHT,
                                            android.graphics.Bitmap.Config.ARGB_8888,
                                        )
                                    },
                                )
                            } catch (e: Exception) {
                                error = e.message ?: e.javaClass.simpleName
                                null
                            }
                        }
                        if (built != null) {
                            result = built
                            status = "built"
                        } else {
                            status = "failed"
                        }
                    }
                },
            ) {
                Text(if (status == "building…") "building…" else "build 386,388", fontSize = 13.sp)
            }
        }
        InfoRow("status", status)
        result?.let { r ->
            InfoRow("squares", "${r.squares}")
            InfoRow("tiles", "${r.tiles}")
            InfoRow("sprites", "${r.sprites}")
            InfoRow("collision tiles", "${r.collisionTiles}")
            InfoRow("occluders", "${r.occluders}")
            InfoRow("models needed", "${r.modelsRequested}")
            InfoRow("models loaded", "${r.modelsLoaded}")
        }
        error?.let { Text("error: $it", color = LostRed, fontSize = 12.sp) }
        scene?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "perspective scene preview",
                modifier = Modifier.fillMaxWidth().height(200.dp),
                contentScale = ContentScale.Fit,
            )
            Text("3D scene preview (World.renderAll)", color = Color.Gray, fontSize = 11.sp)
        }
        raster?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "top-down build raster",
                modifier = Modifier.fillMaxWidth().height(240.dp),
                contentScale = ContentScale.Fit,
            )
            Text("top-down view of the built squares (debug)", color = Color.Gray, fontSize = 11.sp)
        }
    }
}

@Composable
private fun CacheCard(server: String, engine: GameEngine) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val cacheStatus by engine.cache.status.collectAsStateWithLifecycle()

    ShellCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "world cache (phase 1)",
                color = LostGreen,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = { engine.runCacheCheck(WorldProbe.httpBase(server), context.cacheDir) },
                enabled = cacheStatus.state != rs.lostcity.client377.game.cache.CachePipeline.State.RUNNING,
            ) {
                Text(
                    if (cacheStatus.state == rs.lostcity.client377.game.cache.CachePipeline.State.RUNNING) {
                        "running…"
                    } else {
                        "check"
                    },
                    fontSize = 13.sp,
                )
            }
        }
        cacheStatus.progress.takeLast(6).forEach { line ->
            Text(line, color = LostTextDim, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        }
        cacheStatus.summary?.let { s ->
            Text(
                "archives: " + s.archives.joinToString { "${it.first}=${it.second}" },
                color = LostText,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
            )
            s.sampleFiles.forEach { line ->
                Text(
                    line,
                    color = if (line.contains("crc ok")) LostGreen else LostAmber,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
            Text(
                "${s.storedFiles} files cached (${s.cacheDirBytes / 1024} KB) in ${s.elapsedMs} ms",
                color = LostTextDim,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
        cacheStatus.error?.let { Text("error: $it", color = LostRed, fontSize = 12.sp) }
    }
}

/**
 * Phase-2 renderer bring-up (plan §8): after a cache check has run, depacks
 * the `title` master jag (titlebox, logo, b12/q8 fonts, title.dat JPEG)
 * through the ported Pix2D pipeline and shows the composed frame.
 */
@Composable
private fun TitlePreviewCard(engine: GameEngine) {
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    ShellCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "title renderer (phase 2)",
                color = LostGreen,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = {
                    val store = engine.cache.lastStore
                    if (store == null) {
                        error = "run the cache check first"
                    } else {
                        error = null
                        busy = true
                        scope.launch {
                            try {
                                bitmap = withContext(Dispatchers.Default) { renderTitlePreview(store) }
                            } catch (t: Throwable) {
                                error = t.message ?: t.javaClass.simpleName
                            } finally {
                                busy = false
                            }
                        }
                    }
                },
                enabled = !busy,
            ) {
                Text(if (busy) "rendering…" else "render", fontSize = 13.sp)
            }
        }
        Text(
            "titlebox + logo + b12/q8 fonts depacked from the cache master jag through the ported Pix2D pipeline",
            color = LostTextDim,
            fontSize = 11.sp,
        )
        error?.let { Text("error: $it", color = LostRed, fontSize = 12.sp) }
        if (busy) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                color = LostGreen,
                trackColor = LostSurfaceVariant,
            )
        }
        bitmap?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "title preview",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private suspend fun renderTitlePreview(store: CacheStore): Bitmap {
    val jag = store.jagFile("title")
    var jp: IntArray? = null
    var jw = 0
    var jh = 0
    val jpeg = jag.read("title.dat")
    if (jpeg != null) {
        val src = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        if (src != null) {
            jw = src.width
            jh = src.height
            jp = IntArray(jw * jh).also { src.getPixels(it, 0, jw, 0, 0, jw, jh) }
            src.recycle()
        }
    }
    val out = TitlePreview.render(jag, jp, jw, jh)
    val argb = IntArray(out.size) { out[it] or 0xff000000.toInt() }
    return Bitmap.createBitmap(TitlePreview.WIDTH, TitlePreview.HEIGHT, Bitmap.Config.ARGB_8888).apply {
        setPixels(argb, 0, TitlePreview.WIDTH, 0, 0, TitlePreview.WIDTH, TitlePreview.HEIGHT)
    }
}

private fun statusColor(status: EngineStatus): Color = when (status) {
    EngineStatus.CONNECTED -> LostGreen
    EngineStatus.CONNECTING -> LostAmber
    EngineStatus.FAILED -> LostRed
    EngineStatus.DISCONNECTED -> LostTextDim
}

private fun postureText(hinge: HingeAxis, halfOpen: Boolean): String = when {
    hinge == HingeAxis.NONE -> "flat"
    halfOpen -> "half-open (${hinge.name.lowercase()} hinge)"
    else -> "folded (${hinge.name.lowercase()} hinge)"
}
