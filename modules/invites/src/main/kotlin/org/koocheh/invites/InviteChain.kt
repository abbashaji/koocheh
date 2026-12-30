package org.koocheh.invites

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.Base64

/** Longest accepted chain, counting the invite itself. */
const val MAX_INVITE_DEPTH: Int = 8

private const val KEY_PREFIX = "kk1:"
private const val PUBLIC_KEY_BYTES = 32

/** A chain is ordered from the founder's link to the newest one. */
object InviteChain {
    fun encode(links: List<InviteToken>): ByteArray {
        require(links.size <= MAX_INVITE_DEPTH) { "chain too long" }
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        out.writeByte(links.size)
        links.forEach {
            val link = QrCodec.encode(it)
            out.writeShort(link.size)
            out.write(link)
        }
        return bytes.toByteArray()
    }

    /** Returns null for any malformed input. */
    fun decode(bytes: ByteArray): List<InviteToken>? = try {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        val count = input.readUnsignedByte()
        if (count > MAX_INVITE_DEPTH) {
            null
        } else {
            val links = (0 until count).map {
                val link = ByteArray(input.readUnsignedShort())
                input.readFully(link)
                QrCodec.decode(link)
            }
            if (input.read() != -1 || links.any { it == null }) null else links.filterNotNull()
        }
    } catch (e: IOException) {
        null
    }

    fun encodeText(links: List<InviteToken>): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(encode(links))

    fun decodeText(text: String): List<InviteToken>? = try {
        decode(Base64.getUrlDecoder().decode(text.trim()))
    } catch (e: IllegalArgumentException) {
        null
    }
}

/** The text a newcomer shows so that a member can bind an invite to their key. */
object InviteKeyCode {
    fun encode(publicKey: ByteArray): String =
        KEY_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(publicKey)

    fun decode(text: String): ByteArray? {
        val trimmed = text.trim()
        if (!trimmed.startsWith(KEY_PREFIX)) return null
        return try {
            Base64.getUrlDecoder().decode(trimmed.removePrefix(KEY_PREFIX)).takeIf { it.size == PUBLIC_KEY_BYTES }
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}

/** A square QR code; [dark] is row by row. Keeps zxing types out of the callers. */
class QrPixels(val size: Int, val dark: BooleanArray) {
    companion object {
        fun of(text: String, size: Int = 900): QrPixels {
            val matrix = QRCodeWriter().encode(
                text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 2),
            )
            val width = matrix.width
            return QrPixels(width, BooleanArray(width * width) { matrix.get(it % width, it / width) })
        }
    }
}
