package org.koocheh.invites

import org.koocheh.model.ContextId

/**
 * One install's side of the invite ceremony. Every link of a chain must be signed by the key the
 * previous link invited, starting at [founderKey]. An empty founder key trusts nothing.
 * Expiry and single use apply to the newest link only: membership outlives the invite that gave it.
 */
class InviteMember(
    private val signer: InviteSigner,
    private val founderKey: ByteArray,
    private val context: ContextId,
    private val store: InviteIdentityStore,
    private val used: NonceLedger,
    private val issued: NonceLedger,
    private val newKeys: () -> Pair<ByteArray, ByteArray>,
) {
    @Synchronized
    fun publicKey(): ByteArray = identity().publicKey.copyOf()

    /** True for the founder, and for an install whose stored chain still verifies. */
    @Synchronized
    fun isMember(): Boolean = isMember(identity())

    @Synchronized
    fun activate(text: String, nowMs: Long): InviteResult {
        val links = InviteChain.decodeText(text)
        if (links.isNullOrEmpty()) return InviteResult.Malformed
        val me = identity()
        checkChain(links)?.let { return it }
        val verifier = InviteVerifier(signer, contextKeyOf(context), used)
        val result = verifier.verify(links.last(), me.publicKey, nowMs)
        if (result is InviteResult.Valid) store.save(InviteIdentity(me.publicKey, me.secretKey, links))
        return result
    }

    /** The invite text for the newcomer's key code, or null when this install may not issue it. */
    @Synchronized
    fun issue(keyCode: String, nowMs: Long): String? {
        val invitee = InviteKeyCode.decode(keyCode) ?: return null
        val me = identity()
        if (!isMember(me) || me.chain.size >= MAX_INVITE_DEPTH) return null
        if (invitee.contentEquals(me.publicKey)) return null
        val token = InviteIssuer(signer, me.publicKey, me.secretKey, issued).issue(context, invitee, nowMs)
        return InviteChain.encodeText(me.chain + token)
    }

    private fun isMember(me: InviteIdentity): Boolean {
        if (founderKey.isNotEmpty() && me.publicKey.contentEquals(founderKey)) return true
        val last = me.chain.lastOrNull() ?: return false
        return last.inviteePublicKey.contentEquals(me.publicKey) && checkChain(me.chain) == null
    }

    /** Null when the chain is sound. */
    private fun checkChain(links: List<InviteToken>): InviteResult? {
        if (founderKey.isEmpty() || links.size > MAX_INVITE_DEPTH) return InviteResult.Untrusted
        var issuer = founderKey
        for (link in links) {
            if (link.version != INVITE_VERSION) return InviteResult.Malformed
            if (!link.issuerPublicKey.contentEquals(issuer)) return InviteResult.Untrusted
            if (!signer.verify(link.issuerPublicKey, link.signedBytes(), link.signature)) {
                return InviteResult.BadSignature
            }
            if (link.contextKey != contextKeyOf(context)) return InviteResult.WrongContext
            issuer = link.inviteePublicKey
        }
        return null
    }

    private fun identity(): InviteIdentity = store.load() ?: newKeys().let { (publicKey, secretKey) ->
        InviteIdentity(publicKey, secretKey).also(store::save)
    }
}
