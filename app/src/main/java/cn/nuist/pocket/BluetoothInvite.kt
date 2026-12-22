package cn.nuist.pocket

import cn.nuist.pocket.data.MAX_SHARE_PAYLOAD
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private const val INVITE_LIFETIME_MS = 120_000L
private const val MAX_FRAME_BYTES = MAX_SHARE_PAYLOAD + 128
private val random = SecureRandom()
private val encoder = Base64.getUrlEncoder().withoutPadding()
private val decoder = Base64.getUrlDecoder()

internal class BluetoothInvite(val name: String, val service: UUID, val expiresAt: Long, val token: String) {
    fun encode() = "NPB1|${encoder.encodeToString(name.toByteArray())}|$service|$expiresAt|$token"
}

internal fun newBluetoothInvite(name: String): BluetoothInvite =
    BluetoothInvite(name, UUID.randomUUID(), System.currentTimeMillis() + INVITE_LIFETIME_MS,
        encoder.encodeToString(ByteArray(32).also(random::nextBytes)))

internal fun parseBluetoothInvite(text: String, now: Long = System.currentTimeMillis()): BluetoothInvite? {
    if (text.length > 512 || !text.startsWith("NPB1|")) return null
    return runCatching {
        val fields = text.split('|', limit = 6)
        require(fields.size == 5)
        val name = decoder.decode(fields[1]).also { require(it.size in 1..248) }.decodeToString(throwOnInvalidSequence = true)
        require(name.isNotBlank() && name.none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' })
        val service = UUID.fromString(fields[2])
        require(service.version() == 4 && service.variant() == 2)
        val expiresAt = fields[3].toLong()
        require(expiresAt > now && expiresAt <= now + INVITE_LIFETIME_MS + 30_000)
        require(decoder.decode(fields[4]).let { it.size == 32 && encoder.encodeToString(it) == fields[4] })
        BluetoothInvite(name, service, expiresAt, fields[4]).also { require(it.encode() == text) }
    }.getOrNull()
}

internal class BluetoothFrameException(message: String) : IOException(message)

private fun BluetoothInvite.checkTime() {
    if (System.currentTimeMillis() >= expiresAt) throw BluetoothFrameException("蓝牙分享已过期，请重新生成配对码。")
}

// Secure RFCOMM encrypts the link. Bind this one transfer to the invitation scanned in person.
private fun BluetoothInvite.proof(role: String, challenge: ByteArray, body: ByteArray = byteArrayOf()): ByteArray =
    Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(decoder.decode(token), "HmacSHA256"))
        update("NPB1|$service|$expiresAt|$role|".toByteArray())
        update(challenge)
        doFinal(body)
    }

private fun DataInputStream.verify(expected: ByteArray) {
    if (!MessageDigest.isEqual(expected, ByteArray(expected.size).also { readFully(it) }))
        throw BluetoothFrameException("配对码与传输内容不匹配，请重新扫码。")
}

internal fun writeBluetoothFrame(input: InputStream, output: OutputStream, invite: BluetoothInvite, frame: String) {
    invite.checkTime()
    val body = frame.toByteArray()
    if (body.size !in 1..MAX_FRAME_BYTES) throw BluetoothFrameException("课表过大，无法传输。")
    val source = DataInputStream(input)
    val sink = DataOutputStream(output)
    val challenge = ByteArray(32).also(random::nextBytes)
    sink.write(challenge)
    sink.flush()
    source.verify(invite.proof("receiver", challenge))
    invite.checkTime()
    sink.writeInt(body.size)
    sink.write(body)
    sink.write(invite.proof("frame", challenge, body))
    sink.flush()
    source.verify(invite.proof("received", challenge, body))
}

internal fun readBluetoothFrame(input: InputStream, output: OutputStream, invite: BluetoothInvite): String {
    invite.checkTime()
    val source = DataInputStream(input)
    val challenge = ByteArray(32).also { source.readFully(it) }
    output.write(invite.proof("receiver", challenge))
    output.flush()
    val size = source.readInt()
    if (size !in 1..MAX_FRAME_BYTES) throw BluetoothFrameException("课表长度异常，已停止接收。")
    val body = ByteArray(size).also { source.readFully(it) }
    source.verify(invite.proof("frame", challenge, body))
    invite.checkTime()
    val frame = body.toString(Charsets.UTF_8)
    if (!frame.startsWith("NP1|")) throw BluetoothFrameException("未收到有效的课表文件。")
    output.write(invite.proof("received", challenge, body))
    output.flush()
    return frame
}
