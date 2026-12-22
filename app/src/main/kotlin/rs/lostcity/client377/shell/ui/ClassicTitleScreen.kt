package rs.lostcity.client377.shell.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import rs.lostcity.client377.shell.game.EngineStatus
import rs.lostcity.client377.shell.game.GameEngine
import rs.lostcity.client377.shell.net.WorldProbe

/** TS loginbox yellow (`Colour.YELLOW` = 0xffff00). */
private val YellowText = Color(0xFFFFFF00)
private val LinkYellow = Color(0xFFFFFF60)
/** Fallback button plate when the cache's `titlebutton` sprite is missing. */
private val ClassicButtonBg = Color(0xE616324E)
private val ClassicButtonEdge = Color(0xFFB5B5B5)

/**
 * v1.2.0 classic login — the TS-client title screen sign-in
 * (webclient289 `Client.titleScreenDraw`): the real 765×503 title composite
 * (title.dat + titlebox + logo, Pix2D-rendered engine-side) with the ported
 * `loginscreen` state machine overlaid — Welcome + New User/Existing User →
 * Username/Password + Login/Cancel, the create-account page, and the yellow
 * message rows (v1.2.0 additions: failures read red there, and the
 * connecting state replaces the buttons with the live step + cancel).
 *
 * Layout rule: every overlay coordinate is the TS frame coordinate — the
 * login panel sits at frame (202,171)+360×200 exactly where the client blits
 * `title4` — so the screens read like the web client on any viewport. The
 * system IME drives input (no custom key renderer — mobile-first).
 */
@Composable
fun ClassicTitleScreen(
    backdrop: Bitmap,
    buttonSprite: Bitmap?,
    server: String,
    rememberedAccount: String?,
    rememberedPassword: String?,
    engine: GameEngine,
    onPlay: (username: String, password: String, remember: Boolean) -> Unit,
    onCancelLogin: () -> Unit,
    onUseModern: () -> Unit,
) {
    val status by engine.status.collectAsStateWithLifecycle(EngineStatus.DISCONNECTED)
    val loginStep by engine.loginStep.collectAsStateWithLifecycle(null)
    val loginFailure by engine.lastLoginFailure.collectAsStateWithLifecycle(null)

    // A remembered account goes straight to the form (the classic client
    // always starts at Welcome; this matches the modern pre-fill behavior).
    var screen by rememberSaveable {
        mutableStateOf(if (rememberedAccount.isNullOrBlank()) ClassicLoginLogic.WELCOME else ClassicLoginLogic.LOGIN)
    }
    var username by rememberSaveable { mutableStateOf(rememberedAccount.orEmpty()) }
    var password by rememberSaveable { mutableStateOf("") }
    var remember by rememberSaveable { mutableStateOf(!rememberedAccount.isNullOrBlank()) }
    var signInError by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(rememberedPassword) {
        if (!rememberedPassword.isNullOrEmpty() && password.isEmpty()) password = rememberedPassword
    }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val openUrl = rememberOpenUrl()

    val connecting = status == EngineStatus.CONNECTING
    val error = signInError ?: loginFailure

    fun submit() {
        val u = username.trim()
        signInError = validateLogin(u, password)
        if (signInError == null) {
            keyboard?.hide()
            onPlay(u, password, remember)
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        // Largest 765:503 box that fits the viewport; s = Dp per frame px.
        val ratio = 765f / 503f
        val boxW: Dp
        val boxH: Dp
        if (maxWidth / maxHeight > ratio) {
            boxH = maxHeight
            boxW = maxHeight * ratio
        } else {
            boxW = maxWidth
            boxH = maxWidth / ratio
        }
        val s = boxW / 765f
        val fs = (12f * boxW.value / 765f).sp

        Box(modifier = Modifier.width(boxW).height(boxH)) {
            Image(
                bitmap = backdrop.asImageBitmap(),
                contentDescription = "title screen",
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.matchParentSize(),
            )

            // ---- frame-coordinate helpers (TS titleScreenDraw geometry) --
            @Composable
            fun center(yPx: Float, text: String, color: Color, widthPx: Float = 356f) {
                Text(
                    text,
                    color = color,
                    fontSize = fs,
                    fontFamily = FontFamily.Monospace,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .offset(x = s * (382f - widthPx / 2f), y = s * yPx)
                        .width(s * widthPx),
                )
            }

            @Composable
            fun button(cxPx: Float, cyPx: Float, label: String, onClick: () -> Unit) {
                val bw = buttonSprite?.width ?: 146
                val bh = buttonSprite?.height ?: 40
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .offset(x = s * (cxPx - bw / 2f), y = s * (cyPx - bh / 2f))
                        .width(s * bw)
                        .height(s * bh)
                        .clickable(enabled = !connecting, onClick = onClick),
                    contentAlignment = Alignment.Center,
                ) {
                    if (buttonSprite != null) {
                        Image(
                            bitmap = buttonSprite.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.matchParentSize(),
                        )
                    } else {
                        Box(
                            Modifier
                                .matchParentSize()
                                .background(ClassicButtonBg)
                                .padding(1.5.dp)
                                .background(ClassicButtonEdge)
                                .padding(1.dp)
                                .background(ClassicButtonBg),
                        )
                    }
                    Text(
                        label,
                        color = Color.White,
                        fontSize = fs,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }

            @Composable
            fun field(
                label: String,
                value: String,
                masked: Boolean,
                frameY: Float,
                onValueChange: (String) -> Unit,
                onSubmit: (() -> Unit)? = null,
            ) {
                val rowY = s * frameY
                val labelW = s * 90f
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .offset(x = s * 250f, y = rowY)
                        .width(s * 280f),
                ) {
                    Text(
                        label,
                        color = Color.White,
                        fontSize = fs,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(0.dp),
                    )
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        enabled = !connecting,
                        singleLine = true,
                        visualTransformation = if (masked) {
                            PasswordVisualTransformation()
                        } else {
                            VisualTransformation.None
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (masked) KeyboardType.Password else KeyboardType.Text,
                            imeAction = if (onSubmit != null) ImeAction.Done else ImeAction.Next,
                        ),
                        keyboardActions = KeyboardActions(onDone = { onSubmit?.invoke() }),
                        cursorBrush = SolidColor(YellowText),
                        textStyle = TextStyle(
                            color = Color.White,
                            fontSize = fs,
                            fontFamily = FontFamily.Monospace,
                        ),
                        modifier = Modifier
                            .offset(x = labelW)
                            .width(s * (280f - 90f)),
                    )
                }
            }

            // ---- screens ---------------------------------------------------
            when (screen) {
                ClassicLoginLogic.WELCOME -> {
                    center(248f, "Welcome to RuneScape", YellowText)
                    button(302f, 291f, "New User") {
                        screen = ClassicLoginLogic.nextScreen(screen, ClassicLoginLogic.Event.NEW_USER)
                    }
                    button(462f, 291f, "Existing User") {
                        screen = ClassicLoginLogic.nextScreen(screen, ClassicLoginLogic.Event.EXISTING_USER)
                    }
                }

                ClassicLoginLogic.LOGIN -> {
                    // message rows (TS loginMes1/2): yellow normally, red on
                    // failure — the "Invalid username or password." slot.
                    if (error != null) {
                        center(216f, error, LostRed)
                    } else if (connecting) {
                        center(216f, loginStep ?: "Connecting...", YellowText)
                    } else {
                        center(216f, "Enter your username & password.", YellowText)
                    }

                    field(
                        label = "Username:",
                        value = username,
                        masked = false,
                        frameY = 254f,
                        onValueChange = {
                            username = it
                            signInError = null
                            engine.clearLoginFailure()
                        },
                    )
                    field(
                        label = "Password:",
                        value = password,
                        masked = true,
                        frameY = 272f,
                        onValueChange = {
                            password = it
                            signInError = null
                            engine.clearLoginFailure()
                        },
                        onSubmit = { submit() },
                    )

                    Text(
                        if (remember) "keep me signed in: on" else "keep me signed in: off",
                        color = LostTextDim,
                        fontSize = (10f * boxW.value / 765f).sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .offset(x = s * 300f, y = s * 290f)
                            .clickable { remember = !remember }
                            .padding(3.dp),
                    )

                    if (connecting) {
                        // TS hides Login/Cancel while connecting; here Cancel
                        // aborts the attempt (the step text shows progress).
                        button(462f, 321f, "Cancel") { onCancelLogin() }
                    } else {
                        button(302f, 321f, "Login") { submit() }
                        button(462f, 321f, "Cancel") {
                            screen = ClassicLoginLogic.nextScreen(screen, ClassicLoginLogic.Event.CANCEL)
                        }
                    }
                }

                ClassicLoginLogic.CREATE -> {
                    center(211f, "Create a free account", YellowText)
                    val host = WorldProbe.authority(server)
                    center(238f, "Open the server page in your browser", Color.White)
                    center(253f, host, LinkYellow)
                    center(268f, "and choose the create-account link.", Color.White)
                    center(283f, "(accounts live on the server, not the device)", LostTextDim)
                    // Tap the host line to jump straight there.
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .offset(x = s * 204f, y = s * 246f)
                            .width(s * 356f)
                            .height(s * 16f)
                            .clickable { openUrl(WorldProbe.httpBase(server)) },
                    )
                    button(462f, 321f, "Cancel") {
                        screen = ClassicLoginLogic.nextScreen(screen, ClassicLoginLogic.Event.CANCEL)
                    }
                }
            }
        }

        // v1.2.0 affordance: always one tap back to the modern form.
        TextButton(
            onClick = onUseModern,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .safeDrawingPadding()
                .padding(8.dp),
        ) {
            Text("modern", color = LostTextDim, fontSize = 13.sp)
        }
    }
}
