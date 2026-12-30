package org.koocheh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.koocheh.data.PhotoStore

class PhotoStoreTest {
    @Test
    fun takesTheFirstEncodingThatFits() {
        val out = PhotoStore.fit { maxPx, quality -> ByteArray(maxPx * quality / 4) }
        // 128px gives 2240 at 70 and 1600 at 50; 1120 at 35 is the first to fit.
        assertEquals(1120, out!!.size)
    }

    @Test
    fun acceptsExactlyTheLimit() {
        val out = PhotoStore.fit { _, _ -> ByteArray(PhotoStore.MAX_BYTES) }
        assertEquals(PhotoStore.MAX_BYTES, out!!.size)
    }

    @Test
    fun givesNothingWhenNoEncodingFits() {
        assertNull(PhotoStore.fit { _, _ -> ByteArray(PhotoStore.MAX_BYTES + 1) })
    }
}
