package app.phoneinput.secure

import app.phoneinput.protocol.ControlMsg
import app.phoneinput.protocol.ScreenWire
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * An encrypted, authenticated byte stream between the phone and the computer, for screen sharing.
 *
 * Handshake: each side sends a fresh P-256 public key; the ECDH secret goes through HKDF-SHA256
 * into one AES-256-GCM key per direction and a 6-digit [code]. Both apps show the code, so the
 * user can see that nobody sits in between (an attacker in the middle gets two different codes).
 * Then every [OutputStream.flush] sends one record: `<u32 length><ciphertext + 16-byte tag>`,
 * nonce = direction-specific 64-bit counter, so records can't be replayed, reordered or dropped
 * unnoticed.
 *
 * Uses only algorithms every Android since 8.0 and every Java 17 has.
 */
class SecureChannel private constructor(
    rawIn: InputStream,
    rawOut: OutputStream,
    sendKey: ByteArray,
    receiveKey: ByteArray,
    /** Six digits both sides show; equal codes mean the channel wasn't intercepted. */
    val code: String,
    private val transcript: ByteArray,
) {
    val input: InputStream = RecordInput(DataInputStream(rawIn), receiveKey)
    val output: OutputStream = RecordOutput(DataOutputStream(rawOut), sendKey)

    // 签名绑定本次握手双方的新公钥。六位码只用于首次人工核对，不充当永久凭证。
    private fun Signature.bindViewer() {
        update("PhoneInput viewer v1".toByteArray())
        update(transcript)
    }

    internal fun viewerHello(name: String, control: Boolean, keys: KeyPair?): ControlMsg.ViewHello {
        val hello = ControlMsg.ViewHello(ScreenWire.VERSION, name, control)
        if (keys == null) return hello
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keys.private)
        signer.bindViewer()
        val encoder = Base64.getEncoder()
        return hello.copy(publicKey = encoder.encodeToString(keys.public.encoded), signature = encoder.encodeToString(signer.sign()))
    }

    /** 老客户端没有持久身份，仍须人工允许。带签名但校验失败的连接直接终止。 */
    internal fun verifiedViewer(hello: ControlMsg.ViewHello): String? {
        if (hello.publicKey.isEmpty() && hello.signature.isEmpty()) return null
        val decoder = Base64.getDecoder()
        val key = decoder.decode(hello.publicKey)
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(key)))
        verifier.bindViewer()
        if (!verifier.verify(decoder.decode(hello.signature))) throw IOException("Invalid viewer signature")
        return QuickSignature.identity(key)
    }

    // 与查看桌面的签名分域，任何一端都不能把查看握手转作文件上传授权。
    private fun Signature.bindAttachment() {
        update("PhoneInput LocalSend v2".toByteArray())
        update(transcript)
    }

    internal fun attachmentProof(keys: KeyPair): ByteArray {
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keys.private)
        signer.bindAttachment()
        val key = keys.public.encoded
        return byteArrayOf(key.size.toByte()) + key + signer.sign()
    }

    internal fun verifyAttachment(proof: ByteArray): String {
        require(proof.size in 2..512)
        val end = 1 + (proof[0].toInt() and 255)
        require(end < proof.size)
        val key = proof.copyOfRange(1, end)
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(key)))
        verifier.bindAttachment()
        if (!verifier.verify(proof, end, proof.size - end)) throw IOException("附件签名无效")
        return QuickSignature.identity(key)
    }

    companion object {
        private val MAGIC = byteArrayOf('P'.code.toByte(), 'I'.code.toByte(), 'S'.code.toByte(), 'C'.code.toByte())
        private const val VERSION = 1
        private const val MAX_RECORD = 8 * 1024 * 1024 + 64
        private const val TAG_BITS = 128

        /**
         * Runs the handshake on a connected socket's streams. [initiator] is true on the side that
         * connected (the phone); the two sides must disagree.
         */
        fun handshake(rawIn: InputStream, rawOut: OutputStream, initiator: Boolean): SecureChannel {
            val gen = KeyPairGenerator.getInstance("EC")
            gen.initialize(ECGenParameterSpec("secp256r1"))
            val pair = gen.generateKeyPair()
            val mine = pair.public.encoded

            val out = DataOutputStream(rawOut)
            out.write(MAGIC)
            out.writeByte(VERSION)
            out.writeShort(mine.size)
            out.write(mine)
            out.flush()

            val din = DataInputStream(rawIn)
            val magic = ByteArray(4)
            din.readFully(magic)
            if (!magic.contentEquals(MAGIC)) throw IOException("Not a FreeControl screen connection")
            val version = din.readUnsignedByte()
            if (version != VERSION) throw IOException("The other side uses a different FreeControl version ($version)")
            val len = din.readUnsignedShort()
            if (len !in 64..512) throw IOException("Bad key")
            val theirs = ByteArray(len)
            din.readFully(theirs)

            val peer = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(theirs))
            val agree = KeyAgreement.getInstance("ECDH")
            agree.init(pair.private)
            agree.doPhase(peer, true)
            val secret = agree.generateSecret()

            // Salt binds both keys in a fixed order (initiator's first).
            val (a, b) = if (initiator) mine to theirs else theirs to mine
            val salt = MessageDigest.getInstance("SHA-256").digest(a + b)
            val okm = hkdf(secret, salt, "phoneinput screen v1".toByteArray(), 32 + 32 + 8)
            val toResponder = okm.copyOfRange(0, 32)
            val toInitiator = okm.copyOfRange(32, 64)
            val codeBits = okm.copyOfRange(64, 72).fold(0L) { acc, x -> (acc shl 8) or (x.toLong() and 0xff) }
            val code = ((codeBits ushr 1) % 1_000_000).toString().padStart(6, '0')
            return if (initiator) {
                SecureChannel(rawIn, rawOut, toResponder, toInitiator, code, salt)
            } else {
                SecureChannel(rawIn, rawOut, toInitiator, toResponder, code, salt)
            }
        }

        /** RFC 5869 HKDF with HMAC-SHA256. */
        internal fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(salt, "HmacSHA256"))
            val prk = mac.doFinal(ikm)
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            val out = ByteArrayOutputStream()
            var t = ByteArray(0)
            var i = 1
            while (out.size() < length) {
                mac.update(t)
                mac.update(info)
                mac.update(i.toByte())
                t = mac.doFinal()
                out.write(t)
                i++
            }
            return out.toByteArray().copyOf(length)
        }

        private fun nonce(counter: Long): ByteArray {
            val n = ByteArray(12)
            for (i in 0 until 8) n[4 + i] = (counter ushr (56 - 8 * i)).toByte()
            return n
        }
    }

    private class RecordOutput(private val out: DataOutputStream, key: ByteArray) : OutputStream() {
        private val key = SecretKeySpec(key, "AES")
        private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        private var counter = 0L
        private val buf = ByteArrayOutputStream(64 * 1024)

        override fun write(b: Int) = buf.write(b)

        override fun write(b: ByteArray, off: Int, len: Int) = buf.write(b, off, len)

        @Synchronized
        override fun flush() {
            if (buf.size() == 0) return
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce(counter++)))
            val sealed = cipher.doFinal(buf.toByteArray())
            buf.reset()
            out.writeInt(sealed.size)
            out.write(sealed)
            out.flush()
        }

        override fun close() = out.close()
    }

    private class RecordInput(private val din: DataInputStream, key: ByteArray) : InputStream() {
        private val key = SecretKeySpec(key, "AES")
        private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        private var counter = 0L
        private var plain = ByteArray(0)
        private var pos = 0

        private fun fill(): Boolean {
            while (pos >= plain.size) {
                val len = try {
                    din.readInt()
                } catch (_: EOFException) {
                    return false
                }
                if (len < 16 || len > MAX_RECORD) throw IOException("Bad encrypted record")
                val sealed = ByteArray(len)
                din.readFully(sealed)
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce(counter++)))
                plain = try {
                    cipher.doFinal(sealed)
                } catch (e: Exception) {
                    throw IOException("The connection was tampered with", e)
                }
                pos = 0
            }
            return true
        }

        override fun read(): Int = if (fill()) plain[pos++].toInt() and 0xff else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!fill()) return -1
            val n = minOf(len, plain.size - pos)
            System.arraycopy(plain, pos, b, off, n)
            pos += n
            return n
        }

        override fun available(): Int = plain.size - pos

        override fun close() = din.close()
    }
}
