package org.koocheh.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koocheh.security.PhotoSanitizer

/** Turns a picked image into a small JPEG. Re-encoding from pixels leaves the source metadata behind. */
object PhotoStore {
    const val MAX_BYTES = 1500
    private const val DECODE_MAX_PX = 512
    private val SIZES = listOf(128, 96, 80, 64, 48, 32)
    private val QUALITIES = listOf(70, 50, 35, 20)

    /** The largest, then best, encoding within [MAX_BYTES]; null if none fits. */
    fun fit(encode: (maxPx: Int, quality: Int) -> ByteArray): ByteArray? {
        for (size in SIZES) {
            for (quality in QUALITIES) {
                val bytes = encode(size, quality)
                if (bytes.size <= MAX_BYTES) return bytes
            }
        }
        return null
    }

    /** Null if the image is unreadable or cannot be made small enough. */
    suspend fun load(context: Context, uri: Uri): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            fun open() = requireNotNull(context.contentResolver.openInputStream(uri))
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            open().use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > DECODE_MAX_PX) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            val source = requireNotNull(open().use { BitmapFactory.decodeStream(it, null, options) })
            try {
                fit { maxPx, quality -> encode(source, maxPx, quality) }
            } finally {
                source.recycle()
            }
        }.getOrNull()
    }

    /** The placeholder shown before the clear photo; null if it cannot be made within the limit. */
    fun blurred(clear: ByteArray): ByteArray? =
        runCatching { PhotoSanitizer().blurred(clear) }.getOrNull()?.takeIf { it.size <= MAX_BYTES }

    private fun encode(source: Bitmap, maxPx: Int, quality: Int): ByteArray {
        val scale = minOf(1f, maxPx.toFloat() / maxOf(source.width, source.height))
        val scaled = Bitmap.createScaledBitmap(
            source,
            maxOf(1, (source.width * scale).toInt()),
            maxOf(1, (source.height * scale).toInt()),
            true,
        )
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        if (scaled !== source) scaled.recycle()
        return out.toByteArray()
    }
}
