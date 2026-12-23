package mozc.zeroquery.ngram

import com.kazumaproject.mozc.zeroquery.ngram.ZeroQueryNgramBinaryWriter
import com.kazumaproject.mozc.zeroquery.ngram.ZeroQueryNgramDict
import com.kazumaproject.mozc.zeroquery.ngram.ZeroQueryNgramKind
import com.kazumaproject.mozc.zeroquery.ngram.ZeroQueryNgramSourceRow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ZeroQueryNgramBinaryTest {
    @Test
    fun roundTripsBigramsTrigramsAndSupplementaryPlaneOrderCorrectly() {
        // Specifically include fullwidth '！' (U+FF01) and surrogate emoji '😊' (U+1F60A)
        // where UTF-16 String.compareTo disagrees with unsigned UTF-8 / code point order!
        val rows = listOf(
            ZeroQueryNgramSourceRow(2, "お疲れ様", "", "お疲れ様", "です", "です", 3914, ZeroQueryNgramKind.CURATED),
            ZeroQueryNgramSourceRow(2, "お疲れ様", "", "お疲れ様", "でした", "でした", 3866, ZeroQueryNgramKind.CURATED),
            ZeroQueryNgramSourceRow(2, "お疲れ様です", "", "お疲れ様です", "。", "。", 3100, ZeroQueryNgramKind.PARTICLE_OR_PUNCT),
            ZeroQueryNgramSourceRow(3, "雨が降って", "雨が", "降って", "きました", "きました", 4047, ZeroQueryNgramKind.TRIGRAM),
            ZeroQueryNgramSourceRow(2, "！", "", "！", "確認", "かくにん", 1200, ZeroQueryNgramKind.BIGRAM),
            ZeroQueryNgramSourceRow(2, "😊", "", "😊", "ありがとう", "ありがとう", 1100, ZeroQueryNgramKind.BIGRAM),
        )

        val bytes = ZeroQueryNgramBinaryWriter.encode(rows)
        assertEquals(0, bytes.size % 4, "ZQNG v1 binary must be strictly 4-byte aligned")

        val dict = ZeroQueryNgramDict(bytes)
        assertEquals(5, dict.keyCount)
        assertEquals(6, dict.edgeCount)

        val otsukare = dict.lookup("お疲れ様")
        assertEquals(listOf("です", "でした"), otsukare.map { it.target })
        assertEquals(listOf(3914, 3866), otsukare.map { it.quantizedScore })
        assertEquals(ZeroQueryNgramKind.CURATED, otsukare.first().kind)
        assertEquals(
            ZeroQueryNgramKind.PARTICLE_OR_PUNCT,
            dict.lookup("お疲れ様です").single().kind,
        )

        val rain = dict.lookup("雨が降って")
        assertEquals(listOf("きました"), rain.map { it.target })
        assertEquals(ZeroQueryNgramKind.TRIGRAM, rain.single().kind)

        // Verify both U+FF01 and U+1F60A keys are found accurately via unsigned UTF-8 binary search
        assertEquals(listOf("確認"), dict.lookup("！").map { it.target })
        assertEquals(listOf("ありがとう"), dict.lookup("😊").map { it.target })
        assertTrue(dict.lookup("存在しないキー").isEmpty())

        // Corrupting payload must fail CRC32 validation
        val corrupted = bytes.copyOf()
        corrupted[corrupted.size - 1] = (corrupted[corrupted.size - 1].toInt() xor 0x01).toByte()
        assertFailsWith<IllegalArgumentException> {
            ZeroQueryNgramDict(corrupted)
        }

        // Crafted valid-CRC binary with non-monotonic string offsets must also fail validation
        val badOffsets = bytes.copyOf()
        val buf = java.nio.ByteBuffer.wrap(badOffsets).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        buf.putInt(32 + 4, badOffsets.size) // out-of-range interior string offset
        val recomputedCrc = java.util.zip.CRC32().apply {
            update(badOffsets, 32, badOffsets.size - 32)
        }.value.toInt()
        buf.putInt(24, recomputedCrc)
        assertFailsWith<IllegalArgumentException> {
            ZeroQueryNgramDict(badOffsets)
        }
    }
}
