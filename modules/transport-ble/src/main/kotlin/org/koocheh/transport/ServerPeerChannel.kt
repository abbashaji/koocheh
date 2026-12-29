package org.koocheh.transport

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Server side [PeerChannel] for one connection, kept free of Android types.
 * [notify] starts one notification; its outcome arrives through [onSent].
 */
internal class ServerPeerChannel(
    private val mtu: () -> Int,
    private val notify: (ByteArray) -> Boolean,
    private val disconnect: () -> Unit,
    private val timeoutMs: Long,
) : PeerChannel {
    private val inbox = Channel<ByteArray>(INBOX_CAPACITY)
    private val sent = Channel<Boolean>(Channel.UNLIMITED)
    private val reassembler = Reassembler()
    private val sendLock = Mutex()
    private val started = AtomicBoolean()
    private val closed = AtomicBoolean()

    /** True exactly once, so a connection gets a single peer callback. */
    fun claimStart(): Boolean = !closed.get() && started.compareAndSet(false, true)

    /** Feeds one written chunk; false means it was rejected. */
    @Synchronized
    fun onWrite(chunk: ByteArray): Boolean {
        if (closed.get()) return false
        return try {
            val message = reassembler.feed(chunk)
            // A peer that outruns the reader by a full inbox is dropped.
            val accepted = message == null || inbox.trySend(message).isSuccess
            if (!accepted) close()
            accepted
        } catch (e: IOException) {
            close()
            false
        }
    }

    fun onSent(success: Boolean) {
        sent.trySend(success)
    }

    override suspend fun send(bytes: ByteArray) = sendLock.withLock {
        if (closed.get()) throw IOException("closed")
        val chunks = Framing.chunk(bytes, mtu())
        var complete = false
        try {
            for (chunk in chunks) {
                if (!notify(chunk)) throw IOException("notify failed")
                val ok = withTimeoutOrNull(timeoutMs) { sent.receiveCatching().getOrNull() }
                if (ok != true) throw IOException("notify failed")
            }
            complete = true
        } finally {
            // A half-sent frame cannot be recovered from.
            if (!complete) close()
        }
    }

    override suspend fun receive(): ByteArray = try {
        withTimeout(timeoutMs) { inbox.receive() }
    } catch (e: ClosedReceiveChannelException) {
        throw IOException("closed")
    }

    override fun close() {
        if (shutDown()) disconnect()
    }

    /** The link is already gone: close without asking for a disconnect. */
    fun onDisconnected() {
        shutDown()
    }

    private fun shutDown(): Boolean {
        if (!closed.compareAndSet(false, true)) return false
        inbox.close()
        sent.close()
        return true
    }

    private companion object {
        const val INBOX_CAPACITY = 16
    }
}
