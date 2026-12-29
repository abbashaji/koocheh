package org.koocheh.net

import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koocheh.crypto.CryptoBackend
import org.koocheh.crypto.KeyPair
import org.koocheh.integration.JdkCryptoBackend
import org.koocheh.transport.PeerChannel
import java.io.IOException
import java.math.BigInteger

/** Toy finite-field Diffie-Hellman in place of X25519. Test use only. */
private class DhBackend(private val base: CryptoBackend = JdkCryptoBackend()) : CryptoBackend by base {
    private val p = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)

    override fun dhKeypair(): KeyPair {
        val secret = base.randomBytes(32)
        return KeyPair(fixed(BigInteger.valueOf(2).modPow(BigInteger(1, secret), p)), secret)
    }

    override fun dh(secretKey: ByteArray, publicKey: ByteArray): ByteArray =
        fixed(BigInteger(1, publicKey).modPow(BigInteger(1, secretKey), p))

    private fun fixed(v: BigInteger): ByteArray {
        val raw = v.toByteArray()
        val out = ByteArray(32)
        val n = minOf(32, raw.size)
        raw.copyInto(out, 32 - n, raw.size - n)
        return out
    }
}

private class Pipe(private val out: Channel<ByteArray>, private val inbox: Channel<ByteArray>) : PeerChannel {
    val wire = mutableListOf<ByteArray>()
    var closed = false

    override suspend fun send(bytes: ByteArray) {
        wire.add(bytes.copyOf())
        out.send(bytes.copyOf())
    }

    override suspend fun receive(): ByteArray = inbox.receive()

    override fun close() {
        closed = true
    }
}

private class Link {
    val toB = Channel<ByteArray>(Channel.UNLIMITED)
    val toA = Channel<ByteArray>(Channel.UNLIMITED)
    val rawA = Pipe(toB, toA)
    val rawB = Pipe(toA, toB)

    suspend fun wrapBoth(): Pair<PeerChannel, PeerChannel> = coroutineScope {
        val b = async { SecureChannel.wrap(rawB, false, DhBackend()) }
        val a = SecureChannel.wrap(rawA, true, DhBackend())
        a to b.await()
    }
}

private suspend fun failsWithIo(block: suspend () -> Unit): Boolean =
    try {
        block()
        false
    } catch (e: IOException) {
        true
    }

class SecureChannelTest {
    @Test
    fun messagesArriveInOrderBothWaysAndNeverInClear() = runBlocking {
        val link = Link()
        val (a, b) = link.wrapBoth()
        val secret = "interest: astronomy".toByteArray()

        repeat(2) {
            a.send(secret)
            assertArrayEquals(secret, b.receive())
            b.send(secret)
            assertArrayEquals(secret, a.receive())
        }

        val clear = String(secret, Charsets.ISO_8859_1)
        (link.rawA.wire + link.rawB.wire).forEach {
            assertFalse(String(it, Charsets.ISO_8859_1).contains(clear))
        }
    }

    @Test
    fun tamperedMessageFailsAndClosesTheChannel() = runBlocking {
        val link = Link()
        val (a, b) = link.wrapBoth()
        a.send(byteArrayOf(1, 2, 3))
        val sealed = link.toB.receive()
        sealed[sealed.size - 1] = (sealed.last().toInt() xor 1).toByte()
        link.toB.send(sealed)

        assertTrue(failsWithIo { b.receive() })
        assertTrue(link.rawB.closed)
        assertTrue(failsWithIo { b.send(byteArrayOf(4)) })
    }

    @Test
    fun malformedHandshakeFailsAndClosesTheRawChannel() = runBlocking {
        val link = Link()
        link.toB.send(byteArrayOf(1, 2, 3))

        assertTrue(failsWithIo { SecureChannel.wrap(link.rawB, false, DhBackend()) })
        assertTrue(link.rawB.closed)
    }

    @Test
    fun sizeLimitKeepsEveryExchangeWithinTheRawLimit() = runBlocking {
        val link = Link()
        val (a, b) = link.wrapBoth()

        assertTrue(failsWithIo { a.send(ByteArray(SecureChannel.MAX_PLAIN_BYTES + 1)) })
        a.send(ByteArray(SecureChannel.MAX_PLAIN_BYTES))

        assertEquals(4096, link.rawA.wire.last().size)
        assertEquals(SecureChannel.MAX_PLAIN_BYTES, b.receive().size)
    }
}
