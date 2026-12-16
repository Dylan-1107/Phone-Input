package app.phoneinput.android

import app.phoneinput.android.stream.LinkState
import app.phoneinput.android.stream.StreamUiState
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** 旧版列表中也有失败的尝试。只认成功记录，Wi-Fi 地址被删除或改写后不再自动连接。 */
internal fun lastSuccessfulHost(key: String?, bluetoothName: String?, saved: List<Host>): Host? = when {
    key == null -> null
    key == Host.Usb.key -> Host.Usb
    bluetoothName != null && key.startsWith("bt:") -> Host.bluetooth(bluetoothName, key.removePrefix("bt:"))
    else -> saved.firstOrNull { it.key == key }
}

/** 仅合并自动握手的错误。手动连接、已接通后断线的原始提示继续保留。 */
internal fun StreamUiState.afterDisconnect(error: String?, deviceNotFound: Boolean = false): StreamUiState {
    val missing = deviceNotFound || (automatic && link == LinkState.Connecting && error != null)
    return StreamUiState(lastError = error.takeUnless { missing }, deviceNotFound = missing)
}

/** 仅在首次握手期间观察。会话切换、主动取消或服务退出后，旧计时器无权处理新连接。 */
internal suspend fun observeFirstConnection(
    state: StateFlow<StreamUiState>,
    start: StreamUiState,
    onConnected: (Host) -> Unit,
    onTimeout: () -> Unit,
    timeoutMs: Long = if (start.host?.remoteOffice == true) 15_000L else 5_000L,
) {
    val host = start.host ?: return
    fun sameAttempt(current: StreamUiState) = current.host === host && current.startedAtMs == start.startedAtMs &&
        current.automatic == start.automatic
    suspend fun awaitAnswer() = state.first { !sameAttempt(it) || it.link != LinkState.Connecting }

    // 超时边界再取一次最新状态，避免把已经接通的会话关掉。
    val result = if (start.automatic) withTimeoutOrNull(timeoutMs) { awaitAnswer() } ?: state.value else awaitAnswer()
    if (!sameAttempt(result)) return
    when (result.link) {
        LinkState.Live, LinkState.Standby -> onConnected(host)
        LinkState.Connecting -> onTimeout()
        else -> Unit
    }
}
