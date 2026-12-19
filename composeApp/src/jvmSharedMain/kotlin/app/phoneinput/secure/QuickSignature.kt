package app.phoneinput.secure

import app.phoneinput.protocol.Packet
import app.phoneinput.protocol.QuickKind
import app.phoneinput.protocol.Shortcut
import java.net.URI
import java.net.URISyntaxException
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** 复用控制授权的设备标识。每次授权的随机数使旧连接上的签名失效。 */
internal object QuickSignature {
    fun identity(key: ByteArray): String = "qa1-" + Base64.getUrlEncoder().withoutPadding()
        .encodeToString(MessageDigest.getInstance("SHA-256").digest(key))

    private fun Signature.updateAction(nonce: Long, session: Int, id: Long, kind: QuickKind, argument: String) {
        update(ByteBuffer.allocate(21).putLong(nonce).putInt(session).putLong(id).put(kind.code.toByte()).array())
        update(argument.encodeToByteArray(throwOnInvalidSequence = true))
    }

    fun sign(keys: KeyPair, nonce: Long, session: Int, id: Long, kind: QuickKind, argument: String): Packet.QuickRequest {
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keys.private)
        signer.updateAction(nonce, session, id, kind, argument)
        return Packet.QuickRequest(session, id, kind, argument, keys.public.encoded, signer.sign())
    }

    fun valid(p: Packet.QuickRequest, nonce: Long, id: String?): Boolean {
        if (nonce == 0L || identity(p.publicKey) != id) return false
        return try {
            val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(p.publicKey))
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(publicKey)
            verifier.updateAction(nonce, p.sessionId, p.requestId, p.kind, p.argument)
            verifier.verify(p.signature)
        } catch (_: GeneralSecurityException) {
            false
        }
    }
}

internal fun QuickKind.accepts(argument: String): Boolean {
    if (argument.isEmpty() || '\u0000' in argument || argument.encodeToByteArray().size > QuickKind.MAX_BYTES) return false
    if (this == QuickKind.Text) return true
    if (argument.isBlank() || '\n' in argument || '\r' in argument) return false
    return when (this) {
        QuickKind.Focus -> argument in QuickKind.focusApps
        QuickKind.Shortcut -> Shortcut.parse(argument) != null
        QuickKind.Web -> try {
            val url = URI(argument)
            (url.scheme.equals("https", true) || url.scheme.equals("http", true)) && !url.host.isNullOrEmpty() && url.port <= 65535
        } catch (_: URISyntaxException) {
            false
        }
        else -> true
    }
}
