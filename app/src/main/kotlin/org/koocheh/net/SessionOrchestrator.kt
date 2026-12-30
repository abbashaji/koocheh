package org.koocheh.net

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.koocheh.ServiceLocator
import org.koocheh.chat.ChatService
import org.koocheh.chat.ExpiryWorker
import org.koocheh.crypto.CryptoBackend
import org.koocheh.data.BlockList
import org.koocheh.disclosure.DisclosureSession
import org.koocheh.model.ContextId
import org.koocheh.model.EphemeralId
import org.koocheh.model.Sighting
import org.koocheh.transport.PeerChannel
import org.koocheh.transport.PeerLink
import org.koocheh.disclosure.PeerChannel as DisclosureChannel

private const val DISCLOSURE: Byte = 0
private const val APP: Byte = 1
private const val INBOX = 64
// A whole queue of chat messages arrives at once, faster than it is stored.
private const val APP_INBOX = 256
private const val MAX_PEERS = 4
private const val HANDSHAKE_MS = 20_000L

/**
 * Turns sightings and incoming connections into disclosure sessions. Of two phones only the one with
 * the lower current ephemeral id dials. Both sides then run [SecureChannel], swap context and id, and
 * open a session when the contexts match. Peer keys are the peer's ephemeral id in hex.
 *
 * [listen] starts the server side and returns the function that stops it.
 */
class SessionOrchestrator(
    private val sightings: Flow<Sighting>,
    private val link: PeerLink,
    private val listen: (onPeer: suspend (PeerChannel) -> Unit) -> (() -> Unit),
    private val ownId: () -> EphemeralId,
    private val context: ContextId,
    private val backend: () -> CryptoBackend,
    private val open: suspend (DisclosureChannel, ContextId) -> DisclosureSession,
    private val scope: CoroutineScope,
    private val retryMs: Long = 30_000L,
    private val blockList: BlockList? = null,
    /** Null while chat cannot be opened (locked vault). */
    private val chat: () -> ChatService? = { runCatching { ServiceLocator.chatService(context) }.getOrNull() },
) {
    private class Peer(val session: DisclosureSession, val mux: Mux)

    /** Ids of blocked peers: never dialled or accepted again. Not counted against the peer limit. */
    private val shunned: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val peers = MutableStateFlow<Map<String, Peer>>(emptyMap())

    /** Ids being dialled, connected, or withdrawn from: none of these is dialled again. */
    private val busy: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private var run: CoroutineScope? = null
    private var stopListening: (() -> Unit)? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    val sharedCounts: Flow<List<Int>> = peers.flatMapLatest { map ->
        if (map.isEmpty()) {
            flowOf(emptyList())
        } else {
            combine(map.values.map { it.session.state }) { states ->
                states.filterNot { it.withdrawn }.mapNotNull { it.sharedCount }
            }
        }
    }

    fun session(peerKey: String): DisclosureSession? = peers.value[peerKey]?.session

    /** True when there is a pair secret by which this peer could be blocked. */
    suspend fun canBlock(peerKey: String): Boolean =
        blockList != null && chat()?.pairSecret(peerKey) != null

    /** Remembers the peer's pair secret, then withdraws. False when there is no secret. */
    suspend fun block(peerKey: String): Boolean {
        val list = blockList ?: return false
        val service = chat() ?: return false
        val secret = service.pairSecret(peerKey) ?: return false
        list.add(secret)
        shunned.add(peerKey)
        val peer = peers.value[peerKey]
        // Closed first, so that neither chat nor disclosure can send the blocked peer a withdrawal
        // notice. The same phone may also be connected under an earlier id.
        peers.value.forEach { (key, other) ->
            if (key != peerKey && service.pairSecret(key)?.contentEquals(secret) == true) {
                shunned.add(key)
                other.mux.close()
            }
        }
        peer?.mux?.close()
        if (peer != null) peer.session.withdraw() else service.withdraw(peerKey)
        return true
    }

    /** Application messages to a connected peer, carried beside the disclosure traffic. */
    fun channel(peerKey: String): PeerChannel? = peers.value[peerKey]?.mux?.app

    /** The peer behind the first row of the Signals screen: the highest shared count. */
    fun bestPeerKey(): String? = peers.value.entries
        .filter { !it.value.session.state.value.withdrawn }
        .mapNotNull { (key, peer) -> peer.session.state.value.sharedCount?.let { key to it } }
        .maxByOrNull { it.second }?.first

    @Synchronized
    fun start() {
        if (run != null) return
        val quiet = CoroutineExceptionHandler { _, _ -> }
        val active = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]) + quiet)
        run = active
        stopListening = listen { raw -> accept(active, raw) }
        active.launch { sightings.collect { consider(active, it) } }
        chat()?.let { ExpiryWorker(it).start(active) }
    }

    @Synchronized
    fun stop() {
        val active = run ?: return
        run = null
        stopListening?.invoke()
        stopListening = null
        peers.value.values.forEach { it.mux.close() }
        active.cancel()
        peers.value = emptyMap()
        busy.clear()
    }

    private fun consider(active: CoroutineScope, sighting: Sighting) {
        val mine = runCatching(ownId).getOrNull() ?: return // locked vault
        if (compare(mine, sighting.ephemeralId) >= 0 || busy.size >= MAX_PEERS) return
        val key = hex(sighting.ephemeralId)
        if (key in shunned || !busy.add(key)) return
        active.launch {
            try {
                withTimeout(HANDSHAKE_MS) {
                    val secure = SecureChannel.wrap(Patient(link.open(sighting)), true, backend())
                    closingOnFailure(secure) {
                        secure.send(hello(mine))
                        if (parseHello(secure.receive()) == null) throw IOException("context differs")
                        attach(active, key, secure, initiator = true)
                    }
                }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                release(active, key)
            }
        }
    }

    private suspend fun accept(active: CoroutineScope, raw: PeerChannel) {
        var claimed: String? = null
        try {
            withTimeout(HANDSHAKE_MS) {
                val secure = SecureChannel.wrap(Patient(raw), false, backend())
                closingOnFailure(secure) {
                    val key = parseHello(secure.receive()) ?: throw IOException("context differs")
                    if (key in shunned || peers.value.size >= MAX_PEERS || !busy.add(key)) {
                        throw IOException("peer refused")
                    }
                    claimed = key
                    secure.send(hello(ownId()))
                    attach(active, key, secure, initiator = false)
                }
            }
        } catch (e: Exception) {
            claimed?.let { busy.remove(it) }
            raw.close()
            currentCoroutineContext().ensureActive()
        }
    }

    private suspend fun attach(active: CoroutineScope, key: String, secure: PeerChannel, initiator: Boolean) {
        val chatting = SupervisorJob(active.coroutineContext[Job])
        val mux = Mux(secure) { lost ->
            chatting.cancel()
            peers.update { it - key }
            // A lost link may be dialled again; a withdrawal may not.
            if (lost) release(active, key)
        }
        active.launch { mux.pump() }
        val session = Withdrawable(key, open(mux.disclosure, context))
        peers.update { it + (key to Peer(session, mux)) }
        if (mux.isClosed) peers.update { it - key }
        val service = chat() ?: return
        CoroutineScope(active.coroutineContext + chatting).launch {
            val exchange = ChatExchange(service, backend(), blocked = { blockList?.secrets().orEmpty() })
            if (!exchange.run(key, mux.app, initiator, session.state)) {
                shunned.add(key)
                busy.remove(key)
                mux.close()
            }
        }
    }

    /** Withdrawing also deletes the conversation; the peer is told at the next chance. */
    private inner class Withdrawable(
        private val key: String,
        private val inner: DisclosureSession,
    ) : DisclosureSession by inner {
        override suspend fun withdraw() {
            try {
                chat()?.withdraw(key)
            } finally {
                inner.withdraw()
            }
        }
    }

    private fun release(active: CoroutineScope, key: String) {
        active.launch {
            delay(retryMs)
            busy.remove(key)
        }
    }

    private fun hello(id: EphemeralId): ByteArray = "${context.name}|${hex(id)}".encodeToByteArray()

    /** The peer's key, or null when the hello is malformed or for another context. */
    private fun parseHello(bytes: ByteArray): String? {
        val parts = bytes.decodeToString().split('|')
        val valid = parts.size == 2 && parts[0] == context.name && HEX.matches(parts[1])
        return if (valid) parts[1] else null
    }

    private suspend fun <T> closingOnFailure(channel: PeerChannel, block: suspend () -> T): T {
        var done = false
        try {
            return block().also { done = true }
        } finally {
            if (!done) channel.close()
        }
    }

    /**
     * The radio channels give up after some seconds of silence, but a person may take much longer to
     * say hello. Sits below [SecureChannel], which would close the link on such a timeout.
     */
    private class Patient(private val raw: PeerChannel) : PeerChannel by raw {
        override suspend fun receive(): ByteArray {
            while (true) {
                try {
                    return raw.receive()
                } catch (e: TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                }
            }
        }
    }

    /** One byte in front of each message separates disclosure traffic from application traffic. */
    private class Mux(private val secure: PeerChannel, private val onClose: (lost: Boolean) -> Unit) {
        private val closed = AtomicBoolean()
        private val toDisclosure = Channel<ByteArray>(INBOX)
        private val toApp = Channel<ByteArray>(APP_INBOX)

        @Volatile
        private var lost = false

        val isClosed: Boolean get() = closed.get()

        val disclosure = object : DisclosureChannel {
            override suspend fun send(bytes: ByteArray) = secure.send(byteArrayOf(DISCLOSURE) + bytes)
            override suspend fun receive(): ByteArray = toDisclosure.receive()
            override fun close() = this@Mux.close()
        }

        val app: PeerChannel = object : PeerChannel {
            override suspend fun send(bytes: ByteArray) = secure.send(byteArrayOf(APP) + bytes)
            override suspend fun receive(): ByteArray = toApp.receive()
            override fun close() = this@Mux.close()
        }

        suspend fun pump() {
            try {
                while (true) {
                    val frame = secure.receive()
                    val inbox = when (frame.firstOrNull()) {
                        DISCLOSURE -> toDisclosure
                        APP -> toApp
                        else -> throw IOException("unknown frame")
                    }
                    if (!inbox.trySend(frame.copyOfRange(1, frame.size)).isSuccess) throw IOException("inbox full")
                }
            } catch (e: IOException) {
                lost = true
            } finally {
                // The disclosure session reads the end of its inbox, wipes, and then closes the link.
                toDisclosure.close()
                toApp.close()
            }
        }

        fun close() {
            if (!closed.compareAndSet(false, true)) return
            toDisclosure.close()
            toApp.close()
            secure.close()
            onClose(lost)
        }
    }

    private companion object {
        val HEX = Regex("[0-9a-f]{2,128}")

        fun hex(id: EphemeralId): String = id.bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }

        fun compare(a: EphemeralId, b: EphemeralId): Int = hex(a).compareTo(hex(b))
    }
}
