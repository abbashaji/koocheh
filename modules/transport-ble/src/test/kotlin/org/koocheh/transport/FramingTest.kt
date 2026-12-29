package org.koocheh.transport

import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.IOException
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FramingTest {
    private fun payload(size: Int) = ByteArray(size) { (it % 251).toByte() }

    private fun reassemble(reassembler: Reassembler, chunks: List<ByteArray>): List<ByteArray> =
        chunks.mapNotNull { reassembler.feed(it) }

    @Test
    fun severalMessagesAtDefaultMtu() {
        val reassembler = Reassembler()
        for (size in listOf(0, 1, 16, 17, 100, BleProtocol.MAX_EXCHANGE_BYTES)) {
            val chunks = Framing.chunk(payload(size), 23)
            assertTrue(chunks.all { it.size <= 20 })
            val out = reassemble(reassembler, chunks)
            assertEquals(1, out.size)
            assertContentEquals(payload(size), out.single())
        }
    }

    @Test
    fun oversizeIsRejected() {
        assertFailsWith<IllegalArgumentException> {
            Framing.chunk(payload(BleProtocol.MAX_EXCHANGE_BYTES + 1), 23)
        }
        assertFailsWith<IOException> { Reassembler().feed(byteArrayOf(0, 0, 16, 1)) }
    }

    @Test
    fun serverSendsFramedNotificationsAndReceivesWrites() = runBlocking {
        val notified = mutableListOf<ByteArray>()
        lateinit var channel: ServerPeerChannel
        channel = ServerPeerChannel({ 23 }, { notified.add(it); channel.onSent(true); true }, {}, 1_000L)
        val client = Reassembler()
        for (size in listOf(50, 200)) {
            channel.send(payload(size))
            assertContentEquals(payload(size), reassemble(client, notified).single())
            notified.clear()
            Framing.chunk(payload(size), 23).forEach { assertTrue(channel.onWrite(it)) }
        }
        assertContentEquals(payload(50), channel.receive())
        assertContentEquals(payload(200), channel.receive())
    }

    @Test
    fun oneStartPerConnection() {
        val channel = ServerPeerChannel({ 23 }, { true }, {}, 1_000L)
        assertTrue(channel.claimStart())
        assertFalse(channel.claimStart())
    }

    @Test
    fun unacknowledgedNotificationClosesTheChannel() = runBlocking {
        var disconnects = 0
        val channel = ServerPeerChannel({ 23 }, { true }, { disconnects++ }, 20L)
        assertFailsWith<IOException> { channel.send(payload(5)) }
        assertFailsWith<IOException> { channel.receive() }
        channel.close()
        assertEquals(1, disconnects)
    }

    @Test
    fun disconnectKeepsBufferedMessagesThenCloses() = runBlocking {
        var disconnects = 0
        val channel = ServerPeerChannel({ 23 }, { true }, { disconnects++ }, 1_000L)
        Framing.chunk(payload(8), 23).forEach { channel.onWrite(it) }
        channel.onDisconnected()
        assertContentEquals(payload(8), channel.receive())
        assertFailsWith<IOException> { channel.receive() }
        assertFailsWith<IOException> { channel.send(payload(1)) }
        assertFalse(channel.onWrite(byteArrayOf(0)))
        assertEquals(0, disconnects)
    }
}
