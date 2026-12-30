package org.koocheh.integration

import java.io.IOException
import java.math.BigInteger
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koocheh.AppStack
import org.koocheh.crypto.CryptoBackend
import org.koocheh.crypto.KeyPair
import org.koocheh.disclosure.DisclosureSession
import org.koocheh.disclosure.LocalDisclosure
import org.koocheh.model.AgeRange
import org.koocheh.model.ContextId
import org.koocheh.model.DisclosureTier
import org.koocheh.model.EphemeralId
import org.koocheh.model.FakeClock
import org.koocheh.model.InterestTag
import org.koocheh.model.Sighting
import org.koocheh.net.SessionOrchestrator
import org.koocheh.transport.PeerChannel
import org.koocheh.transport.PeerLink

private val CONTEXT = ContextId.SOCIAL

/** Longer than one chat round, so a queued message has been exchanged afterwards. */
private const val ROUND_MS = 6_000L

/** Longer than the longest ephemeral id epoch, so both phones advertise new ids afterwards. */
private const val ROTATE_MS = 16L * 60_000L

/**
 * INSECURE commutative key agreement for tests (modular exponentiation), added to [JdkCryptoBackend]
 * so that the real SecureChannel and chat handshakes can run on the JVM. Never shipped.
 */
private class DhTestBackend(private val base: CryptoBackend = JdkCryptoBackend()) : CryptoBackend by base {
    override fun dhKeypair(): KeyPair {
        val secret = base.randomBytes(32)
        return KeyPair(power(BigInteger.valueOf(2), secret), secret)
    }

    override fun dh(secretKey: ByteArray, publicKey: ByteArray): ByteArray =
        power(BigInteger(1, publicKey), secretKey)

    private fun power(value: BigInteger, exponent: ByteArray): ByteArray {
        val raw = value.modPow(BigInteger(1, exponent), PRIME).toByteArray()
        val out = ByteArray(32)
        val n = minOf(raw.size, 32)
        raw.copyInto(out, 32 - n, raw.size - n)
        return out
    }

    private companion object {
        val PRIME: BigInteger = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)
    }
}

/** One complete phone: vault, stores, app stack and the session orchestrator, as ServiceLocator wires them. */
private class Phone(
    private val clock: FakeClock,
    private val scope: CoroutineScope,
    nickname: String,
    tags: Set<String>,
    air: Air,
) {
    private val harness = VaultHarness().also { it.unlockReal() }
    private val backend = DhTestBackend()
    private val stack =
        AppStack(harness.vault, { ctx -> harness.stores.memory(ctx) }, TestPsiEngine(), backend, clock, scope)
    private val local = LocalDisclosure(
        tags = tags.map(::InterestTag).toSet(),
        threshold = 1,
        nickname = nickname,
        line = "$nickname's line",
        ageRange = AgeRange.R25_34,
        blurredPhoto = "blur-$nickname".encodeToByteArray(),
        clearPhoto = "clear-$nickname".encodeToByteArray(),
    )
    private val sightings = MutableSharedFlow<Sighting>(extraBufferCapacity = 8)
    private var onPeer: (suspend (PeerChannel) -> Unit)? = null

    val chat get() = stack.chat(CONTEXT)
    val store get() = harness.stores.memory(CONTEXT)

    fun id(): EphemeralId = stack.ids.current(CONTEXT, clock.nowMs())

    val orchestrator = SessionOrchestrator(
        sightings = sightings,
        link = object : PeerLink {
            override suspend fun open(sighting: Sighting): PeerChannel {
                val (mine, theirs) = air.connect()
                val accept = checkNotNull(air.phoneWith(sighting.ephemeralId).onPeer) { "peer not listening" }
                scope.launch { accept(theirs) }
                return mine
            }
        },
        listen = { handler ->
            onPeer = handler
            val stop: () -> Unit = { onPeer = null }
            stop
        },
        ownId = ::id,
        context = CONTEXT,
        backend = { backend },
        open = { channel, context -> stack.openOn(channel, context, local) },
        scope = scope,
        chat = { stack.chat(CONTEXT) },
    )

    fun see(other: Phone) {
        check(sightings.tryEmit(Sighting(other.id(), -60, clock.elapsedMs())))
    }
}

/** The radio between the phones: in-memory duplex links that can be cut, with every frame recorded. */
private class Air {
    val phones = mutableListOf<Phone>()
    val frames: MutableList<ByteArray> = Collections.synchronizedList(mutableListOf<ByteArray>())
    private val open = mutableListOf<PeerChannel>()

    fun phoneWith(id: EphemeralId): Phone = phones.single { it.id().bytes.contentEquals(id.bytes) }

    fun connect(): Pair<PeerChannel, PeerChannel> {
        val there = Channel<ByteArray>(Channel.UNLIMITED)
        val back = Channel<ByteArray>(Channel.UNLIMITED)
        val a = End(there, back)
        val b = End(back, there)
        open += a
        open += b
        return a to b
    }

    /** The phones move out of range. */
    fun cut() {
        open.forEach { it.close() }
        open.clear()
    }

    /** Like the radio channels: a closed link fails with IOException, after what was already sent. */
    private inner class End(
        private val out: Channel<ByteArray>,
        private val inbound: Channel<ByteArray>,
    ) : PeerChannel {
        override suspend fun send(bytes: ByteArray) {
            frames.add(bytes.copyOf())
            if (!out.trySend(bytes.copyOf()).isSuccess) throw IOException("link closed")
        }

        override suspend fun receive(): ByteArray =
            inbound.receiveCatching().getOrNull() ?: throw IOException("link closed")

        override fun close() {
            out.close()
            inbound.close()
        }
    }
}
