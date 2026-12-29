package org.koocheh.net

import java.io.IOException
import java.math.BigInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koocheh.chat.ChatService
import org.koocheh.chat.DEFAULT_EXPIRY_MS
import org.koocheh.chat.ExpiryWorker
import org.koocheh.chat.MessageSealer
import org.koocheh.crypto.CryptoBackend
import org.koocheh.crypto.KeyPair
import org.koocheh.disclosure.TierState
import org.koocheh.integration.InMemoryContextStore
import org.koocheh.integration.JdkCryptoBackend
import org.koocheh.model.Clock
import org.koocheh.model.DisclosureTier
import org.koocheh.transport.PeerChannel

/** Toy finite-field Diffie-Hellman in place of X25519. Test use only. */
private class ChatToyDh(private val base: CryptoBackend = JdkCryptoBackend()) : CryptoBackend by base {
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
    override suspend fun send(bytes: ByteArray) {
        if (!out.trySend(bytes.copyOf()).isSuccess) throw IOException("closed")
    }

    override suspend fun receive(): ByteArray = inbox.receive()

    override fun close() {
        out.close()
        inbox.close()
    }
}

class ChatExchangeTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var now = 1_000L

    private val clock = object : Clock {
        override fun nowMs(): Long = now
        override fun elapsedRealtimeMs(): Long = now
    }

    private inner class Phone {
        val store = InMemoryContextStore()
        val chat = ChatService.create(
            store,
            object : MessageSealer {
                override fun seal(plain: ByteArray) = plain.copyOf()
                override fun open(sealed: ByteArray) = sealed.copyOf()
            },
            clock,
        )
        val exchange = ChatExchange(chat, ChatToyDh(), roundMs = 20)

        suspend fun awaitText(peerKey: String, text: String) {
            withTimeout(5_000) { chat.conversation(peerKey).first { list -> list.any { it.text == text } } }
        }
    }

    private fun contact(a: Phone, peerAtA: String, b: Phone, peerAtB: String, tier: DisclosureTier): Job {
        val up = Channel<ByteArray>(Channel.UNLIMITED)
        val down = Channel<ByteArray>(Channel.UNLIMITED)
        val state = MutableStateFlow(TierState(tier))
        return scope.launch {
            launch { a.exchange.run(peerAtA, Pipe(up, down), true, state) }
            launch { b.exchange.run(peerAtB, Pipe(down, up), false, state) }
        }
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun matchedPhonesExchangeAndRecogniseEachOtherUnderNewIds() {
        runBlocking {
            val a = Phone()
            val b = Phone()
            a.chat.send("b1", "hi")
            b.chat.send("a1", "yo")
            val first = contact(a, "b1", b, "a1", DisclosureTier.T4_CHAT)
            b.awaitText("a1", "hi")
            a.awaitText("b1", "yo")
            first.cancelAndJoin()

            a.chat.send("b1", "later")
            val second = contact(a, "b2", b, "a2", DisclosureTier.T0_SIGNAL)
            b.awaitText("a2", "later")
            b.awaitText("a2", "hi")
            a.awaitText("b2", "yo")
            second.cancelAndJoin()
        }
    }

    @Test
    fun strangersBelowTierFourGetNothing() {
        runBlocking {
            val a = Phone()
            val b = Phone()
            a.chat.send("b1", "hi")
            val job = contact(a, "b1", b, "a1", DisclosureTier.T3_PHOTO)
            delay(300)
            job.cancelAndJoin()
            assertTrue(b.chat.conversation("a1").first().isEmpty())
        }
    }

    @Test
    fun expiryWorkerDeletesOldMessages() {
        runBlocking {
            val a = Phone()
            a.chat.send("b1", "hi")
            now += 2 * DEFAULT_EXPIRY_MS
            ExpiryWorker(a.chat, intervalMs = 10).start(scope)
            withTimeout(5_000) {
                while (a.store.messages("b1").isNotEmpty()) delay(10)
            }
        }
    }
}
