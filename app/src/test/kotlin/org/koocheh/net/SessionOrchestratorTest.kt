package org.koocheh.net

import java.io.IOException
import java.math.BigInteger
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.koocheh.crypto.CryptoBackend
import org.koocheh.crypto.KeyPair
import org.koocheh.disclosure.DisclosureSession
import org.koocheh.disclosure.TierState
import org.koocheh.integration.JdkCryptoBackend
import org.koocheh.model.ContextId
import org.koocheh.model.DisclosureTier
import org.koocheh.model.EphemeralId
import org.koocheh.model.Sighting
import org.koocheh.transport.PeerChannel
import org.koocheh.transport.PeerLink

/** Toy finite-field Diffie-Hellman in place of X25519. Test use only. */
private class ToyDh(private val base: CryptoBackend = JdkCryptoBackend()) : CryptoBackend by base {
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

private class End(private val out: Channel<ByteArray>, private val inbox: Channel<ByteArray>) : PeerChannel {
    override suspend fun send(bytes: ByteArray) {
        if (!out.trySend(bytes.copyOf()).isSuccess) throw IOException("closed")
    }

    override suspend fun receive(): ByteArray = inbox.receiveCatching().getOrNull() ?: throw IOException("closed")

    override fun close() {
        out.close()
        inbox.close()
    }
}

private class FakeSession(count: Int) : DisclosureSession {
    override val state: StateFlow<TierState> = MutableStateFlow(TierState(DisclosureTier.T0_SIGNAL, count))
    override suspend fun sayHello() = Unit
    override suspend fun confirmNext() = Unit
    override suspend fun withdraw() = Unit
}

class SessionOrchestratorTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dials = AtomicInteger()
    private val low = EphemeralId(byteArrayOf(1))
    private val high = EphemeralId(byteArrayOf(2))

    private class Phone(val sightings: MutableSharedFlow<Sighting>) {
        lateinit var orchestrator: SessionOrchestrator

        @Volatile
        var onPeer: (suspend (PeerChannel) -> Unit)? = null
    }

    private fun phone(id: EphemeralId, context: ContextId, other: () -> Phone): Phone {
        val self = Phone(MutableSharedFlow(replay = 4))
        val link = object : PeerLink {
            override suspend fun open(sighting: Sighting): PeerChannel {
                dials.incrementAndGet()
                val up = Channel<ByteArray>(Channel.UNLIMITED)
                val down = Channel<ByteArray>(Channel.UNLIMITED)
                val server = other().onPeer ?: throw IOException("not listening")
                scope.launch { server(End(down, up)) }
                return End(up, down)
            }
        }
        self.orchestrator = SessionOrchestrator(
            sightings = self.sightings,
            link = link,
            listen = { onPeer ->
                self.onPeer = onPeer
                val stop: () -> Unit = { self.onPeer = null }
                stop
            },
            ownId = { id },
            context = context,
            backend = { ToyDh() },
            open = { _, _ -> FakeSession(3) },
            scope = scope,
        )
        return self
    }

    private fun pair(second: ContextId = ContextId.SOCIAL): Pair<Phone, Phone> {
        lateinit var a: Phone
        lateinit var b: Phone
        a = phone(low, ContextId.SOCIAL) { b }
        b = phone(high, second) { a }
        a.orchestrator.start()
        b.orchestrator.start()
        return a to b
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun lowerIdDialsOnceAndBothSidesGetASession() {
        runBlocking {
            val (a, b) = pair()
            b.sightings.emit(Sighting(low, -50, 1))
            a.sightings.emit(Sighting(high, -50, 1))
            a.sightings.emit(Sighting(high, -50, 2))
            withTimeout(5_000) {
                a.orchestrator.sharedCounts.first { it == listOf(3) }
                b.orchestrator.sharedCounts.first { it == listOf(3) }
            }
            assertEquals(1, dials.get())
            assertEquals("02", a.orchestrator.bestPeerKey())
            assertNotNull(b.orchestrator.session("01"))

            val out = checkNotNull(a.orchestrator.channel("02"))
            val into = checkNotNull(b.orchestrator.channel("01"))
            out.send(byteArrayOf(7, 8))
            assertArrayEquals(byteArrayOf(7, 8), withTimeout(5_000) { into.receive() })

            a.orchestrator.stop()
            assertNull(a.orchestrator.session("02"))
        }
    }

    @Test
    fun differentContextsGetNoSession() {
        runBlocking {
            val (a, b) = pair(second = ContextId.WORK)
            a.sightings.emit(Sighting(high, -50, 1))
            delay(500)
            assertEquals(1, dials.get())
            assertNull(a.orchestrator.session("02"))
            assertNull(b.orchestrator.session("01"))
        }
    }
}
