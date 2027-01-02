/*
 * VNC client screen for Half-Browser (GPL-3.0; see LICENSE).
 *
 * Interaction follows bVNC (iiordanov/remote-desktop-clients) closely:
 *  - Input modes: Touchpad (relative + acceleration), Direct Swipe Pan,
 *    Direct Drag Pan (long-press pans when zoomed), Single-Handed
 *    (action cluster on long-press).
 *  - Gestures: tap = left click, double-tap = double click, long-press =
 *    left-drag (or pan in DragPan), second-finger tap = right click
 *    (+right-drag), third finger = middle click, two-finger swipe =
 *    scroll/pan, pinch = zoom. Real mouse pointers (hover/buttons/wheel)
 *    are forwarded as absolute mouse events.
 *  - Scaling: Zoomable (pinch+pan), FitToScreen, OneToOne.
 *  - Toolbar auto-hides after 2.5 s idle (bVNC hideToolbarDelay) and
 *    reappears on any canvas touch. Extra keys are a 2-page pager.
 *  - Hardware keyboards: full keysym mapping incl. F1-F12, modifiers
 *    (Meta = Super 0xFFEB/EC like bVNC), Shift-wrapped navigation keys,
 *    scan-code fallback, D-pad centre = Ctrl, Back = Escape (optional).
 */
package com.yukiorita.halfbrowser.ui.vnc

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.KeyEvent as AndroidKeyEvent
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yukiorita.halfbrowser.AppContainer
import com.yukiorita.halfbrowser.R
import com.yukiorita.halfbrowser.core.VncInputMode
import com.yukiorita.halfbrowser.core.VncKeys
import com.yukiorita.halfbrowser.core.VncProfile
import com.yukiorita.halfbrowser.core.VncScalingMode
import com.yukiorita.halfbrowser.vnc.BitmapFramebuffer
import com.yukiorita.halfbrowser.vnc.VncConnectionState
import com.yukiorita.halfbrowser.vnc.VncSession
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val BTN_LEFT = 1
private const val BTN_MIDDLE = 2
private const val BTN_RIGHT = 4
private const val BTN_WHEEL_UP = 8
private const val BTN_WHEEL_DOWN = 16
private const val BTN_WHEEL_LEFT = 32
private const val BTN_WHEEL_RIGHT = 64

private const val LONG_PRESS_MS = 500L
private const val DOUBLE_TAP_MS = 350L
private const val TOOLBAR_HIDE_MS = 2500L

private enum class SingleAction { NONE, LEFT_DRAG, RIGHT_DRAG, MIDDLE_DRAG, SCROLL, ZOOM }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun VncScreen(
    container: AppContainer,
    profile: VncProfile,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()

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
    val connected = uiState.state == VncConnectionState.CONNECTED
    val viewOnly = profile.input.viewOnly

    var inputMode by remember(profile.id) { mutableStateOf(profile.input.inputMode) }
    var scalingMode by remember(profile.id) { mutableStateOf(profile.input.scalingMode) }
    var zoom by remember(profile.id) { mutableFloatStateOf(1f) }
    var offsetX by remember(profile.id) { mutableFloatStateOf(0f) }
    var offsetY by remember(profile.id) { mutableFloatStateOf(0f) }
    var viewW by remember(profile.id) { mutableIntStateOf(0) }
    var viewH by remember(profile.id) { mutableIntStateOf(0) }
    var cursorX by remember(profile.id) { mutableFloatStateOf(0f) }
    var cursorY by remember(profile.id) { mutableFloatStateOf(0f) }
    var showKeyboard by remember(profile.id) { mutableStateOf(false) }
    var showExtendedKeys by remember(profile.id) { mutableStateOf(true) }
    var immersive by remember(profile.id) { mutableStateOf(false) }
    var showSendText by remember(profile.id) { mutableStateOf(false) }
    var showInfo by remember(profile.id) { mutableStateOf(false) }
    var overflowOpen by remember(profile.id) { mutableStateOf(false) }
    var textFieldValue by remember(profile.id) { mutableStateOf("") }
    var stickyCtrl by remember(profile.id) { mutableStateOf(false) }
    var stickyAlt by remember(profile.id) { mutableStateOf(false) }
    var stickyShift by remember(profile.id) { mutableStateOf(false) }
    var stickyMeta by remember(profile.id) { mutableStateOf(false) }
    var lockedCtrl by remember(profile.id) { mutableStateOf(false) }
    var lockedAlt by remember(profile.id) { mutableStateOf(false) }
    var lockedShift by remember(profile.id) { mutableStateOf(false) }
    var lockedMeta by remember(profile.id) { mutableStateOf(false) }
    var toolbarVisible by remember(profile.id) { mutableStateOf(true) }
    var toolbarTick by remember(profile.id) { mutableLongStateOf(0L) }
    var clusterVisible by remember(profile.id) { mutableStateOf(false) }
    var clusterPos by remember(profile.id) { mutableStateOf(Offset.Zero) }
    var singleAction by remember(profile.id) { mutableStateOf(SingleAction.NONE) }
    var singleZoomStartY by remember(profile.id) { mutableFloatStateOf(0f) }
    var singleZoomStartScale by remember(profile.id) { mutableFloatStateOf(1f) }
    var flingJob by remember(profile.id) { mutableStateOf<Job?>(null) }

    val focusRequester = remember { FocusRequester() }
    val vibrator = remember {
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }
    fun vibrateShort() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createOneShot(40, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(40)
            }
        }
    }

    fun pokeToolbar() {
        toolbarVisible = true
        toolbarTick++
    }

    val deskW = uiState.desktopWidth.coerceAtLeast(1)
    val deskH = uiState.desktopHeight.coerceAtLeast(1)
    val fitScale = if (viewW > 0 && viewH > 0) {
        minOf(viewW.toFloat() / deskW, viewH.toFloat() / deskH)
    } else {
        1f
    }
    val scale = when (scalingMode) {
        VncScalingMode.FIT_TO_SCREEN -> fitScale
        VncScalingMode.ONE_TO_ONE -> 1f
        VncScalingMode.ZOOMABLE -> fitScale * zoom
    }
    val zoomFactor = if (fitScale > 0f) (scale / fitScale).coerceIn(0.5f, 8f) else 1f

    fun clampPan() {
        if (viewW <= 0 || viewH <= 0) return
        val dw = deskW * scale
        val dh = deskH * scale
        val margin = 64f
        offsetX = if (dw <= viewW) {
            (viewW - dw) / 2f
        } else {
            offsetX.coerceIn(viewW - dw - margin, margin)
        }
        offsetY = if (dh <= viewH) {
            (viewH - dh) / 2f
        } else {
            offsetY.coerceIn(viewH - dh - margin, margin)
        }
    }

    fun centerPan() {
        if (viewW <= 0 || viewH <= 0) return
        offsetX = (viewW - deskW * scale) / 2f
        offsetY = (viewH - deskH * scale) / 2f
    }

    fun sendPointerAt(rx: Int, ry: Int, mask: Int) {
        if (viewOnly) return
        session.sendPointer(rx, ry, mask)
    }

    fun tapWithModifiers(keysym: Int) {
        if (viewOnly) return
        val mods = mutableListOf<Int>()
        if (stickyCtrl) mods += VncKeys.XK_CONTROL_L
        if (stickyAlt) mods += VncKeys.XK_ALT_L
        if (stickyShift) mods += VncKeys.XK_SHIFT_L
        if (stickyMeta) mods += VncKeys.XK_SUPER_L
        mods.forEach { session.sendKey(it, true) }
        session.tapKey(keysym)
        mods.asReversed().forEach { session.sendKey(it, false) }
        if (!lockedCtrl) stickyCtrl = false
        if (!lockedAlt) stickyAlt = false
        if (!lockedShift) stickyShift = false
        if (!lockedMeta) stickyMeta = false
    }

    fun sendPointerDownAtCursor(button: Int) {
        session.sendPointer(cursorX.roundToInt(), cursorY.roundToInt(), button)
    }

    fun clickAtButton(button: Int, rx: Int, ry: Int) {
        if (viewOnly) return
        cursorX = rx.toFloat()
        cursorY = ry.toFloat()
        sendPointerAt(rx, ry, button)
        sendPointerAt(rx, ry, 0)
    }

    // Center the desktop when the view first gets a size or scaling changes.
    var centeredFor by remember(profile.id) { mutableStateOf("") }
    LaunchedEffect(viewW, viewH, deskW, deskH, scalingMode) {
        if (viewW > 0 && viewH > 0 && deskW > 1 && deskH > 1) {
            val key = "$viewW-$viewH-$deskW-$deskH-$scalingMode"
            if (centeredFor != key) {
                centeredFor = key
                if (scalingMode != VncScalingMode.ZOOMABLE || zoom == 1f) centerPan()
                clampPan()
            }
        }
    }

    LaunchedEffect(connected, deskW, deskH) {
        if (connected && cursorX == 0f && cursorY == 0f && deskW > 1 && deskH > 1) {
            cursorX = (deskW / 2).toFloat()
            cursorY = (deskH / 2).toFloat()
        }
    }

    LaunchedEffect(profile.id) {
        session.start()
        runCatching { focusRequester.requestFocus() }
    }

    // Toolbar auto-hide (bVNC: 2.5 s after last interaction).
    LaunchedEffect(toolbarTick, connected, immersive) {
        if (!connected || immersive) return@LaunchedEffect
        delay(TOOLBAR_HIDE_MS)
        toolbarVisible = false
    }

    DisposableEffect(profile.id) {
        val window = (context as? Activity)?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // The remote desktop is black: use light status-bar icons there
        // (the app theme defaults to dark icons for light surfaces).
        val insetsController = window?.let { WindowCompat.getInsetsController(it, view) }
        insetsController?.isAppearanceLightStatusBars = false
        insetsController?.isAppearanceLightNavigationBars = false
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            insetsController?.isAppearanceLightStatusBars = true
            insetsController?.isAppearanceLightNavigationBars = true
            session.disconnect()
        }
    }

    LaunchedEffect(immersive) {
        val window = (view.context as? Activity)?.window ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, view)
        if (immersive) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
            toolbarVisible = false
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
            pokeToolbar()
        }
    }

    DisposableEffect(lifecycleOwner, session, profile.input.clipboardSync) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && profile.input.clipboardSync && connected) {
                val text = runCatching {
                    clipboardManager.primaryClip
                        ?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)?.text?.toString()
                }.getOrNull().orEmpty()
                if (text.isNotEmpty() && text != lastClipboardSent && !viewOnly) {
                    lastClipboardSent = text
                    session.sendCutText(text)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BackHandler {
        when {
            showKeyboard -> showKeyboard = false
            profile.input.backAsEscape && connected && !viewOnly -> {
                session.tapKey(VncKeys.XK_ESCAPE)
                pokeToolbar()
            }
            else -> {
                session.disconnect()
                onBack()
            }
        }
    }

    val curScale by rememberUpdatedState(scale)
    val curFitScale by rememberUpdatedState(fitScale)
    val curOffsetX by rememberUpdatedState(offsetX)
    val curOffsetY by rememberUpdatedState(offsetY)
    val curDeskW by rememberUpdatedState(deskW)
    val curDeskH by rememberUpdatedState(deskH)
    val curZoomFactor by rememberUpdatedState(zoomFactor)
    val curViewW by rememberUpdatedState(viewW)
    val curViewH by rememberUpdatedState(viewH)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .imePadding(),
    ) {
        if (!immersive && toolbarVisible) {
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
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
                actions = {
                    IconButton(
                        onClick = {
                            inputMode = when (inputMode) {
                                VncInputMode.TOUCHPAD -> VncInputMode.DIRECT_SWIPE_PAN
                                VncInputMode.DIRECT_SWIPE_PAN -> VncInputMode.DIRECT_DRAG_PAN
                                VncInputMode.DIRECT_DRAG_PAN -> VncInputMode.SINGLE_HANDED
                                VncInputMode.SINGLE_HANDED -> VncInputMode.TOUCHPAD
                            }
                            pokeToolbar()
                        },
                    ) {
                        Icon(
                            when (inputMode) {
                                VncInputMode.TOUCHPAD -> Icons.Filled.TouchApp
                                VncInputMode.DIRECT_SWIPE_PAN -> Icons.Filled.OpenWith
                                VncInputMode.DIRECT_DRAG_PAN -> Icons.Filled.PanTool
                                VncInputMode.SINGLE_HANDED -> Icons.Filled.ThumbUp
                            },
                            contentDescription = stringResource(
                                when (inputMode) {
                                    VncInputMode.TOUCHPAD -> R.string.vnc_input_touchpad
                                    VncInputMode.DIRECT_SWIPE_PAN -> R.string.vnc_input_direct_swipe
                                    VncInputMode.DIRECT_DRAG_PAN -> R.string.vnc_input_direct_drag
                                    VncInputMode.SINGLE_HANDED -> R.string.vnc_input_single
                                },
                            ),
                        )
                    }
                    IconButton(
                        onClick = {
                            scalingMode = when (scalingMode) {
                                VncScalingMode.ZOOMABLE -> VncScalingMode.FIT_TO_SCREEN
                                VncScalingMode.FIT_TO_SCREEN -> VncScalingMode.ONE_TO_ONE
                                VncScalingMode.ONE_TO_ONE -> VncScalingMode.ZOOMABLE
                            }
                            zoom = 1f
                            centerPan()
                            pokeToolbar()
                        },
                    ) {
                        Icon(
                            Icons.Filled.ZoomIn,
                            contentDescription = stringResource(R.string.vnc_scaling_cycle),
                        )
                    }
                    IconButton(onClick = { showKeyboard = !showKeyboard }) {
                        Icon(
                            Icons.Filled.Keyboard,
                            contentDescription = stringResource(R.string.vnc_soft_keyboard),
                        )
                    }
                    Box {
                        IconButton(onClick = { overflowOpen = true }) {
                            Icon(
                                Icons.Filled.MoreVert,
                                contentDescription = stringResource(R.string.action_more),
                            )
                        }
                        DropdownMenu(
                            expanded = overflowOpen,
                            onDismissRequest = { overflowOpen = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.vnc_info)) },
                                leadingIcon = { Icon(Icons.Filled.Info, contentDescription = null) },
                                onClick = {
                                    overflowOpen = false
                                    showInfo = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.vnc_fullscreen)) },
                                leadingIcon = { Icon(Icons.Filled.ZoomOutMap, contentDescription = null) },
                                onClick = {
                                    overflowOpen = false
                                    immersive = !immersive
                                },
                            )
                            if (!viewOnly) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.vnc_send_text)) },
                                    leadingIcon = { Icon(Icons.Filled.ContentPaste, contentDescription = null) },
                                    onClick = {
                                        overflowOpen = false
                                        showSendText = true
                                    },
                                )
                            }
                        }
                    }
                },
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .then(
                    if (!immersive && !toolbarVisible) Modifier.statusBarsPadding()
                    else Modifier,
                )
                .onSizeChanged { size ->
                    viewW = size.width
                    viewH = size.height
                }
                .focusRequester(focusRequester)
                .focusable()
                .onPreviewKeyEvent { event ->
                    handleHardwareKey(
                        event = event,
                        connected = connected,
                        viewOnly = viewOnly,
                        session = session,
                    )
                }
                .pointerInput(profile.id, inputMode, scalingMode, connected, viewOnly) {
                    val mode = inputMode
                    val sensMult = (profile.input.sensitivityPercent.coerceIn(25, 300) / 50f)
                    val touchSlop = 16f * density
                    val longPressMs = LONG_PRESS_MS
                    awaitEachGesture {
                        flingJob?.cancel()
                        var primaryId: PointerId? = null
                        var downPos = Offset.Zero
                        var downTime = 0L
                        var lastPos = Offset.Zero
                        var lastTapTime = 0L
                        var lastTapPos = Offset.Zero
                        var moved = false
                        var dragButton = 0
                        var panMode = false
                        var longFired = false
                        var twoActive = false
                        var twoStartTime = 0L
                        var pinchActive = false
                        var scrollActive = false
                        var pinchStartDist = 0f
                        var pinchStartZoom = 1f
                        var pinchStartScale = 1f
                        var pinchStartOffset = Offset.Zero
                        var pinchStartFocus = Offset.Zero
                        var lastCentroid = Offset.Zero
                        var scrollAccumX = 0f
                        var scrollAccumY = 0f
                        var rightDrag = false
                        var middleDrag = false
                        var thirdDown = false
                        var velX = 0f
                        var velY = 0f
                        var lastMoveTime = 0L

                        fun toRemote(pos: Offset): Pair<Int, Int> {
                            val s = curScale.coerceAtLeast(0.01f)
                            val rx = ((pos.x - curOffsetX) / s).roundToInt()
                                .coerceIn(0, (curDeskW - 1).coerceAtLeast(0))
                            val ry = ((pos.y - curOffsetY) / s).roundToInt()
                                .coerceIn(0, (curDeskH - 1).coerceAtLeast(0))
                            return rx to ry
                        }

                        fun accel(delta: Float): Float {
                            val sign = if (delta >= 0) 1f else -1f
                            var d = abs(delta)
                            d = when {
                                d <= 15f -> d * 0.75f
                                d <= 70f -> d * d / 20f
                                else -> d * 4.5f
                            }
                            return sign * d
                        }

                        fun moveRelative(dxPx: Float, dyPx: Float, mask: Int) {
                            if (viewOnly) return
                            val zf = cbrt(curZoomFactor.toDouble()).toFloat()
                            val ddx = accel(dxPx * sensMult / density * zf)
                            val ddy = accel(dyPx * sensMult / density * zf)
                            cursorX = (cursorX + ddx).coerceIn(0f, (curDeskW - 1).toFloat())
                            cursorY = (cursorY + ddy).coerceIn(0f, (curDeskH - 1).toFloat())
                            session.sendPointer(cursorX.roundToInt(), cursorY.roundToInt(), mask)
                            // Keep the pointer visible: auto-pan when zoomed (bVNC
                            // movePanToMakePointerVisible).
                            if (scalingMode == VncScalingMode.ZOOMABLE && curZoomFactor > 1.01f) {
                                val s = curScale
                                val visL = -curOffsetX / s
                                val visR = (curViewW - curOffsetX) / s
                                val visT = -curOffsetY / s
                                val visB = (curViewH - curOffsetY) / s
                                val insetX = (visR - visL) * 0.08f
                                val insetY = (visB - visT) * 0.08f
                                if (cursorX < visL + insetX) {
                                    offsetX += (visL + insetX - cursorX) * s
                                } else if (cursorX > visR - insetX) {
                                    offsetX -= (cursorX - (visR - insetX)) * s
                                }
                                if (cursorY < visT + insetY) {
                                    offsetY += (visT + insetY - cursorY) * s
                                } else if (cursorY > visB - insetY) {
                                    offsetY -= (cursorY - (visB - insetY)) * s
                                }
                                clampPan()
                            }
                        }

                        fun moveAbsolute(pos: Offset, mask: Int) {
                            val (rx, ry) = toRemote(pos)
                            cursorX = rx.toFloat()
                            cursorY = ry.toFloat()
                            if (!viewOnly) session.sendPointer(rx, ry, mask)
                        }

                        fun sendWheel(down: Boolean, horizontal: Boolean = false) {
                            if (viewOnly) return
                            val rx = cursorX.roundToInt().coerceIn(0, (curDeskW - 1).coerceAtLeast(0))
                            val ry = cursorY.roundToInt().coerceIn(0, (curDeskH - 1).coerceAtLeast(0))
                            val mask = when {
                                horizontal && down -> BTN_WHEEL_RIGHT
                                horizontal -> BTN_WHEEL_LEFT
                                down -> BTN_WHEEL_DOWN
                                else -> BTN_WHEEL_UP
                            }
                            session.sendPointer(rx, ry, mask)
                            session.sendPointer(rx, ry, 0)
                        }

                        fun fireClick(button: Int, useCursor: Boolean, pos: Offset) {
                            if (viewOnly) return
                            val (rx, ry) = if (useCursor || mode == VncInputMode.TOUCHPAD) {
                                cursorX.roundToInt() to cursorY.roundToInt()
                            } else {
                                toRemote(pos)
                            }
                            cursorX = rx.toFloat()
                            cursorY = ry.toFloat()
                            session.sendPointer(rx, ry, button)
                            session.sendPointer(rx, ry, 0)
                        }

                        fun releaseDrag() {
                            if (dragButton != 0 && !viewOnly) {
                                session.sendPointer(
                                    cursorX.roundToInt(), cursorY.roundToInt(), 0,
                                )
                            }
                            dragButton = 0
                            rightDrag = false
                            middleDrag = false
                        }

                        val first = awaitFirstDown(requireUnconsumed = false)
                        pokeToolbar()

                        if (first.type == PointerType.Mouse) {
                            // --- Real mouse: absolute, buttons, wheel ---
                            var mouseDown = false
                            moveAbsolute(first.position, 0)
                            first.consume()
                            while (true) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull() ?: continue
                                if (ev.type == PointerEventType.Scroll) {
                                    val d = ch.scrollDelta
                                    val stepsY = d.y.roundToInt()
                                    val stepsX = d.x.roundToInt()
                                    repeat(abs(stepsY).coerceIn(1, 5)) {
                                        sendWheel(down = d.y > 0)
                                    }
                                    if (stepsX != 0) {
                                        repeat(abs(stepsX).coerceIn(1, 5)) {
                                            sendWheel(down = d.x > 0, horizontal = true)
                                        }
                                    }
                                    ch.consume()
                                    continue
                                }
                                val mask = when {
                                    ev.buttons.isPrimaryPressed -> BTN_LEFT
                                    ev.buttons.isSecondaryPressed -> BTN_RIGHT
                                    ev.buttons.isTertiaryPressed -> BTN_MIDDLE
                                    else -> 0
                                }
                                if (ch.changedToDown()) mouseDown = true
                                if (ch.changedToUp()) mouseDown = false
                                if (ch.pressed || !ch.changedToUp()) {
                                    moveAbsolute(ch.position, if (mouseDown) mask else 0)
                                }
                                ch.consume()
                                if (ch.changedToUp() && !ch.pressed) break
                            }
                            return@awaitEachGesture
                        }

                        // --- Touch / stylus ---
                        primaryId = first.id
                        downPos = first.position
                        downTime = first.uptimeMillis
                        lastPos = first.position
                        lastMoveTime = first.uptimeMillis
                        if (mode != VncInputMode.TOUCHPAD) moveAbsolute(first.position, 0)
                        first.consume()

                        while (true) {
                            val event = withTimeoutOrNull(100) { awaitPointerEvent() }
                            if (event == null) {
                                val nowMs = System.currentTimeMillis()
                                if (primaryId != null && !moved && !longFired && !twoActive &&
                                    dragButton == 0 && !panMode &&
                                    nowMs - downTime >= longPressMs
                                ) {
                                    longFired = true
                                    when (mode) {
                                        VncInputMode.SINGLE_HANDED -> {
                                            clusterPos = downPos
                                            clusterVisible = true
                                            singleAction = SingleAction.NONE
                                        }
                                        VncInputMode.DIRECT_DRAG_PAN -> {
                                            if (scalingMode == VncScalingMode.ZOOMABLE && curZoomFactor > 1.01f) {
                                                panMode = true
                                                vibrateShort()
                                            } else if (!viewOnly) {
                                                dragButton = BTN_LEFT
                                                vibrateShort()
                                                session.sendPointer(
                                                    cursorX.roundToInt(), cursorY.roundToInt(), BTN_LEFT,
                                                )
                                            }
                                        }
                                        else -> {
                                            if (!viewOnly) {
                                                dragButton = BTN_LEFT
                                                vibrateShort()
                                                session.sendPointer(
                                                    cursorX.roundToInt(), cursorY.roundToInt(), BTN_LEFT,
                                                )
                                            }
                                        }
                                    }
                                }
                                continue
                            }
                            val changes = event.changes
                            val pressed = changes.filter { it.pressed }

                            // Third finger: middle click + drag.
                            if (pressed.size >= 3 && !middleDrag) {
                                thirdDown = true
                                releaseDrag()
                                dragButton = BTN_MIDDLE
                                middleDrag = true
                                if (!viewOnly) {
                                    session.sendPointer(
                                        cursorX.roundToInt(), cursorY.roundToInt(), BTN_MIDDLE,
                                    )
                                }
                                changes.forEach { it.consume() }
                                continue
                            }

                            if (pressed.size >= 2) {
                                if (!twoActive) {
                                    twoActive = true
                                    pinchActive = false
                                    scrollActive = false
                                    twoStartTime = downTime
                                    pinchStartDist = distanceBetween(pressed[0].position, pressed[1].position)
                                    pinchStartZoom = zoom
                                    pinchStartScale = curScale
                                    pinchStartOffset = Offset(curOffsetX, curOffsetY)
                                    pinchStartFocus = centroidOf(pressed)
                                    lastCentroid = pinchStartFocus
                                    scrollAccumX = 0f
                                    scrollAccumY = 0f
                                    if (dragButton != 0) releaseDrag()
                                    panMode = false
                                }
                                val centroid = centroidOf(pressed)
                                val dist = distanceBetween(pressed[0].position, pressed[1].position)
                                val delta = centroid - lastCentroid
                                val fromStart = centroid - pinchStartFocus
                                if (!pinchActive && pinchStartDist > 0f &&
                                    abs(dist / pinchStartDist - 1f) > 0.08f &&
                                    scalingMode == VncScalingMode.ZOOMABLE
                                ) {
                                    pinchActive = true
                                }
                                if (pinchActive) {
                                    val newZoom = (pinchStartZoom * dist / pinchStartDist)
                                        .coerceIn(1f, 8f)
                                    zoom = newZoom
                                    val ratio = ((curFitScale * newZoom) / pinchStartScale)
                                    offsetX = centroid.x - (pinchStartFocus.x - pinchStartOffset.x) * ratio
                                    offsetY = centroid.y - (pinchStartFocus.y - pinchStartOffset.y) * ratio
                                    clampPan()
                                } else {
                                    val totalMove = sqrt(fromStart.x * fromStart.x + fromStart.y * fromStart.y)
                                    if (!scrollActive && totalMove > touchSlop * 1.5f) {
                                        scrollActive = true
                                    }
                                    if (scrollActive) {
                                        val zoomed = curZoomFactor > 1.01f
                                        val panByDrag = when (mode) {
                                            VncInputMode.TOUCHPAD,
                                            VncInputMode.DIRECT_DRAG_PAN -> zoomed
                                            else -> false
                                        }
                                        if (panByDrag) {
                                            offsetX += delta.x
                                            offsetY += delta.y
                                            clampPan()
                                        } else {
                                            scrollAccumX += delta.x
                                            scrollAccumY += delta.y
                                            while (scrollAccumY > 48f) { scrollAccumY -= 48f; sendWheel(down = true) }
                                            while (scrollAccumY < -48f) { scrollAccumY += 48f; sendWheel(down = false) }
                                            while (scrollAccumX > 48f) { scrollAccumX -= 48f; sendWheel(down = true, horizontal = true) }
                                            while (scrollAccumX < -48f) { scrollAccumX += 48f; sendWheel(down = false, horizontal = true) }
                                        }
                                    }
                                }
                                lastCentroid = centroid
                                changes.forEach { it.consume() }
                                continue
                            }

                            if (twoActive) {
                                // One finger lifted: maybe a second-finger tap = right click.
                                val liftedAt = System.currentTimeMillis()
                                if (!pinchActive && !scrollActive && !thirdDown && !middleDrag &&
                                    liftedAt - twoStartTime < 400
                                ) {
                                    if (!viewOnly) {
                                        val rx = cursorX.roundToInt()
                                        val ry = cursorY.roundToInt()
                                        session.sendPointer(rx, ry, BTN_RIGHT)
                                        dragButton = BTN_RIGHT
                                        rightDrag = true
                                    }
                                }
                                twoActive = false
                                thirdDown = false
                                val remaining = pressed.firstOrNull()
                                if (remaining != null) {
                                    primaryId = remaining.id
                                    downPos = remaining.position
                                    downTime = remaining.uptimeMillis
                                    lastPos = remaining.position
                                    moved = true // remainder is a drag, not a tap
                                } else {
                                    primaryId = null
                                    releaseDrag()
                                }
                                changes.forEach { it.consume() }
                                continue
                            }

                            val change = changes.firstOrNull { it.id == primaryId }
                                ?: changes.firstOrNull() ?: continue

                            if (change.changedToUp()) {
                                val upTime = change.uptimeMillis
                                when {
                                    panMode -> {
                                        panMode = false
                                    }
                                    dragButton != 0 -> {
                                        if (mode == VncInputMode.TOUCHPAD && !viewOnly) {
                                            moveRelative(change.position.x - lastPos.x, change.position.y - lastPos.y, dragButton)
                                        }
                                        releaseDrag()
                                    }
                                    clusterVisible -> {
                                        // Cluster overlays the next drag; a plain
                                        // release without choosing cancels it below.
                                        singleAction = SingleAction.NONE
                                    }
                                    !moved && !longFired -> {
                                        // Tap (with double-tap detection).
                                        val isDouble = upTime - lastTapTime < DOUBLE_TAP_MS &&
                                            distanceBetween(change.position, lastTapPos) < 48f * density
                                        fireClick(BTN_LEFT, mode == VncInputMode.TOUCHPAD, change.position)
                                        if (isDouble) {
                                            fireClick(BTN_LEFT, mode == VncInputMode.TOUCHPAD, change.position)
                                        }
                                        lastTapTime = upTime
                                        lastTapPos = change.position
                                    }
                                    mode == VncInputMode.DIRECT_SWIPE_PAN &&
                                        scalingMode == VncScalingMode.ZOOMABLE && curZoomFactor > 1.01f -> {
                                        // Fling pan with decay.
                                        val dt = (upTime - lastMoveTime).coerceAtLeast(1L).toFloat()
                                        var vx = velX / dt * 16f
                                        var vy = velY / dt * 16f
                                        if (sqrt(vx * vx + vy * vy) > 24f) {
                                            flingJob = scope.launch {
                                                while (sqrt(vx * vx + vy * vy) > 2f) {
                                                    offsetX += vx
                                                    offsetY += vy
                                                    clampPan()
                                                    vx *= 0.94f
                                                    vy *= 0.94f
                                                    delay(16)
                                                }
                                            }
                                        }
                                    }
                                    else -> Unit
                                }
                                primaryId = null
                                moved = false
                                longFired = false
                                panMode = false
                                if (dragButton != 0) releaseDrag()
                                lastPos = change.position
                                change.consume()
                                continue
                            }
                            if (!change.pressed) continue
                            if (change.isOutOfBounds(size)) continue

                            // --- single-finger move ---
                            val nowMs = change.uptimeMillis
                            val dtMove = (nowMs - lastMoveTime).coerceAtLeast(1L)
                            velX = change.position.x - lastPos.x
                            velY = change.position.y - lastPos.y
                            lastMoveTime = nowMs
                            val distFromDown = distanceBetween(change.position, downPos)
                            if (!moved && distFromDown > touchSlop) moved = true

                            if (!toolbarVisible) pokeToolbar()
                            if (panMode) {
                                offsetX += change.position.x - lastPos.x
                                offsetY += change.position.y - lastPos.y
                                clampPan()
                            } else if (mode == VncInputMode.SINGLE_HANDED && singleAction != SingleAction.NONE) {
                                when (singleAction) {
                                    SingleAction.LEFT_DRAG -> { dragButton = BTN_LEFT; moveAbsolute(change.position, BTN_LEFT) }
                                    SingleAction.RIGHT_DRAG -> { dragButton = BTN_RIGHT; moveAbsolute(change.position, BTN_RIGHT) }
                                    SingleAction.MIDDLE_DRAG -> { dragButton = BTN_MIDDLE; moveAbsolute(change.position, BTN_MIDDLE) }
                                    SingleAction.SCROLL -> {
                                        scrollAccumY += change.position.y - lastPos.y
                                        scrollAccumX += change.position.x - lastPos.x
                                        moveAbsolute(change.position, 0)
                                        while (scrollAccumY > 48f) { scrollAccumY -= 48f; sendWheel(down = true) }
                                        while (scrollAccumY < -48f) { scrollAccumY += 48f; sendWheel(down = false) }
                                    }
                                    SingleAction.ZOOM -> {
                                        if (scalingMode == VncScalingMode.ZOOMABLE) {
                                            val dy = singleZoomStartY - change.position.y
                                            zoom = (singleZoomStartScale * (1f + dy / 600f)).coerceIn(1f, 8f)
                                            clampPan()
                                        }
                                    }
                                    SingleAction.NONE -> moveAbsolute(change.position, 0)
                                }
                            } else if (dragButton != 0) {
                                if (mode == VncInputMode.TOUCHPAD) {
                                    moveRelative(change.position.x - lastPos.x, change.position.y - lastPos.y, dragButton)
                                } else {
                                    moveAbsolute(change.position, dragButton)
                                }
                            } else if (longFired && mode == VncInputMode.SINGLE_HANDED) {
                                // waiting for cluster choice; ignore movement
                            } else if (mode == VncInputMode.TOUCHPAD) {
                                if (moved) {
                                    moveRelative(change.position.x - lastPos.x, change.position.y - lastPos.y, 0)
                                }
                            } else {
                                moveAbsolute(change.position, 0)
                            }
                            if (singleAction == SingleAction.ZOOM && change.position.y == lastPos.y) {
                                singleZoomStartY = change.position.y
                                singleZoomStartScale = zoom
                            }
                            lastPos = change.position
                            change.consume()
                        }
                    }
                },
        ) {
            val fb = framebuffer
            if (fb != null && connected) {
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
                    // Cursor indicator at the last pointer position.
                    val dotX = offsetX + cursorX * scale
                    val dotY = offsetY + cursorY * scale
                    if (dotX in 0f..size.width && dotY in 0f..size.height) {
                        drawCircle(
                            color = Color.White,
                            radius = 5f,
                            center = Offset(dotX, dotY),
                        )
                        drawCircle(
                            color = Color.Red,
                            radius = 2.5f,
                            center = Offset(dotX, dotY),
                        )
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
                                    if (uiState.reconnectAttempt > 0) R.string.vnc_reconnecting
                                    else R.string.vnc_connecting,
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

            // Single-handed action cluster (bVNC SINGLE_HANDED_MODE).
            if (clusterVisible && inputMode == VncInputMode.SINGLE_HANDED) {
                val cx = clusterPos.x.roundToInt().coerceIn(0, viewW)
                val cy = clusterPos.y.roundToInt().coerceIn(0, viewH)
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                    modifier = Modifier
                        .offset { IntOffset(cx - 90.dp.roundToPx(), (cy - 140.dp.roundToPx()).coerceAtLeast(0)) }
                        .width(180.dp),
                ) {
                    Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SingleActionRow(stringResource(R.string.vnc_single_left)) {
                            singleAction = SingleAction.LEFT_DRAG
                            clusterVisible = false
                            if (!viewOnly) sendPointerDownAtCursor(BTN_LEFT)
                        }
                        SingleActionRow(stringResource(R.string.vnc_single_right)) {
                            singleAction = SingleAction.RIGHT_DRAG
                            clusterVisible = false
                            if (!viewOnly) sendPointerDownAtCursor(BTN_RIGHT)
                        }
                        SingleActionRow(stringResource(R.string.vnc_single_middle)) {
                            singleAction = SingleAction.MIDDLE_DRAG
                            clusterVisible = false
                            if (!viewOnly) sendPointerDownAtCursor(BTN_MIDDLE)
                        }
                        SingleActionRow(stringResource(R.string.vnc_single_scroll)) {
                            singleAction = SingleAction.SCROLL
                            clusterVisible = false
                            singleZoomStartY = clusterPos.y
                            singleZoomStartScale = zoom
                        }
                        SingleActionRow(stringResource(R.string.vnc_single_zoom)) {
                            singleAction = SingleAction.ZOOM
                            clusterVisible = false
                            singleZoomStartY = clusterPos.y
                            singleZoomStartScale = zoom
                        }
                        SingleActionRow(stringResource(R.string.vnc_single_cancel)) {
                            singleAction = SingleAction.NONE
                            clusterVisible = false
                        }
                    }
                }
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

        if (connected && showExtendedKeys && !immersive) {
            ExtendedKeysPager(
                stickyCtrl = stickyCtrl, stickyAlt = stickyAlt,
                stickyShift = stickyShift, stickyMeta = stickyMeta,
                lockedCtrl = lockedCtrl, lockedAlt = lockedAlt,
                lockedShift = lockedShift, lockedMeta = lockedMeta,
                onToggleCtrl = { stickyCtrl = !stickyCtrl },
                onLongCtrl = { lockedCtrl = !lockedCtrl; if (lockedCtrl) stickyCtrl = true },
                onToggleAlt = { stickyAlt = !stickyAlt },
                onLongAlt = { lockedAlt = !lockedAlt; if (lockedAlt) stickyAlt = true },
                onToggleShift = { stickyShift = !stickyShift },
                onLongShift = { lockedShift = !lockedShift; if (lockedShift) stickyShift = true },
                onToggleMeta = { stickyMeta = !stickyMeta },
                onLongMeta = { lockedMeta = !lockedMeta; if (lockedMeta) stickyMeta = true },
                onKey = { keysym -> tapWithModifiers(keysym) },
                onCombo = {
                    if (!viewOnly) {
                        session.sendKey(VncKeys.XK_CONTROL_L, true)
                        session.sendKey(VncKeys.XK_ALT_L, true)
                        session.tapKey(VncKeys.XK_DELETE)
                        session.sendKey(VncKeys.XK_ALT_L, false)
                        session.sendKey(VncKeys.XK_CONTROL_L, false)
                    }
                },
                onText = { showSendText = true },
                onHide = { showExtendedKeys = false },
            )
        } else if (connected && !showExtendedKeys && !immersive) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = { showExtendedKeys = true }) {
                        Text(stringResource(R.string.vnc_extra_keys_show))
                    }
                }
            }
        }

        if (showKeyboard && connected) {
            SoftKeyboardField(
                value = textFieldValue,
                onValueChange = { newValue ->
                    val appended = newValue.removePrefix(textFieldValue)
                    val removed = textFieldValue.removePrefix(newValue)
                    when {
                        appended.isNotEmpty() && !viewOnly -> session.sendText(appended)
                        removed.isNotEmpty() && !viewOnly -> repeat(removed.length) {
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
                    Text(uiState.tlsFingerprint, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = { session.answerTlsPrompt(true) }) {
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

    if (showInfo) {
        AlertDialog(
            onDismissRequest = { showInfo = false },
            title = { Text(profile.tileLabel) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    InfoRow(stringResource(R.string.vnc_info_host), "${profile.host}:${profile.port}")
                    InfoRow(stringResource(R.string.vnc_info_server), uiState.serverName)
                    InfoRow(stringResource(R.string.vnc_info_security), uiState.securityLabel)
                    InfoRow(
                        stringResource(R.string.vnc_info_size),
                        "${uiState.desktopWidth}×${uiState.desktopHeight}",
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showInfo = false }) {
                    Text(stringResource(R.string.action_close))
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
                    modifier = Modifier.fillMaxWidth().imePadding(),
                    singleLine = false,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (!viewOnly) session.sendText(draft)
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

@Composable
private fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(110.dp),
        )
        Text(text = value, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SingleActionRow(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Text(label)
    }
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ExtendedKeysPager(
    stickyCtrl: Boolean,
    stickyAlt: Boolean,
    stickyShift: Boolean,
    stickyMeta: Boolean,
    lockedCtrl: Boolean,
    lockedAlt: Boolean,
    lockedShift: Boolean,
    lockedMeta: Boolean,
    onToggleCtrl: () -> Unit,
    onLongCtrl: () -> Unit,
    onToggleAlt: () -> Unit,
    onLongAlt: () -> Unit,
    onToggleShift: () -> Unit,
    onLongShift: () -> Unit,
    onToggleMeta: () -> Unit,
    onLongMeta: () -> Unit,
    onKey: (Int) -> Unit,
    onCombo: () -> Unit,
    onText: () -> Unit,
    onHide: () -> Unit,
) {
    val pagerState = rememberPagerState(pageCount = { 5 })
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            HorizontalPager(state = pagerState, modifier = Modifier.fillMaxWidth()) { page ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    when (page) {
                        0 -> {
                            KeyChip("Esc", VncKeys.XK_ESCAPE, onKey, Modifier.weight(1f))
                            KeyChip("Tab", VncKeys.XK_TAB, onKey, Modifier.weight(1f))
                            ToggleChip("Ctrl", stickyCtrl, lockedCtrl, onToggleCtrl, onLongCtrl, Modifier.weight(1f))
                            ToggleChip("Alt", stickyAlt, lockedAlt, onToggleAlt, onLongAlt, Modifier.weight(1f))
                            ToggleChip("Shift", stickyShift, lockedShift, onToggleShift, onLongShift, Modifier.weight(1f))
                            ToggleChip("Super", stickyMeta, lockedMeta, onToggleMeta, onLongMeta, Modifier.weight(1f))
                        }
                        1 -> {
                            KeyChip("Del", VncKeys.XK_BACKSPACE, onKey, Modifier.weight(1f))
                            KeyChip("Ins", VncKeys.XK_INSERT, onKey, Modifier.weight(1f))
                            KeyChip("Home", VncKeys.XK_HOME, onKey, Modifier.weight(1f))
                            KeyChip("End", VncKeys.XK_END, onKey, Modifier.weight(1f))
                            KeyChip("PgUp", VncKeys.XK_PRIOR, onKey, Modifier.weight(1f))
                            KeyChip("PgDn", VncKeys.XK_NEXT, onKey, Modifier.weight(1f))
                        }
                        2 -> {
                            KeyChip("←", VncKeys.XK_LEFT, onKey, Modifier.weight(1f))
                            KeyChip("↑", VncKeys.XK_UP, onKey, Modifier.weight(1f))
                            KeyChip("↓", VncKeys.XK_DOWN, onKey, Modifier.weight(1f))
                            KeyChip("→", VncKeys.XK_RIGHT, onKey, Modifier.weight(1f))
                            KeyChip("F1", VncKeys.FUNCTION_KEYS[0], onKey, Modifier.weight(1f))
                            KeyChip("F2", VncKeys.FUNCTION_KEYS[1], onKey, Modifier.weight(1f))
                        }
                        3 -> {
                            for (i in 3..8) {
                                KeyChip("F$i", VncKeys.FUNCTION_KEYS[i - 1], onKey, Modifier.weight(1f))
                            }
                        }
                        else -> {
                            for (i in 9..12) {
                                KeyChip("F$i", VncKeys.FUNCTION_KEYS[i - 1], onKey, Modifier.weight(1f))
                            }
                            TextButton(onClick = onCombo, modifier = Modifier.weight(1f)) { Text("⌃⌥⌦") }
                            TextButton(onClick = onText, modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.vnc_send_text))
                            }
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(5) { index ->
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 3.dp)
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(
                                if (pagerState.currentPage == index) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                },
                            ),
                    )
                }
                Spacer(Modifier.width(12.dp))
                TextButton(onClick = onHide) {
                    Text(stringResource(R.string.vnc_extra_keys_hide))
                }
            }
        }
    }
}

@Composable
private fun KeyChip(label: String, keysym: Int, onKey: (Int) -> Unit, modifier: Modifier = Modifier) {
    OutlinedButton(
        onClick = { onKey(keysym) },
        modifier = modifier.heightIn(min = 40.dp),
        shape = RoundedCornerShape(10.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 4.dp),
    ) {
        Text(label, maxLines = 1, fontSize = 13.sp)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ToggleChip(
    label: String,
    active: Boolean,
    locked: Boolean,
    onToggle: () -> Unit,
    onLong: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = if (active) MaterialTheme.colorScheme.primary else Color.Transparent
    val fg = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
            .heightIn(min = 40.dp)
            .combinedClickable(onClick = onToggle, onLongClick = onLong)
            .padding(horizontal = 6.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label + if (locked) " 🔒" else "", color = fg, maxLines = 1, fontSize = 13.sp)
    }
}

private fun distanceBetween(a: Offset, b: Offset): Float {
    val dx = a.x - b.x
    val dy = a.y - b.y
    return sqrt(dx * dx + dy * dy)
}

private fun centroidOf(changes: List<androidx.compose.ui.input.pointer.PointerInputChange>): Offset {
    var x = 0f
    var y = 0f
    changes.forEach { x += it.position.x; y += it.position.y }
    val n = changes.size.coerceAtLeast(1)
    return Offset(x / n, y / n)
}

/**
 * Hardware keyboard forwarding (bVNC RemoteVncKeyboard parity):
 * modifiers are sent as their own down/up events and stripped from the
 * decoded character; Shift is kept for characters but wrapped around
 * non-printable keys; scan-code fallback for KEYCODE_UNKNOWN keyboards;
 * D-pad centre acts as Ctrl; multiple characters from one event are sent
 * as individual taps.
 */
private fun handleHardwareKey(
    event: androidx.compose.ui.input.key.KeyEvent,
    connected: Boolean,
    viewOnly: Boolean,
    session: VncSession,
): Boolean {
    if (!connected || viewOnly) return false
    val native = event.nativeKeyEvent
    val keyCode = native.keyCode
    if (keyCode == AndroidKeyEvent.KEYCODE_BACK) return false
    if (keyCode == AndroidKeyEvent.KEYCODE_VOLUME_UP ||
        keyCode == AndroidKeyEvent.KEYCODE_VOLUME_DOWN
    ) {
        return false
    }
    if (keyCode == AndroidKeyEvent.KEYCODE_MENU) return true

    val down = native.action == AndroidKeyEvent.ACTION_DOWN
    val up = native.action == AndroidKeyEvent.ACTION_UP
    if (!down && !up) return false

    val metaState = native.metaState
    val hasCtrl = metaState and AndroidKeyEvent.META_CTRL_MASK != 0
    val hasAlt = metaState and AndroidKeyEvent.META_ALT_MASK != 0
    val hasMeta = metaState and AndroidKeyEvent.META_META_MASK != 0
    val hasShift = metaState and AndroidKeyEvent.META_SHIFT_MASK != 0

    // D-pad centre acts as Ctrl (bVNC).
    if (keyCode == AndroidKeyEvent.KEYCODE_DPAD_CENTER) {
        session.sendKey(VncKeys.XK_CONTROL_L, down)
        return true
    }

    // Modifier keys themselves always forward as down/up.
    val modifierKeysym = VncKeys.keysymForKeyCode(keyCode)
    if (VncKeys.isModifierKeyCode(keyCode) && modifierKeysym != null) {
        session.sendKey(modifierKeysym, down)
        return true
    }

    val modifierHeld = hasCtrl || hasAlt || hasMeta

    // Multiple characters in one event (KEYCODE_UNKNOWN keyboards).
    val characters = native.characters
    if (down && !characters.isNullOrEmpty() && keyCode == 0) {
        for (ch in characters) {
            val keysym = VncKeys.keysymForChar(ch) ?: continue
            session.tapKey(keysym)
        }
        return true
    }

    val isNonPrintable = keyCode !in 29..54 && keyCode !in 7..16 && keyCode != 62

    val keysym = when {
        modifierHeld -> {
            VncKeys.keysymForKeyCode(keyCode)
                ?: runCatching {
                    native.getUnicodeChar(metaState and AndroidKeyEvent.META_SHIFT_MASK)
                }.getOrNull()
                    ?.takeIf { it != 0 }
                    ?.let { VncKeys.unicodeToKeysym(it) }
                ?: VncKeys.keysymForScanCode(native.scanCode)
        }
        hasShift && isNonPrintable -> VncKeys.keysymForKeyCode(keyCode)
            ?: VncKeys.keysymForScanCode(native.scanCode)
        else -> {
            val unicode = native.unicodeChar ?: 0
            if (unicode != 0) {
                VncKeys.unicodeToKeysym(unicode)
            } else {
                VncKeys.keysymForKeyCode(keyCode)
                    ?: VncKeys.keysymForScanCode(native.scanCode)
            }
        }
    } ?: return false

    val wrapShift = hasShift && isNonPrintable && !modifierHeld
    if (down) {
        if (wrapShift) session.sendKey(VncKeys.XK_SHIFT_L, true)
        session.sendKey(keysym, true)
    } else {
        session.sendKey(keysym, false)
        if (wrapShift) session.sendKey(VncKeys.XK_SHIFT_L, false)
    }
    return true
}
