package app.phoneinput.android.ui

import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.phoneinput.android.Host
import app.phoneinput.android.screen.PcScreenClient
import app.phoneinput.android.stream.StreamController
import app.phoneinput.protocol.ControlMsg
import app.phoneinput.protocol.PreviewSpec
import app.phoneinput.protocol.ScreenWire
import app.phoneinput.ui.theme.PmColors

@Composable
internal fun ControlPreview(host: Host, deviceName: String, display: Int, fps: Int, quality: Int, modifier: Modifier) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val spec = remember(display, fps, quality) { PreviewSpec(display, fps, quality) }
    var retry by remember { mutableIntStateOf(0) }
    var client by remember(host, deviceName, spec, retry, lifecycle) { mutableStateOf<PcScreenClient?>(null) }
    DisposableEffect(host, deviceName, spec, retry, lifecycle) {
        // 后台可能停止重组，暂停事件里直接断流；从前台进入组件时也会收到 ON_RESUME。
        fun stop() {
            client?.close()
            client = null
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    val trust = StreamController.state.value.viewerTrust
                    client = PcScreenClient(host, deviceName, context, trust, spec).also { it.start() }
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
        val active = client ?: return@Box
        key(active) {
            val state by active.state.collectAsState()
            if (state.stage == PcScreenClient.Stage.Live && state.videoWidth > 0 && state.videoHeight > 0) {
                PreviewPicture(active, state)
                if (state.paused || !state.control) {
                    Text(if (state.paused) "电脑已暂停共享" else "仅查看，请在电脑上允许控制",
                        Modifier.align(Alignment.BottomCenter).background(PmColors.Surface).padding(6.dp),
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

@Composable
private fun PreviewPicture(client: PcScreenClient, state: PcScreenClient.UiState) {
    val w = state.videoWidth
    val h = state.videoHeight
    val interactive = state.control && !state.paused
    // 画面和触摸区域共用实际视频比例，留白不参与坐标换算。
    Box(Modifier.aspectRatio(w.toFloat() / h).semantics {
        contentDescription = if (interactive) "电脑预览，可点按或拖动" else "电脑预览"
    }.pointerInput(client, w, h, interactive) {
        if (!interactive) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            fun send(action: Int, point: Offset) {
                val x = (point.x * w / size.width).toInt().coerceIn(0, w - 1)
                val y = (point.y * h / size.height).toInt().coerceIn(0, h - 1)
                client.send(ControlMsg.Touch(action, x, y, w, h))
            }
            var last = down.position
            var end = ScreenWire.TOUCH_CANCEL
            send(ScreenWire.TOUCH_DOWN, last)
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (change.isConsumed) break
                    change.consume()
                    last = change.position
                    if (!change.pressed) {
                        end = ScreenWire.TOUCH_UP
                        break
                    }
                    send(ScreenWire.TOUCH_MOVE, last)
                }
            } finally {
                send(end, last)
            }
        }
    }) {
        AndroidView(modifier = Modifier.matchParentSize(), factory = { context ->
            TextureView(context).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    private var surface: Surface? = null
                    override fun onSurfaceTextureAvailable(t: SurfaceTexture, width: Int, height: Int) {
                        surface = Surface(t).also(client::setSurface)
                    }
                    override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, width: Int, height: Int) = Unit
                    override fun onSurfaceTextureUpdated(t: SurfaceTexture) = Unit
                    override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean {
                        client.setSurface(null)
                        surface?.release()
                        surface = null
                        return true
                    }
                }
            }
        })
    }
}
