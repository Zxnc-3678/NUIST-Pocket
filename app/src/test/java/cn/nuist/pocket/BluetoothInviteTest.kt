package cn.nuist.pocket

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test

class BluetoothInviteTest {
    @Test fun nearbyCodeIsSeparateFromCourseContentAndExpires() {
        val invite = newBluetoothInvite("手机 | 南京")
        val code = invite.encode()
        assertEquals(invite.name, parseBluetoothInvite(code)?.name)
        assertEquals(invite.service, parseBluetoothInvite(code)?.service)
        assertNull(parseBluetoothInvite(code, invite.expiresAt))
        assertNull(parseBluetoothInvite(code + "|extra"))
        assertNull(parseBluetoothInvite("NP1|file"))
        assertNull(parseBluetoothInvite(newBluetoothInvite("a\nb").encode()))
    }

    @Test(timeout = 6000) fun multiQrSizedFileArrivesInOneConnection() {
        val invite = newBluetoothInvite("测试")
        val receiver = PipedInputStream(4096)
        val sender = PipedInputStream(4096)
        val toReceiver = PipedOutputStream(receiver)
        val toSender = PipedOutputStream(sender)
        val frame = "NP1|demo|${invite.expiresAt}|1|0|" + "A".repeat(65_536)
        val write = FutureTask { writeBluetoothFrame(sender, toReceiver, invite, frame) }
        thread(isDaemon = true) { write.run() }
        try {
            assertEquals(frame, readBluetoothFrame(receiver, toSender, parseBluetoothInvite(invite.encode())!!))
            write.get(2, TimeUnit.SECONDS)
        } finally {
            toReceiver.close()
            toSender.close()
            sender.close()
            receiver.close()
        }
    }

    @Test fun wrongInvitationDoesNotReleaseTimetable() {
        val out = ByteArrayOutputStream()
        assertThrows(BluetoothFrameException::class.java) {
            writeBluetoothFrame(ByteArrayInputStream(ByteArray(32)), out, newBluetoothInvite("测试"), "NP1|demo")
        }
        assertEquals(32, out.size())
    }

    @Test fun rejectsOversizeAndUnverifiedData() {
        for (length in listOf(Int.MAX_VALUE, 0, 10)) {
            val buf = ByteArrayOutputStream()
            DataOutputStream(buf).apply { write(ByteArray(32)); writeInt(length); write(ByteArray(42)) }
            assertThrows(BluetoothFrameException::class.java) {
                readBluetoothFrame(ByteArrayInputStream(buf.toByteArray()), ByteArrayOutputStream(), newBluetoothInvite("测试"))
            }
        }
    }
}
