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
import androidx.compose.runtime.remember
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import rs.lostcity.client377.shell.game.EngineStatus
import rs.lostcity.client377.shell.game.GameEngine
import rs.lostcity.client377.shell.net.WorldProbe
import rs.lostcity.client377.game.graphics.Colour
import rs.lostcity.client377.game.graphics.Pix2D
import rs.lostcity.client377.game.graphics.PixFont
import rs.lostcity.client377.game.io.JagFile

/** TS loginbox yellow (`Colour.YELLOW` = 0xffff00). */
private val YellowText = Color(0xFFFFFF00)
private val LinkYellow = Color(0xFFFFFF60)

/**
 * Renders one b12 line through the cache's real bitmap font (webclient289
 * `b12_full`, the same PixFont + shadowed `drawStringTag` the title screen
 * uses) into a transparent [Bitmap], cached per (text, colour). The result
 * is pixel-identical to the web client — monospace Compose text read
 * "wider/looser" next to the b12 art.
 */
private object ClassicB12 {
    private const val PAD = 2 // shadow margin on all sides

    /** b12 indexes a 256-entry mask table — clamp anything outside it. */
    fun sanitize(text: String): String =
        if (text.all { it.code < 256 }) text else buildString(text.length) {
            text.forEach { append(if (it.code < 256) it else '?') }
        }

    data class Sprite(val bmp: Bitmap, val fontH: Int)

    private val fonts = HashMap<JagFile, PixFont?>()
    private val cache = HashMap<String, Sprite?>()

    fun render(jag: JagFile?, raw: String, rgb: Int): Sprite? {
        if (jag == null) return null
        val text = sanitize(raw)
        val key = "$rgb|$text"
        cache[key]?.let { return it }
        val sprite = runCatching {
            val font = fonts.getOrPut(jag) { runCatching { PixFont.depack(jag, "b12_full", false) }.getOrNull() }
                ?: return@runCatching null
            val w = font.stringWidTag(text).coerceAtLeast(1)
            val h = font.height
            // baseline sits h+2 down: glyphs rise up to h+1 above it (+1 shadow);
            // 3 rows of bottom room for descenders + shadow.
            val cw = w + 2 * PAD
            val ch = h + 5
            val px = IntArray(cw * ch)
            Pix2D.setPixels(px, cw, ch)
            // Pix2D pixels are 0xRRGGBB with alpha 0, and its black is 0 —
            // so the shadow is drawn as an explicit near-black pass
            // (0x010101, imperceptibly different) and any non-zero pixel
            // becomes opaque when the bitmap is built.
            font.drawStringTag(text, PAD + 1, h + 3, 0x010101, false)
            font.drawStringTag(text, PAD, h + 2, rgb, false)
            val argb = IntArray(px.size) { i -> if (px[i] == 0) 0 else px[i] or 0xff000000.toInt() }
            Sprite(
                Bitmap.createBitmap(argb, cw, ch, Bitmap.Config.ARGB_8888),
                h,
            )
        }.getOrNull()
        if (sprite != null) cache[key] = sprite
        return sprite
    }
}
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
    titleJag: JagFile?,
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
            /**
             * One line of the title screen's own b12 bitmap font. [tsY] is
             * the exact y handed to `drawStringTag`/`centreStringTag` in TS,
             * [tsX] the x (`centreStringTag` when [centerOnX]). Falls back
             * to monospace Compose text only if the font fails to depack.
             */
            @Composable
            fun b12(tsX: Float, tsY: Float, text: String, rgb: Int, centerOnX: Boolean = false) {
                val sp = remember(text, rgb, titleJag) { ClassicB12.render(titleJag, text, rgb) }
                if (sp != null) {
                    Image(
                        bitmap = sp.bmp.asImageBitmap(),
                        contentDescription = text,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .offset(
                                x = s * (tsX - if (centerOnX) sp.bmp.width / 2f else 0f),
                                y = s * (tsY - sp.fontH - 2f),
                            ),
                    )
                } else {
                    Text(
                        text,
                        color = Color(rgb or 0xff000000.toInt()),
                        fontSize = fs,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .offset(x = s * (tsX - if (centerOnX) 100f else 0f), y = s * (tsY - 10f)),
                    )
                }
            }

            /** TS `centreStringTag(180, panelY, ...)` → frame x = 382. */
            @Composable
            fun center(yPx: Float, text: String, rgb: Int) = b12(382f, yPx, text, rgb, centerOnX = true)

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
                    // TS centres the label baseline at sprite y+5 → 5 below
                    // the sprite centre.
                    val labelSp = remember(label, titleJag) { ClassicB12.render(titleJag, label, Colour.WHITE) }
                    if (labelSp != null) {
                        Image(
                            bitmap = labelSp.bmp.asImageBitmap(),
                            contentDescription = label,
                            modifier = Modifier.offset(y = s * 5f),
                        )
                    } else {
                        Text(
                            label,
                            color = Color.White,
                            fontSize = fs,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }

            /**
             * TS login row: `drawStringTag("Username: value", w/2 - 90, y)`,
             * password at w/2 - 88 — one b12 string, masked with bullets
             * like `JString.getRepeatedCharacter`. A transparent
             * BasicTextField over the row takes the IME input; only its
             * caret shows (yellow, as the TS `@yel@|` blink).
             */
            @Composable
            fun field(
                label: String,
                value: String,
                masked: Boolean,
                tsX: Float,
                tsY: Float,
                onValueChange: (String) -> Unit,
                onSubmit: (() -> Unit)? = null,
            ) {
                // b12 is a 256-glyph font; the classic client masks with
                // code 149 (its bullet), not U+2022. Anything outside 0..255
                // would index out of bounds, so clamp defensively.
                val shown = label + if (masked) "\u0095".repeat(value.length) else ClassicB12.sanitize(value)
                val sp = remember(shown, titleJag) { ClassicB12.render(titleJag, shown, Colour.WHITE) }
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .offset(x = s * tsX, y = s * (tsY - 15f))
                        .width(s * 280f)
                        .height(s * 18f),
                ) {
                    if (sp != null) {
                        Image(
                            bitmap = sp.bmp.asImageBitmap(),
                            contentDescription = shown,
                            modifier = Modifier.offset(y = s * (15f - sp.fontH - 2f)),
                        )
                    } else {
                        Text(
                            shown,
                            color = Color.White,
                            fontSize = fs,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip,
                        )
                    }
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        enabled = !connecting,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (masked) KeyboardType.Password else KeyboardType.Text,
                            imeAction = if (onSubmit != null) ImeAction.Done else ImeAction.Next,
                        ),
                        keyboardActions = KeyboardActions(onDone = { onSubmit?.invoke() }),
                        cursorBrush = SolidColor(YellowText),
                        textStyle = TextStyle(
                            color = Color.Transparent,
                            fontSize = fs,
                            fontFamily = FontFamily.Monospace,
                        ),
                        modifier = Modifier.matchParentSize(),
                    )
                }
            }

            // ---- screens ---------------------------------------------------
            when (screen) {
                ClassicLoginLogic.WELCOME -> {
                    center(251f, "Welcome to RuneScape", Colour.YELLOW)
                    button(302f, 291f, "New User") {
                        screen = ClassicLoginLogic.nextScreen(screen, ClassicLoginLogic.Event.NEW_USER)
                    }
                    button(462f, 291f, "Existing User") {
                        screen = ClassicLoginLogic.nextScreen(screen, ClassicLoginLogic.Event.EXISTING_USER)
                    }
                }

                ClassicLoginLogic.LOGIN -> {
                    // TS loginScreen 2 rows at their exact y: mes1 at 45
                    // (frame 216, red here instead of TS yellow), mes2 at
                    // 53/60 (224/231), rows at 90/105 (261/276, x w/2-90/-88).
                    if (error != null) {
                        center(216f, error, Colour.RED)
                    }
                    val mes2 = when {
                        connecting -> loginStep ?: "Connecting to server..."
                        else -> "Enter your username & password."
                    }
                    center(if (error != null) 231f else 224f, mes2, Colour.YELLOW)

                    field(
                        label = "Username: ",
                        value = username,
                        masked = false,
                        tsX = 292f,
                        tsY = 261f,
                        onValueChange = {
                            username = it
                            signInError = null
                            engine.clearLoginFailure()
                        },
                    )
                    field(
                        label = "Password: ",
                        value = password,
                        masked = true,
                        tsX = 294f,
                        tsY = 276f,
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
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .offset(x = s * 204f, y = s * 345f)
                            .width(s * 356f)
                            .clickable { remember = !remember }
                            .padding(3.dp),
                    )

                    // TS buttons: panel (100,150)/(260,150) -> frame (302,321)
                    // & (462,321) [centre, sprite 146x40 plotted at ±80-73].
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
                    // TS loginscreen 3 at exact y (40/65/80/95 → frame
                    // 211..266). Mobile adaptation: the last TS line
                    // ("top right of that page") becomes a tappable host
                    // row; Cancel is centred at (382, 321) like TS.
                    center(211f, "Create a free account", Colour.YELLOW)
                    center(236f, "To create a new account you need to", Colour.WHITE)
                    center(251f, "go back to the main RuneScape webpage", Colour.WHITE)
                    center(266f, "and choose the red 'create account'", Colour.WHITE)
                    val host = WorldProbe.authority(server)
                    center(281f, "tap here: $host", 0xffff60)
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .offset(x = s * 204f, y = s * 277f)
                            .width(s * 356f)
                            .height(s * 16f)
                            .clickable { openUrl(WorldProbe.httpBase(server)) },
                    )
                    button(382f, 321f, "Cancel") {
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
