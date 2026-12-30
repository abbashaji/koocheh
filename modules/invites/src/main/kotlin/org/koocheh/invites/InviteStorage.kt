package org.koocheh.invites

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Used nonces on disk, one hex line each. Fails closed: an I/O error counts as already used. */
class FileNonceLedger(private val file: File) : NonceLedger {
    @Synchronized
    override fun tryRecord(nonce: ByteArray): Boolean = try {
        val hex = nonce.joinToString("") { "%02x".format(it) }
        if (file.exists() && file.useLines { lines -> lines.any { it == hex } }) {
            false
        } else {
            file.parentFile?.mkdirs()
            FileOutputStream(file, true).use {
                // The leading newline isolates this entry from a half-written earlier one.
                it.write("\n$hex\n".toByteArray())
                it.fd.sync()
            }
            true
        }
    } catch (e: IOException) {
        false
    }
}

/** This install's signing key and the chain that admitted it. */
class InviteIdentity(
    val publicKey: ByteArray,
    val secretKey: ByteArray,
    val chain: List<InviteToken> = emptyList(),
) {
    override fun toString(): String = "InviteIdentity(redacted)"
}

/** The identity in one file, encrypted by the caller's [wrap] (an Android Keystore key in the app). */
class InviteIdentityStore(
    private val file: File,
    private val wrap: (ByteArray) -> ByteArray,
    private val unwrap: (ByteArray) -> ByteArray,
) {
    /** Null when nothing is stored. An unreadable file throws, so it is never silently replaced. */
    fun load(): InviteIdentity? {
        if (!file.exists()) return null
        val input = DataInputStream(ByteArrayInputStream(unwrap(file.readBytes())))
        fun field() = ByteArray(input.readInt()).also { input.readFully(it) }
        val publicKey = field()
        val secretKey = field()
        val chain = checkNotNull(InviteChain.decode(field())) { "stored chain is damaged" }
        return InviteIdentity(publicKey, secretKey, chain)
    }

    fun save(identity: InviteIdentity) {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        listOf(identity.publicKey, identity.secretKey, InviteChain.encode(identity.chain)).forEach {
            out.writeInt(it.size)
            out.write(it)
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeBytes(wrap(bytes.toByteArray()))
        if (!tmp.renameTo(file)) throw IOException("could not store the invite identity")
    }
}
