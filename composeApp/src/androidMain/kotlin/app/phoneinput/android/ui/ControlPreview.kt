package app.phoneinput.android.ui

import android.view.SurfaceHolder
import android.util.Log
import android.view.Surface
import android.view.SurfaceView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.phoneinput.android.Host
import app.phoneinput.android.screen.PcScreenClient
import app.phoneinput.protocol.ControlMsg
import app.phoneinput.protocol.PreviewSpec
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntOffset
import app.phoneinput.ui.theme.PmColors
import app.phoneinput.android.stream.StreamController

internal data class PreviewMetrics(
    val renderedFps: Int = 0,
    val patchFps: Int = 0,
    val bitrateKbps: Int = 0,
    val networkRttMs: Int? = null,
)

@Composable
internal fun ControlPreview(
    host: Host,
    deviceName: String,
    spec: PreviewSpec,
    modifier: Modifier,
    onVideoSize: (Int, Int) -> Unit,
    onMetrics: (PreviewMetrics) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val reportSize by rememberUpdatedState(onVideoSize)
    val reportMetrics by rememberUpdatedState(onMetrics)
    var retry by remember { mutableIntStateOf(0) }
    var session by remember(host, deviceName, spec, retry, lifecycle) { mutableStateOf<PreviewSession?>(null) }
    DisposableEffect(host, deviceName, spec, retry, lifecycle) {
        // 后台可能停止重组，暂停事件里直接断流；从前台进入组件时也会收到 ON_RESUME。
        fun stop() {
            session?.close()
            session = null
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    val trust = StreamController.state.value.viewerTrust
                    val client = PcScreenClient(host, deviceName, context, trust, spec)
                    val rate = spec.fps.toFloat()
                    val peak = view.display?.supportedModes?.maxOfOrNull { it.refreshRate } ?: rate
                    session = PreviewSession(client, minOf(rate, peak)) { w, h -> reportSize(w, h) }
                    client.start()
                }
                Lifecycle.Event.ON_PAUSE -> stop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            stop()
        }
    }
    Box(modifier.background(PmColors.Surface), contentAlignment = Alignment.Center) {
        val active = session ?: return@Box
        key(active) {
            val state by active.client.state.collectAsState()
            SideEffect { active.syncVideo() }
            LaunchedEffect(state.renderedFps, state.patchFps, state.bitrateKbps, state.networkRttMs) {
                reportMetrics(PreviewMetrics(state.renderedFps, state.patchFps, state.bitrateKbps, state.networkRttMs))
            }
            if (state.hasPicture) {
                PreviewPicture(active, state)
                if (state.paused || !state.control) {
                    Text(if (state.paused) "电脑已暂停共享" else "仅查看，请在电脑上允许控制",
                        Modifier.align(Alignment.BottomCenter).background(ControlCard, Capsule).padding(6.dp),
                        color = PmColors.Text, fontSize = 13.sp)
                }
            } else {
                val message = when (state.stage) {
                    PcScreenClient.Stage.Waiting -> "请在电脑上核对并允许\n${state.code.chunked(3).joinToString(" ")}"
                    PcScreenClient.Stage.Ended -> state.message
                    else -> "正在连接电脑…"
                }
                Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(message, Modifier.weight(1f).verticalScroll(rememberScrollState()), color = PmColors.Text,
                        fontSize = 15.sp, textAlign = TextAlign.Center)
                    if (state.stage == PcScreenClient.Stage.Ended) {
                        TextButton(onClick = { retry++ }) { Text("重试", color = PmColors.Iris) }
                    }
                }
            }
        }
    }
}

private val PcScreenClient.UiState.hasPicture: Boolean
    get() = stage == PcScreenClient.Stage.Live && videoWidth > 0 && videoHeight > 0

@Composable
private fun PreviewPicture(
    session: PreviewSession,
    state: PcScreenClient.UiState,
) {
    val w = state.videoWidth
    val h = state.videoHeight
    val interactive = state.control && !state.paused
    // 解码器直接输出到系统显示层，画面和触控共用同一块等比区域。
    Box(Modifier.fillMaxSize().semantics {
        contentDescription = if (interactive) "电脑预览，可点按、拖动或多指操作" else "电脑预览"
    }.pointerInput(session, w, h, interactive) {
        if (!interactive) return@pointerInput
        awaitEachGesture {
            awaitFirstDown()
            try {
                while (session.sendTouches(currentEvent.changes, size)) {
                    awaitPointerEvent()
                }
            } finally {
                // 父层接管、窗口失焦、尺寸变化和离页都会中断手势。
                session.cancelTouches()
            }
        }
    }) {
        AndroidView(modifier = Modifier.matchParentSize(), factory = { context ->
            SurfaceView(context).apply {
                keepScreenOn = true
                holder.addCallback(session)
                // 异步收到尺寸时 Compose 可能只重绘局部。主动触发窗口布局，让 SurfaceView 立刻建层。
                post {
                    if (isAttachedToWindow) {
                        rootView.requestLayout()
                        rootView.invalidate()
                    }
                }
            }
        })
        if (state.patches.isNotEmpty()) {
            Canvas(Modifier.matchParentSize()) {
                state.patches.forEach { patch ->
                    drawImage(
                        patch.bitmap.asImageBitmap(),
                        dstOffset = IntOffset(patch.x * size.width.toInt() / w, patch.y * size.height.toInt() / h),
                        dstSize = IntSize(patch.width * size.width.toInt() / w, patch.height * size.height.toInt() / h),
                    )
                }
            }
        }
    }
}

/** 与一次连接同寿命；在主线程同步处理画面、触点和生命周期，暂停时不依赖下一次重组。 */
private class PreviewSession(
    val client: PcScreenClient,
    private val displayRate: Float,
    private val onVideoSize: (Int, Int) -> Unit,
) : SurfaceHolder.Callback {
    private var surface: Surface? = null
    private var renderSize = IntSize.Zero
    private var videoSize = IntSize.Zero
    private var closed = false
    private val pointerIds = LongArray(10) { -1L }
    private var touching = false

    fun syncVideo() {
        val state = client.state.value
        val size = if (!closed && surface != null && state.hasPicture && !state.paused) {
            IntSize(state.videoWidth, state.videoHeight)
        } else IntSize.Zero
        if (!state.control || size != videoSize) cancelTouches()
        if (size == videoSize) return
        videoSize = size
        onVideoSize(size.width, size.height)
        logSize()
    }

    private fun logSize() {
        if (videoSize != IntSize.Zero) {
            Log.i("FreeControl", "随心控预览 video=${videoSize.width}x${videoSize.height} render=${renderSize.width}x${renderSize.height}")
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (closed) return
        val target = holder.surface
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            // 只限制显示层的刷新请求，编码和解码仍使用用户指定的帧率。
            target.setFrameRate(displayRate, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
        }
        renderSize = IntSize(holder.surfaceFrame.width(), holder.surfaceFrame.height())
        surface = target
        client.setSurface(target)
        syncVideo()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        val newSize = IntSize(width, height)
        if (renderSize == newSize) return
        cancelTouches()
        renderSize = newSize
        logSize()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        client.setSurface(null)
        surface = null
        syncVideo()
    }

    fun close() {
        closed = true
        syncVideo()
        client.close()
    }

    fun sendTouches(changes: List<PointerInputChange>, size: IntSize): Boolean {
        val state = client.state.value
        val w = videoSize.width
        val h = videoSize.height
        if (!state.control || !state.hasPicture || state.paused || state.videoWidth != w || state.videoHeight != h ||
            size.width <= 0 || size.height <= 0 || changes.any { it.isConsumed }) return false

        // Android 指针顺序会随抬指改变。用稳定的指针 ID 占用协议槽位，直到该指抬起。
        val contacts = ArrayList<ControlMsg.Contact>(changes.size)
        for (change in changes) {
            val pointer = change.id.value
            var id = pointerIds.indexOf(pointer)
            if (!change.pressed) {
                if (id >= 0) pointerIds[id] = -1L
                continue
            }
            if (id < 0) {
                if (change.previousPressed) continue
                id = pointerIds.indexOf(-1L)
                if (id < 0) continue
                pointerIds[id] = pointer
            }
            val x = (change.position.x * w / size.width).toInt().coerceIn(0, w - 1)
            val y = (change.position.y * h / size.height).toInt().coerceIn(0, h - 1)
            contacts.add(ControlMsg.Contact(id, x, y))
        }
        if (contacts.isEmpty() && !touching) return false
        for (change in changes) change.consume()
        touching = contacts.isNotEmpty()
        // 客户端异步编码，每帧独占一份快照。正常抬起最后一指时也要发送空帧。
        client.send(ControlMsg.TouchFrame(w, h, contacts))
        return touching
    }

    fun cancelTouches() {
        if (!touching) return
        touching = false
        pointerIds.fill(-1L)
        client.send(ControlMsg.TouchFrame(videoSize.width, videoSize.height, emptyList(), cancel = true))
    }
}
