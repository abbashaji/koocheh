package org.koocheh.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koocheh.crypto.CryptoBackend
import org.koocheh.crypto.Role
import org.koocheh.crypto.SecureSession
import org.koocheh.crypto.SecureSessionFactory
import org.koocheh.transport.BleProtocol
import org.koocheh.transport.PeerChannel
import java.io.IOException

/**
 * Encrypts a [PeerChannel] with the ephemeral [SecureSession] handshake.
 *
 * **Not authenticated (for the audit):** each connection uses a fresh throwaway static key and the
 * peer's key is not checked. This hides traffic from a passive eavesdropper only. An active
 * man-in-the-middle is NOT stopped: it can run one handshake with each side and read or change
 * everything.
 */
object SecureChannel {
    /** Bytes the session adds to each message: 8-byte counter and 16-byte tag. */
    private const val OVERHEAD_BYTES = 24

    /** Largest message that still fits one exchange of the raw channel once encrypted. */
    const val MAX_PLAIN_BYTES = BleProtocol.MAX_EXCHANGE_BYTES - OVERHEAD_BYTES

    /**
     * Runs the handshake over [raw]; the two peers must pass opposite [initiator] values.
     * On any failure [raw] is closed. Failures are reported as [IOException].
     */
    suspend fun wrap(raw: PeerChannel, initiator: Boolean, backend: CryptoBackend): PeerChannel =
        closingOnFailure(raw) { Encrypted(raw, handshake(raw, initiator, backend)) }

    private suspend fun handshake(raw: PeerChannel, initiator: Boolean, backend: CryptoBackend): SecureSession {
        val throwaway = backend.dhKeypair()
        try {
            val role = if (initiator) Role.INITIATOR else Role.RESPONDER
            val state = SecureSessionFactory(backend).start(role, throwaway, null)
            if (initiator) {
                raw.send(checkNotNull(state.next(null)))
                state.next(raw.receive())
            } else {
                raw.send(checkNotNull(state.next(raw.receive())))
            }
            return checkNotNull(state.session())
        } finally {
            throwaway.destroy()
        }
    }

    private suspend fun <T> closingOnFailure(raw: PeerChannel, block: suspend () -> T): T =
        try {
            block()
        } catch (e: CancellationException) {
            raw.close()
            throw e
        } catch (e: IOException) {
            raw.close()
            throw e
        } catch (e: Exception) {
            raw.close()
            throw IOException("secure channel failed", e)
        }

    /** A failed or cancelled call closes the channel, because the message counters may no longer match. */
    private class Encrypted(private val raw: PeerChannel, private val session: SecureSession) : PeerChannel {
        private val sending = Mutex()
        private val receiving = Mutex()

        @Volatile
        private var closed = false

        override suspend fun send(bytes: ByteArray) {
            // Checked before encrypting, so a refused message does not advance the counter.
            if (bytes.size > MAX_PLAIN_BYTES) throw IOException("message too large")
            // The lock keeps wire order equal to counter order.
            sending.withLock { guarded { raw.send(session.encrypt(bytes)) } }
        }

        override suspend fun receive(): ByteArray =
            receiving.withLock { guarded { session.decrypt(raw.receive()) } }

        override fun close() {
            closed = true
            raw.close()
        }

        private suspend fun <T> guarded(block: suspend () -> T): T {
            if (closed) throw IOException("channel closed")
            var done = false
            try {
                return closingOnFailure(raw, block).also { done = true }
            } finally {
                if (!done) closed = true
            }
        }
    }
}
