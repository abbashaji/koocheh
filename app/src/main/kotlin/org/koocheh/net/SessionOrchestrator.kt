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
import org.koocheh.crypto.CryptoBackend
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
) {
    private class Peer(val session: DisclosureSession, val mux: Mux)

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

