/*
 * VNC client screen for Half-Browser (GPL-3.0; see LICENSE).
 * Interaction model follows bVNC: Direct and Touchpad pointer modes,
 * pinch zoom, two-finger scroll, long-press right-click, an on-screen
 * extended-keys row (Esc/Ctrl/Alt/F1-F12/arrows), sticky modifiers, and
 * full hardware-keyboard forwarding including function keys.
 */
package com.yukiorita.halfbrowser.ui.vnc

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.KeyEvent as AndroidKeyEvent
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Straighten
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yukiorita.halfbrowser.AppContainer
import com.yukiorita.halfbrowser.R
import com.yukiorita.halfbrowser.core.VncKeys
import com.yukiorita.halfbrowser.core.VncProfile
import com.yukiorita.halfbrowser.vnc.BitmapFramebuffer
import com.yukiorita.halfbrowser.vnc.VncConnectionState
import com.yukiorita.halfbrowser.vnc.VncSession
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val BTN_LEFT = 1
private const val BTN_MIDDLE = 2
private const val BTN_RIGHT = 4
private const val BTN_WHEEL_UP = 8
private const val BTN_WHEEL_DOWN = 16

private const val TOUCH_SLOP_PX = 24f
private const val LONG_PRESS_MS = 500L
private const val DRAG_HOLD_MS = 250L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VncScreen(
    container: AppContainer,
    profile: VncProfile,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var lastClipboardSent by remember { mutableStateOf("") }
    val clipboardManager = remember {
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    }
    val session = remember(profile.id) {
        VncSession(
            profile = profile,
            onTlsCertificateAccepted = { fingerprint ->
                container.vncStore.update(
                    profile.copy(
                        trustedTlsFingerprintSha256 = fingerprint,
                        trustSelfSignedTls = true,
                    ),
                )
            },
            onServerCutText = { text ->
                lastClipboardSent = text
                runCatching {
                    clipboardManager.setPrimaryClip(ClipData.newPlainText("vnc", text))
                }
            },
        )
    }
    val uiState by session.uiState.collectAsStateWithLifecycle()
    val framebufferState by session.framebuffer.collectAsStateWithLifecycle()
    val framebuffer: BitmapFramebuffer? = framebufferState

    var touchpadMode by remember(profile.id) { mutableStateOf(profile.input.touchpadMode) }
    var zoom by remember(profile.id) { mutableFloatStateOf(1f) }
    var panX by remember(profile.id) { mutableFloatStateOf(0f) }
    var panY by remember(profile.id) { mutableFloatStateOf(0f) }
    var viewW by remember(profile.id) { mutableIntStateOf(0) }
    var viewH by remember(profile.id) { mutableIntStateOf(0) }
    var cursorX by remember(profile.id) { mutableFloatStateOf(0f) }
    var cursorY by remember(profile.id) { mutableFloatStateOf(0f) }
    var showKeyboard by remember(profile.id) { mutableStateOf(false) }
    var showExtendedKeys by remember(profile.id) { mutableStateOf(true) }
    var immersive by remember(profile.id) { mutableStateOf(false) }
    var showSendText by remember(profile.id) { mutableStateOf(false) }
    var textFieldValue by remember(profile.id) { mutableStateOf("") }
    var stickyCtrl by remember(profile.id) { mutableStateOf(false) }
    var stickyAlt by remember(profile.id) { mutableStateOf(false) }
    var stickyShift by remember(profile.id) { mutableStateOf(false) }
    var stickyMeta by remember(profile.id) { mutableStateOf(false) }

    val focusRequester = remember { FocusRequester() }

    val deskW = uiState.desktopWidth.coerceAtLeast(1)
    val deskH = uiState.desktopHeight.coerceAtLeast(1)
    val fitScale = if (viewW > 0 && viewH > 0) {
        minOf(viewW.toFloat() / deskW, viewH.toFloat() / deskH)
    } else {
        1f
    }
    val scale = fitScale * zoom
    // Base offset centres the desktop; pan adds on top (reset when zoom==1).
    val baseX = (viewW - deskW * fitScale) / 2f
    val baseY = (viewH - deskH * fitScale) / 2f
    val offsetX = baseX * zoom + panX
    val offsetY = baseY * zoom + panY

    fun screenToRemote(ox: Float, oy: Float): Pair<Int, Int> {
        val rx = ((ox - offsetX) / scale).roundToInt().coerceIn(0, deskW - 1)
        val ry = ((oy - offsetY) / scale).roundToInt().coerceIn(0, deskH - 1)
        return rx to ry
    }

    fun tapWithModifiers(keysym: Int) {
        val mods = mutableListOf<Int>()
        if (stickyCtrl) mods += VncKeys.XK_CONTROL_L
        if (stickyAlt) mods += VncKeys.XK_ALT_L
        if (stickyShift) mods += VncKeys.XK_SHIFT_L
        if (stickyMeta) mods += VncKeys.XK_META_L
        mods.forEach { session.sendKey(it, true) }
        session.tapKey(keysym)
        mods.asReversed().forEach { session.sendKey(it, false) }
        stickyCtrl = false; stickyAlt = false; stickyShift = false; stickyMeta = false
    }

    fun clickAt(button: Int, ox: Float, oy: Float) {
        val (rx, ry) = screenToRemote(ox, oy)
        cursorX = rx.toFloat(); cursorY = ry.toFloat()
        session.sendPointer(rx, ry, button)
        session.sendPointer(rx, ry, 0)
    }

    LaunchedEffect(profile.id) {
        session.start()
        runCatching { focusRequester.requestFocus() }
    }

    DisposableEffect(profile.id) {
        val window = (context as? Activity)?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            session.disconnect()
        }
    }

    // Immersive mode: hide system bars while connected if requested.
    LaunchedEffect(immersive) {
        val window = (view.context as? Activity)?.window ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, view)
        if (immersive) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // Clipboard: when we return to foreground, push local clipboard changes.
    DisposableEffect(lifecycleOwner, session, profile.input.clipboardSync) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && profile.input.clipboardSync &&
                uiState.state == VncConnectionState.CONNECTED
            ) {
                val text = runCatching {
                    clipboardManager.primaryClip
                        ?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)?.text?.toString()
                }.getOrNull().orEmpty()
                if (text.isNotEmpty() && text != lastClipboardSent) {
                    lastClipboardSent = text
                    session.sendCutText(text)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BackHandler {
        session.disconnect()
        onBack()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .imePadding(),
    ) {
        if (!immersive) {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Black,
                    titleContentColor = Color.White,
                    actionIconContentColor = Color.White,
                    navigationIconContentColor = Color.White,
                ),
                modifier = Modifier.fillMaxWidth(),
                navigationIcon = {
                    IconButton(onClick = {
                        session.disconnect()
                        onBack()
                    }) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.vnc_disconnect),
                        )
                    }
                },
                title = {
                    Text(
                        text = profile.tileLabel,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
                actions = {
                    IconButton(
                        onClick = {
                            touchpadMode = !touchpadMode
                        },
                    ) {
                        Icon(
                            if (touchpadMode) Icons.Filled.TouchApp else Icons.Filled.Straighten,
                            contentDescription = stringResource(
                                if (touchpadMode) R.string.vnc_input_touchpad
                                else R.string.vnc_input_direct,
                            ),
                        )
                    }
                    IconButton(
                        onClick = {
                            zoom = when {
                                zoom < 1.5f -> 2f
                                zoom < 3f -> 4f
                                else -> 1f
                            }
                            if (zoom == 1f) { panX = 0f; panY = 0f }
                        },
                    ) {
                        Icon(
                            Icons.Filled.ZoomIn,
                            contentDescription = stringResource(R.string.vnc_zoom_cycle),
                        )
                    }
                    IconButton(onClick = { showKeyboard = !showKeyboard }) {
                        Icon(
                            Icons.Filled.Keyboard,
                            contentDescription = stringResource(R.string.vnc_soft_keyboard),
                        )
                    }
                    IconButton(onClick = { immersive = !immersive }) {
                        Icon(
                            Icons.Filled.ZoomOutMap,
                            contentDescription = stringResource(R.string.vnc_fullscreen),
                        )
                    }
                    IconButton(onClick = { showSendText = true }) {
                        Icon(
                            Icons.Filled.ContentPaste,
                            contentDescription = stringResource(R.string.vnc_send_text),
                        )
                    }
                },
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .onSizeChanged { size ->
                    viewW = size.width
                    viewH = size.height
                }
                .focusRequester(focusRequester)
                .focusable()
                .onPreviewKeyEvent { event ->
                    handleHardwareKey(
                        event = event,
                        connected = uiState.state == VncConnectionState.CONNECTED,
                        session = session,
                    )
                }
                .pointerInput(profile.id, touchpadMode, uiState.state == VncConnectionState.CONNECTED) {
                    viewW = size.width
                    viewH = size.height
                    val sensitivity = profile.input.sensitivityPercent.coerceIn(25, 300) / 100f
                    awaitEachGesture {
                        var downPointerId: androidx.compose.ui.input.pointer.PointerId? = null
                        var dPos = Offset.Zero
                        var dTime = 0L
                        var last = Offset.Zero
                        var moved = false
                        var buttonDrag = false
                        var longHandled = false
                        var twoFinger = false
                        var twoMoved = false
                        var twoStartMs = 0L
                        var pinchStartDist = 0f
                        var pinchStartZoom = 1f
                        var pinchMode = false
                        var lastCentroid = Offset.Zero
                        var scrollAccum = 0f

                        fun toRemote(pos: Offset): Pair<Int, Int> {
                            val rx = ((pos.x - offsetX) / scale).roundToInt().coerceIn(0, deskW - 1)
                            val ry = ((pos.y - offsetY) / scale).roundToInt().coerceIn(0, deskH - 1)
                            return rx to ry
                        }

                        fun moveCursorTo(pos: Offset, mask: Int) {
                            val (rx, ry) = if (touchpadMode) {
                                cursorX = (cursorX + (pos.x - last.x) * sensitivity / scale)
                                    .coerceIn(0f, (deskW - 1).toFloat())
                                cursorY = (cursorY + (pos.y - last.y) * sensitivity / scale)
                                    .coerceIn(0f, (deskH - 1).toFloat())
                                cursorX.roundToInt() to cursorY.roundToInt()
                            } else {
                                val r = toRemote(pos)
                                cursorX = r.first.toFloat()
                                cursorY = r.second.toFloat()
                                r
                            }
                            session.sendPointer(rx, ry, mask)
                        }

                        fun sendWheel(down: Boolean) {
                            val rx = cursorX.roundToInt().coerceIn(0, deskW - 1)
                            val ry = cursorY.roundToInt().coerceIn(0, deskH - 1)
                            val mask = if (down) BTN_WHEEL_DOWN else BTN_WHEEL_UP
                            session.sendPointer(rx, ry, mask)
                            session.sendPointer(rx, ry, 0)
                        }

                        fun click(button: Int, pos: Offset) {
                            val (rx, ry) = toRemote(pos)
                            cursorX = rx.toFloat()
                            cursorY = ry.toFloat()
                            session.sendPointer(rx, ry, button)
                            session.sendPointer(rx, ry, 0)
                        }

                        val first = awaitFirstDown(requireUnconsumed = false)
                        downPointerId = first.id
                        dPos = first.position
                        dTime = first.uptimeMillis
                        last = first.position
                        if (!touchpadMode) moveCursorTo(first.position, 0)
                        first.consume()

                        while (true) {
                            val event = withTimeoutOrNull(120) { awaitPointerEvent() }
                            if (event == null) {
                                if (downPointerId != null && !moved && !longHandled && !twoFinger &&
                                    System.currentTimeMillis() - dTime >= LONG_PRESS_MS
                                ) {
                                    longHandled = true
                                    click(BTN_RIGHT, dPos)
                                }
                                continue
                            }
                            val changes = event.changes
                            val pressed = changes.filter { it.pressed }

                            if (pressed.size >= 2) {
                                if (!twoFinger) {
                                    twoFinger = true
                                    twoMoved = false
                                    twoStartMs = dTime
                                    pinchStartDist = distanceBetween(pressed[0].position, pressed[1].position)
                                    pinchStartZoom = zoom
                                    pinchMode = false
                                    lastCentroid = centroidOf(pressed)
                                    scrollAccum = 0f
                                    if (buttonDrag) {
                                        session.sendPointer(cursorX.roundToInt(), cursorY.roundToInt(), 0)
                                        buttonDrag = false
                                    }
                                }
                                val centroid = centroidOf(pressed)
                                val dist = distanceBetween(pressed[0].position, pressed[1].position)
                                val delta = centroid - lastCentroid
                                if (!pinchMode && pinchStartDist > 0f &&
                                    abs(dist - pinchStartDist) / pinchStartDist > 0.18f
                                ) {
                                    pinchMode = true
                                }
                                if (pinchMode) {
                                    val newZoom = (pinchStartZoom * dist / pinchStartDist).coerceIn(1f, 8f)
                                    zoom = newZoom
                                    if (newZoom == 1f) { panX = 0f; panY = 0f }
                                }
                                panX += delta.x
                                panY += delta.y
                                if (abs(delta.x) > 4f || abs(delta.y) > 4f) twoMoved = true
                                if (touchpadMode && !pinchMode) {
                                    scrollAccum += delta.y
                                    while (scrollAccum > 48f) {
                                        scrollAccum -= 48f
                                        sendWheel(down = true)
                                    }
                                    while (scrollAccum < -48f) {
                                        scrollAccum += 48f
                                        sendWheel(down = false)
                                    }
                                }
                                lastCentroid = centroid
                                changes.forEach { it.consume() }
                                continue
                            }

                            if (twoFinger) {
                                val upChange = changes.firstOrNull { it.changedToUp() }
                                if (upChange != null && !twoMoved &&
                                    upChange.uptimeMillis - twoStartMs < 350
                                ) {
                                    click(BTN_MIDDLE, lastCentroid)
                                }
                                twoFinger = false
                                val remaining = pressed.firstOrNull()
                                if (remaining != null) {
                                    downPointerId = remaining.id
                                    dPos = remaining.position
                                    dTime = remaining.uptimeMillis
                                    last = remaining.position
                                    moved = true
                                } else {
                                    downPointerId = null
                                }
                                changes.forEach { it.consume() }
                                continue
                            }

                            val change = changes.firstOrNull { it.id == downPointerId }
                                ?: changes.firstOrNull()
                            if (change == null) continue

                            if (change.changedToUp()) {
                                val duration = change.uptimeMillis - dTime
                                when {
                                    buttonDrag -> {
                                        if (touchpadMode) {
                                            moveCursorTo(change.position, BTN_LEFT)
                                        }
                                        session.sendPointer(
                                            cursorX.roundToInt(), cursorY.roundToInt(), 0,
                                        )
                                    }
                                    longHandled -> Unit
                                    !moved -> {
                                        val button = if (duration >= LONG_PRESS_MS) {
                                            BTN_RIGHT
                                        } else {
                                            BTN_LEFT
                                        }
                                        click(button, change.position)
                                    }
                                    else -> Unit
                                }
                                downPointerId = null
                                buttonDrag = false
                                moved = false
                                longHandled = false
                                last = change.position
                                change.consume()
                                continue
                            }
                            if (!change.pressed) continue

                            val distFromDown = distanceBetween(change.position, dPos)
                            if (!moved && distFromDown > TOUCH_SLOP_PX) {
                                if (!longHandled && change.uptimeMillis - dTime >= DRAG_HOLD_MS) {
                                    buttonDrag = true
                                    moved = true
                                    val (rx, ry) = toRemote(change.position)
                                    if (touchpadMode) {
                                        cursorX = rx.toFloat()
                                        cursorY = ry.toFloat()
                                    }
                                    session.sendPointer(rx, ry, BTN_LEFT)
                                } else {
                                    moved = true
                                }
                            }
                            if (!longHandled) {
                                moveCursorTo(change.position, if (buttonDrag) BTN_LEFT else 0)
                            }
                            last = change.position
                            change.consume()
                        }
                    }
                },
        ) {
            val fb = framebuffer
            if (fb != null && uiState.state == VncConnectionState.CONNECTED) {
                val image = remember(fb.bitmap, uiState.frameVersion) {
                    fb.bitmap.asImageBitmap()
                }
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .semantics {
                            contentDescription = context.getString(
                                R.string.vnc_remote_screen, profile.tileLabel,
                            )
                        },
                ) {
                    withTransform({
                        translate(offsetX, offsetY)
                        scale(scale, scale, Offset.Zero)
                    }) {
                        drawImage(image)
                    }
                }
            }
            when (uiState.state) {
                VncConnectionState.CONNECTING, VncConnectionState.RECONNECTING -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = Color.White)
                            Spacer(Modifier.height(16.dp))
                            Text(
                                text = stringResource(
                                    if (uiState.reconnectAttempt > 0) {
                                        R.string.vnc_reconnecting
                                    } else {
                                        R.string.vnc_connecting
                                    },
                                    profile.host,
                                ),
                                color = Color.White,
                            )
                            if (uiState.errorMessage != null && uiState.reconnectAttempt > 0) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = uiState.errorMessage ?: "",
                                    color = Color.White,
                                    style = MaterialTheme.typography.bodySmall,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }
                VncConnectionState.ERROR -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(32.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.vnc_error_title),
                                color = Color.White,
                                style = MaterialTheme.typography.titleMedium,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = uiState.errorMessage ?: "",
                                color = Color.White,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(16.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        session.disconnect()
                                        onBack()
                                    },
                                ) {
                                    Text(stringResource(R.string.action_back))
                                }
                                Button(
                                    onClick = {
                                        session.disconnect()
                                        session.start()
                                    },
                                ) {
                                    Text(stringResource(R.string.action_retry))
                                }
                            }
                        }
                    }
                }
                else -> Unit
            }
            if (immersive) {
                IconButton(
                    onClick = { immersive = false },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding(),
                ) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = stringResource(R.string.vnc_exit_fullscreen),
                        tint = Color.White,
                    )
                }
            }
        }

        if (uiState.state == VncConnectionState.CONNECTED && showExtendedKeys && !immersive) {
            ExtendedKeysRow(
                stickyCtrl = stickyCtrl, stickyAlt = stickyAlt,
                stickyShift = stickyShift, stickyMeta = stickyMeta,
                onToggleCtrl = { stickyCtrl = !stickyCtrl },
                onToggleAlt = { stickyAlt = !stickyAlt },
                onToggleShift = { stickyShift = !stickyShift },
                onToggleMeta = { stickyMeta = !stickyMeta },
                onKey = { keysym -> tapWithModifiers(keysym) },
                onCombo = {
                    session.sendKey(VncKeys.XK_CONTROL_L, true)
                    session.sendKey(VncKeys.XK_ALT_L, true)
                    session.tapKey(VncKeys.XK_DELETE)
                    session.sendKey(VncKeys.XK_ALT_L, false)
                    session.sendKey(VncKeys.XK_CONTROL_L, false)
                },
                onText = { showSendText = true },
            )
        }

        if (showKeyboard && uiState.state == VncConnectionState.CONNECTED) {
            SoftKeyboardField(
                value = textFieldValue,
                onValueChange = { newValue ->
                    val appended = newValue.removePrefix(textFieldValue)
                    val removed = textFieldValue.removePrefix(newValue)
                    when {
                        appended.isNotEmpty() -> session.sendText(appended)
                        removed.isNotEmpty() -> repeat(removed.length) {
                            session.tapKey(VncKeys.XK_BACKSPACE)
                        }
                    }
                    textFieldValue = ""
                },
            )
        }
    }

    if (uiState.state == VncConnectionState.TLS_PROMPT) {
        AlertDialog(
            onDismissRequest = { session.answerTlsPrompt(false) },
            title = { Text(stringResource(R.string.vnc_tls_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.vnc_tls_body, profile.host))
                    Text(uiState.tlsSubject, style = MaterialTheme.typography.bodySmall)
                    Text(
                        uiState.tlsFingerprint,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { session.answerTlsPrompt(true) },
                ) {
                    Text(stringResource(R.string.vnc_tls_trust))
                }
            },
            dismissButton = {
                TextButton(onClick = { session.answerTlsPrompt(false) }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    if (showSendText) {
        var draft by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSendText = false },
            title = { Text(stringResource(R.string.vnc_send_text_title)) },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = false,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        session.sendText(draft)
                        showSendText = false
                    },
                ) {
                    Text(stringResource(R.string.vnc_send))
                }
            },
            dismissButton = {
                TextButton(onClick = { showSendText = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

private fun distanceBetween(a: Offset, b: Offset): Float {
    val dx = a.x - b.x
    val dy = a.y - b.y
    return sqrt(dx * dx + dy * dy)
}

private fun centroidOf(
    changes: List<androidx.compose.ui.input.pointer.PointerInputChange>,
): Offset {
    var x = 0f
    var y = 0f
    changes.forEach { x += it.position.x; y += it.position.y }
    val n = changes.size.coerceAtLeast(1)
    return Offset(x / n, y / n)
}

@Composable
private fun SoftKeyboardField(
    value: String,
    onValueChange: (String) -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding(),
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            placeholder = { Text(stringResource(R.string.vnc_soft_keyboard_hint)) },
            singleLine = true,
        )
    }
}

@Composable
private fun ExtendedKeysRow(
    stickyCtrl: Boolean,
    stickyAlt: Boolean,
    stickyShift: Boolean,
    stickyMeta: Boolean,
    onToggleCtrl: () -> Unit,
    onToggleAlt: () -> Unit,
    onToggleShift: () -> Unit,
    onToggleMeta: () -> Unit,
    onKey: (Int) -> Unit,
    onCombo: () -> Unit,
    onText: () -> Unit,
) {
    val scroll = rememberScrollState()
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .horizontalScroll(scroll)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KeyChip("Esc", VncKeys.XK_ESCAPE, onKey)
            KeyChip("Tab", VncKeys.XK_TAB, onKey)
            ToggleChip("Ctrl", stickyCtrl, onToggleCtrl)
            ToggleChip("Alt", stickyAlt, onToggleAlt)
            ToggleChip("Shift", stickyShift, onToggleShift)
            ToggleChip("Super", stickyMeta, onToggleMeta)
            KeyChip("Del", VncKeys.XK_BACKSPACE, onKey)
            KeyChip("Ins", VncKeys.XK_INSERT, onKey)
            KeyChip("Home", VncKeys.XK_HOME, onKey)
            KeyChip("End", VncKeys.XK_END, onKey)
            KeyChip("PgUp", VncKeys.XK_PRIOR, onKey)
            KeyChip("PgDn", VncKeys.XK_NEXT, onKey)
            KeyChip("←", VncKeys.XK_LEFT, onKey)
            KeyChip("↑", VncKeys.XK_UP, onKey)
            KeyChip("↓", VncKeys.XK_DOWN, onKey)
            KeyChip("→", VncKeys.XK_RIGHT, onKey)
            for (i in 1..12) {
                KeyChip("F$i", VncKeys.FUNCTION_KEYS[i - 1], onKey)
            }
            // Convenience combos.
            TextButton(onClick = onCombo) {
                Text("⌃⌥⌦")
            }
            TextButton(onClick = onText) {
                Text(stringResource(R.string.vnc_send_text))
            }
            Spacer(Modifier.width(4.dp))
        }
    }
}

@Composable
private fun KeyChip(label: String, keysym: Int, onKey: (Int) -> Unit) {
    OutlinedButton(
        onClick = { onKey(keysym) },
        modifier = Modifier.heightIn(min = 40.dp),
        shape = RoundedCornerShape(10.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(label, maxLines = 1)
    }
}

@Composable
private fun ToggleChip(label: String, active: Boolean, onToggle: () -> Unit) {
    val bg = if (active) MaterialTheme.colorScheme.primary else Color.Transparent
    val fg = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
            .heightIn(min = 40.dp),
        contentAlignment = Alignment.Center,
    ) {
        TextButton(onClick = onToggle) {
            Text(label, color = fg, maxLines = 1)
        }
    }
}

private fun handleHardwareKey(
    event: androidx.compose.ui.input.key.KeyEvent,
    connected: Boolean,
    session: VncSession,
): Boolean {
    if (!connected) return false
    val native = event.nativeKeyEvent
    val keyCode = native.keyCode
    if (keyCode == AndroidKeyEvent.KEYCODE_BACK) return false
    if (keyCode == AndroidKeyEvent.KEYCODE_VOLUME_UP ||
        keyCode == AndroidKeyEvent.KEYCODE_VOLUME_DOWN
    ) {
        return false
    }
    val down = native.action == AndroidKeyEvent.ACTION_DOWN
    val up = native.action == AndroidKeyEvent.ACTION_UP
    if (!down && !up) return false

    val metaState = native.metaState
    val hasCtrl = metaState and AndroidKeyEvent.META_CTRL_ON != 0 ||
        metaState and AndroidKeyEvent.META_CTRL_MASK != 0
    val hasAlt = metaState and AndroidKeyEvent.META_ALT_ON != 0 ||
        metaState and AndroidKeyEvent.META_ALT_MASK != 0
    val hasMeta = metaState and AndroidKeyEvent.META_META_ON != 0 ||
        metaState and AndroidKeyEvent.META_META_MASK != 0

    // Modifier keys themselves always forward as down/up.
    if (VncKeys.isModifierKeyCode(keyCode)) {
        val keysym = VncKeys.keysymForKeyCode(keyCode) ?: return false
        session.sendKey(keysym, down)
        return true
    }

    val modifierHeld = hasCtrl || hasAlt || hasMeta
    val keysym = (if (!modifierHeld) {
        val unicode = native.unicodeChar ?: 0
        if (unicode != 0) {
            VncKeys.unicodeToKeysym(unicode)
        } else {
            VncKeys.keysymForKeyCode(keyCode)
        }
    } else {
        VncKeys.keysymForKeyCode(keyCode)
    }) ?: return false

    if (down) session.sendKey(keysym, true) else session.sendKey(keysym, false)
    return true
}
