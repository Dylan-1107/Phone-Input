package app.phoneinput.android.stream

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.phoneinput.protocol.InputAccess
import app.phoneinput.protocol.Packet
import app.phoneinput.protocol.QuickKind
import app.phoneinput.protocol.QuickStatus
import app.phoneinput.secure.QuickSignature
import app.phoneinput.secure.accepts
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.ProviderException
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 私钥留在 Android Keystore。旧手机无法签名时仍可用原有鼠标和麦克风。 */
internal object PhoneIdentity {
    private const val ALIAS = "phoneinput-quick-v1"
    val keys: KeyPair? by lazy {
        try {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val key = store.getKey(ALIAS, null) as? PrivateKey
            if (key != null) KeyPair(store.getCertificate(ALIAS).publicKey, key)
            else KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256).build())
            }.generateKeyPair()
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: ProviderException) {
            null
        } catch (_: IOException) {
            null
        }
    }
    val id: String? by lazy { keys?.let { QuickSignature.identity(it.public.encoded) } }
}

/** 同一连接按顺序发出。断线或撤权唤醒等待方，不能把排队中的操作送给下一台电脑。 */
internal object QuickChannel {
    private class Grant(val link: Link, val session: Int, val nonce: Long) {
        var requestId = 0L
        var reply: CompletableDeferred<Packet.QuickReply>? = null
    }
    private var grant: Grant? = null
    private var nextId = 1L
    private val serial = Mutex()

    @Synchronized
    fun control(link: Link, p: Packet.InputState) {
        val old = grant
        if (p.access == InputAccess.Allowed && old?.link === link && old.session == p.sessionId && old.nonce == p.quickNonce) return
        clear(QuickStatus.Denied)
        if (p.access == InputAccess.Allowed) grant = Grant(link, p.sessionId, p.quickNonce)
    }

    @Synchronized
    fun clear(status: QuickStatus = QuickStatus.Disconnected) {
        grant?.let { it.reply?.complete(Packet.QuickReply(it.session, it.requestId, status)) }
        grant = null
    }

    @Synchronized
    fun receive(link: Link, p: Packet.QuickReply) {
        val g = grant ?: return
        if (g.link === link && p.sessionId == g.session && p.requestId == g.requestId) g.reply?.complete(p)
    }

    suspend fun run(kind: QuickKind, argument: String): Packet.QuickReply {
        val start = StreamController.state.value
        fun failure(status: QuickStatus) = Packet.QuickReply(0, 0, status)
        if (start.link != LinkState.Live && start.link != LinkState.Standby) return failure(QuickStatus.Disconnected)
        // 已信任的手机在新会话首次点按时，等电脑返回已有授权。需要人工确认时不代为补执行。
        val state = if (start.inputAccess == null) {
            InputChannel.ask()
            withTimeoutOrNull(1_500) {
                StreamController.state.first { it.inputAccess != null || it.startedAtMs != start.startedAtMs }
            } ?: return failure(QuickStatus.Waiting)
        } else start
        if (state.startedAtMs != start.startedAtMs || state.host !== start.host) return failure(QuickStatus.Disconnected)
        if (state.inputAccess != InputAccess.Allowed) {
            if (start.inputAccess != null) InputChannel.ask()
            return failure(when (state.inputAccess) {
                InputAccess.Denied -> QuickStatus.Denied
                InputAccess.Unsupported -> QuickStatus.Unsupported
                InputAccess.Unavailable -> QuickStatus.Unavailable
                else -> QuickStatus.Waiting
            })
        }
        if (!kind.accepts(argument)) return failure(QuickStatus.Invalid)
        val g = synchronized(this) { grant } ?: run {
            InputChannel.ask()
            return failure(QuickStatus.Waiting)
        }
        if (g.nonce == 0L) return failure(QuickStatus.Unsupported)
        return serial.withLock {
            val reply = CompletableDeferred<Packet.QuickReply>()
            val id = synchronized(this) {
                if (grant !== g) return failure(QuickStatus.Disconnected)
                g.reply = reply
                g.requestId = nextId++
                g.requestId
            }
            try {
                withContext(Dispatchers.IO) {
                    val keys = PhoneIdentity.keys ?: return@withContext failure(QuickStatus.SignatureFailed)
                    val packet = QuickSignature.sign(keys, g.nonce, g.session, id, kind, argument)
                    // 丢包只重传同一个带签名的请求，电脑重发缓存的回执。
                    for (wait in longArrayOf(250, 750, 2_000, 3_000, 1_000)) {
                        if (!reply.isCompleted) g.link.send(packet)
                        withTimeoutOrNull(wait) { reply.await() }?.let { return@withContext it }
                    }
                    failure(QuickStatus.NoReply)
                }
            } catch (_: GeneralSecurityException) {
                failure(QuickStatus.SignatureFailed)
            } catch (_: ProviderException) {
                failure(QuickStatus.SignatureFailed)
            } finally {
                synchronized(this) { g.reply = null }
            }
        }
    }
}
