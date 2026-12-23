package com.kazumaproject.mozc.zeroquery.ngram

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.CRC32

enum class ZeroQueryNgramKind(val code: Int, val tiePriority: Int) {
    BIGRAM(0, tiePriority = 1),
    TRIGRAM(1, tiePriority = 2),
    CURATED(2, tiePriority = 3),
    PARTICLE_OR_PUNCT(3, tiePriority = 0),
    ;

    companion object {
        fun fromCode(code: Int): ZeroQueryNgramKind =
            entries.firstOrNull { it.code == code }
                ?: error("Invalid ZeroQueryNgramKind code: $code")
    }
}

data class ZeroQueryNgramSourceRow(
    val order: Int,
    val contextKey: String,
    val prev2: String,
    val prev1: String,
    val target: String,
    val targetReading: String,
    val quantizedScore: Int,
    val kind: ZeroQueryNgramKind,
)

data class ZeroQueryNgramHit(
    val target: String,
    val quantizedScore: Int,
    val kind: ZeroQueryNgramKind,
)

object UnsignedUtf8Comparator : Comparator<ByteArray> {
    override fun compare(left: ByteArray, right: ByteArray): Int {
        val minLen = minOf(left.size, right.size)
        for (i in 0 until minLen) {
            val a = left[i].toInt() and 0xff
            val b = right[i].toInt() and 0xff
            if (a != b) return a - b
        }
        return left.size - right.size
    }
}

/**
 * 4-byte-aligned `ZQNG` v1 binary writer for zero-query Bigram & Trigram continuations.
 *
 * Layout (Little-Endian):
 * - Header (32 B):
 *   - 0..3: Magic `0x474E515A` ("ZQNG")
 *   - 4..7: Version `1`
 *   - 8..11: `stringCount` (< 262,144)
 *   - 12..15: `keyCount`
 *   - 16..19: `edgeCount`
 *   - 20..23: `stringBytesSize`
 *   - 24..27: `crc32` (over everything from byte 32 to EOF)
 *   - 28..31: `flags` (`0`)
 * - String Offsets: `4 B * (stringCount + 1)`
 * - String Pool: `stringBytesSize` padded to 4-byte alignment
 * - Key Table: `8 B * (keyCount + 1)` (`keyStringId: uint32`, `edgeStartIndex: uint32`, trailing sentinel)
 * - Edge Table: `4 B * edgeCount` (`(kind shl 30) or (quantizedScore shl 18) or targetStringId`)
 */
object ZeroQueryNgramBinaryWriter {
    const val MAGIC: Int = 0x474E515A
    const val VERSION: Int = 1
    const val HEADER_SIZE: Int = 32
    const val MAX_STRING_COUNT: Int = 1 shl 18 // 262,144 (18-bit targetStringId)
    const val MAX_SCORE: Int = 4095 // 12-bit score (1..4095)

    fun write(rows: List<ZeroQueryNgramSourceRow>, output: Path): ByteArray {
        val bytes = encode(rows)
        Files.createDirectories(output.parent)
        Files.write(output, bytes)
        return bytes
    }

    fun encode(rows: List<ZeroQueryNgramSourceRow>): ByteArray {
        require(rows.isNotEmpty()) { "Zero-query n-gram rows must not be empty" }

        // Group and deduplicate targets per contextKey, keeping highest score first
        val grouped = HashMap<String, MutableList<ZeroQueryNgramSourceRow>>()
        for (row in rows) {
            require(row.contextKey.isNotBlank()) { "Blank contextKey in zero-query n-gram row" }
            require(row.target.isNotBlank()) { "Blank target in zero-query n-gram row" }
            require(row.contextKey != row.target) {
                "Self-loop zero-query n-gram row is forbidden: '${row.contextKey}' -> '${row.target}'"
            }
            require(row.quantizedScore in 1..MAX_SCORE) {
                "Quantized score out of range [1..$MAX_SCORE]: ${row.quantizedScore}"
            }
            grouped.getOrPut(row.contextKey) { mutableListOf() }.add(row)
        }

        // Collect all unique UTF-8 strings (both keys and targets) and sort by unsigned UTF-8 byte order
        val uniqueStringsMap = HashMap<String, ByteArray>(grouped.size * 2)
        grouped.forEach { (key, list) ->
            uniqueStringsMap.putIfAbsent(key, key.toByteArray(StandardCharsets.UTF_8))
            list.forEach { r ->
                uniqueStringsMap.putIfAbsent(r.target, r.target.toByteArray(StandardCharsets.UTF_8))
            }
        }

        val sortedVocab = uniqueStringsMap.entries
            .sortedWith { a, b -> UnsignedUtf8Comparator.compare(a.value, b.value) }
        val stringCount = sortedVocab.size
        require(stringCount < MAX_STRING_COUNT) {
            "Vocabulary size $stringCount exceeds 18-bit limit ($MAX_STRING_COUNT)"
        }

        val stringToId = HashMap<String, Int>(stringCount * 2)
        var totalStringBytes = 0
        sortedVocab.forEachIndexed { index, entry ->
            stringToId[entry.key] = index
            totalStringBytes += entry.value.size
        }

        val sortedKeys = grouped.keys
            .map { it to stringToId.getValue(it) }
            .sortedBy { it.second }

        val packedEdges = IntArray(rows.size)
        val keyStringIds = IntArray(sortedKeys.size + 1)
        val keyEdgeStarts = IntArray(sortedKeys.size + 1)
        var edgeCursor = 0

        sortedKeys.forEachIndexed { keyIdx, (keyStr, keyId) ->
            keyStringIds[keyIdx] = keyId
            keyEdgeStarts[keyIdx] = edgeCursor

            val candidates = grouped.getValue(keyStr)
                .sortedWith(
                    compareByDescending<ZeroQueryNgramSourceRow> { it.quantizedScore }
                        .thenByDescending { it.kind.tiePriority }
                        .thenBy { stringToId.getValue(it.target) }
                )
            val seenTargets = HashSet<Int>(candidates.size * 2)
            for (cand in candidates) {
                val targetId = stringToId.getValue(cand.target)
                if (!seenTargets.add(targetId)) continue
                val packed = ((cand.kind.code and 0x3) shl 30) or
                    ((cand.quantizedScore and 0xfff) shl 18) or
                    (targetId and 0x3ffff)
                packedEdges[edgeCursor++] = packed
            }
        }
        val keyCount = sortedKeys.size
        val edgeCount = edgeCursor
        keyStringIds[keyCount] = stringCount
        keyEdgeStarts[keyCount] = edgeCount

        val stringOffsetsBytes = (stringCount + 1) * 4
        val paddedStringPoolBytes = (totalStringBytes + 3) and -4
        val keyTableBytes = (keyCount + 1) * 8
        val edgeTableBytes = edgeCount * 4
        val totalSize = HEADER_SIZE + stringOffsetsBytes + paddedStringPoolBytes + keyTableBytes + edgeTableBytes

        val out = ByteArray(totalSize)
        val buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)

        // Write String Offsets & String Pool
        val offsetsPos = HEADER_SIZE
        val poolPos = offsetsPos + stringOffsetsBytes
        var runningStrOffset = 0
        sortedVocab.forEachIndexed { idx, entry ->
            buf.putInt(offsetsPos + idx * 4, runningStrOffset)
            val utf8 = entry.value
            utf8.copyInto(out, destinationOffset = poolPos + runningStrOffset)
            runningStrOffset += utf8.size
        }
        buf.putInt(offsetsPos + stringCount * 4, runningStrOffset)

        // Write Key Table
        val keysPos = poolPos + paddedStringPoolBytes
        for (i in 0..keyCount) {
            buf.putInt(keysPos + i * 8, keyStringIds[i])
            buf.putInt(keysPos + i * 8 + 4, keyEdgeStarts[i])
        }

        // Write Edge Table
        val edgesPos = keysPos + keyTableBytes
        for (i in 0 until edgeCount) {
            buf.putInt(edgesPos + i * 4, packedEdges[i])
        }

        // Compute CRC32 over payload [HEADER_SIZE .. totalSize)
        val crc = CRC32().apply { update(out, HEADER_SIZE, totalSize - HEADER_SIZE) }

        // Write Header
        buf.putInt(0, MAGIC)
        buf.putInt(4, VERSION)
        buf.putInt(8, stringCount)
        buf.putInt(12, keyCount)
        buf.putInt(16, edgeCount)
        buf.putInt(20, totalStringBytes)
        buf.putInt(24, crc.value.toInt())
        buf.putInt(28, 0)

        return out
    }
}

/**
 * Zero-copy `ByteBuffer` reader & verifier for `ZQNG` v1 assets.
 */
class ZeroQueryNgramDict(private val bytes: ByteArray) {
    private val buffer: ByteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val stringCount: Int
    val keyCount: Int
    val edgeCount: Int
    private val stringBytesSize: Int
    private val offsetsPos: Int
    private val poolPos: Int
    private val keysPos: Int
    private val edgesPos: Int

    private val scratchKey = ThreadLocal.withInitial { ByteArray(96) }

    init {
        require(bytes.size >= ZeroQueryNgramBinaryWriter.HEADER_SIZE) {
            "Truncated ZQNG header: size=${bytes.size}"
        }
        require(buffer.getInt(0) == ZeroQueryNgramBinaryWriter.MAGIC) {
            "Invalid ZQNG magic: 0x${Integer.toHexString(buffer.getInt(0))}"
        }
        require(buffer.getInt(4) == ZeroQueryNgramBinaryWriter.VERSION) {
            "Unsupported ZQNG version: ${buffer.getInt(4)}"
        }
        stringCount = buffer.getInt(8)
        keyCount = buffer.getInt(12)
        edgeCount = buffer.getInt(16)
        stringBytesSize = buffer.getInt(20)
        val expectedCrc = buffer.getInt(24).toUInt().toLong()
        require(buffer.getInt(28) == 0) { "Unsupported non-zero ZQNG header flags" }

        require(stringCount in 1 until ZeroQueryNgramBinaryWriter.MAX_STRING_COUNT) {
            "Invalid ZQNG stringCount: $stringCount"
        }
        require(keyCount in 1..stringCount) { "Invalid ZQNG keyCount: $keyCount" }
        require(edgeCount >= keyCount) { "Invalid ZQNG edgeCount: $edgeCount" }
        require(stringBytesSize >= stringCount) { "Invalid ZQNG stringBytesSize: $stringBytesSize" }

        offsetsPos = ZeroQueryNgramBinaryWriter.HEADER_SIZE
        poolPos = offsetsPos + (stringCount + 1) * 4
        val paddedPool = (stringBytesSize + 3) and -4
        keysPos = poolPos + paddedPool
        edgesPos = keysPos + (keyCount + 1) * 8
        val expectedTotal = edgesPos + edgeCount * 4
        require(bytes.size == expectedTotal) {
            "ZQNG size mismatch: expected=$expectedTotal, actual=${bytes.size}"
        }

        val crc = CRC32().apply {
            update(bytes, ZeroQueryNgramBinaryWriter.HEADER_SIZE, bytes.size - ZeroQueryNgramBinaryWriter.HEADER_SIZE)
        }
        require(crc.value == expectedCrc) {
            "ZQNG CRC32 mismatch: expected=$expectedCrc, actual=${crc.value}"
        }

        // Verify monotonic offsets, key ordering, and edge bounds
        require(buffer.getInt(offsetsPos) == 0 && buffer.getInt(offsetsPos + stringCount * 4) == stringBytesSize) {
            "Invalid ZQNG string offset boundaries"
        }
        var prevOffset = 0
        for (i in 1..stringCount) {
            val nextOffset = buffer.getInt(offsetsPos + i * 4)
            require(nextOffset in prevOffset..stringBytesSize) {
                "Non-monotonic ZQNG string offset at index $i: prev=$prevOffset, curr=$nextOffset"
            }
            prevOffset = nextOffset
        }
        require(
            buffer.getInt(keysPos + keyCount * 8) == stringCount &&
                buffer.getInt(keysPos + keyCount * 8 + 4) == edgeCount
        ) {
            "Invalid ZQNG key table sentinel"
        }
        var prevKeyStrId = -1
        var prevEdgeStart = 0
        for (k in 0 until keyCount) {
            val keyStrId = buffer.getInt(keysPos + k * 8)
            val edgeStart = buffer.getInt(keysPos + k * 8 + 4)
            require(keyStrId in (prevKeyStrId + 1) until stringCount) {
                "Invalid or unsorted ZQNG keyStringId at key $k: $keyStrId"
            }
            require(edgeStart in prevEdgeStart..edgeCount) {
                "Non-monotonic ZQNG edgeStartIndex at key $k: $edgeStart"
            }
            prevKeyStrId = keyStrId
            prevEdgeStart = edgeStart
        }
    }

    fun lookup(key: String): List<ZeroQueryNgramHit> {
        if (key.isEmpty()) return emptyList()
        val maxNeeded = key.length * 3
        val scratch = if (maxNeeded <= 256) {
            var cached = scratchKey.get()
            if (cached.size < maxNeeded) {
                cached = ByteArray(256)
                scratchKey.set(cached)
            }
            cached
        } else {
            ByteArray(maxNeeded)
        }
        val utf8Len = encodeUtf8Into(key, scratch)
        if (utf8Len < 0) return emptyList()

        val keyIdx = binarySearchKey(scratch, utf8Len)
        if (keyIdx < 0) return emptyList()

        val startEdge = buffer.getInt(keysPos + keyIdx * 8 + 4)
        val endEdge = buffer.getInt(keysPos + (keyIdx + 1) * 8 + 4)
        if (startEdge >= endEdge) return emptyList()

        val hits = ArrayList<ZeroQueryNgramHit>(endEdge - startEdge)
        for (edgeIdx in startEdge until endEdge) {
            val packed = buffer.getInt(edgesPos + edgeIdx * 4)
            val kindCode = (packed ushr 30) and 0x3
            val score = (packed ushr 18) and 0xfff
            val targetId = packed and 0x3ffff
            hits += ZeroQueryNgramHit(
                target = decodeString(targetId),
                quantizedScore = score,
                kind = ZeroQueryNgramKind.fromCode(kindCode),
            )
        }
        return hits
    }

    fun forEachEntry(consumer: (key: String, hit: ZeroQueryNgramHit) -> Unit) {
        for (keyIdx in 0 until keyCount) {
            val keyStrId = buffer.getInt(keysPos + keyIdx * 8)
            val keyStr = decodeString(keyStrId)
            val startEdge = buffer.getInt(keysPos + keyIdx * 8 + 4)
            val endEdge = buffer.getInt(keysPos + (keyIdx + 1) * 8 + 4)
            for (edgeIdx in startEdge until endEdge) {
                val packed = buffer.getInt(edgesPos + edgeIdx * 4)
                val kindCode = (packed ushr 30) and 0x3
                val score = (packed ushr 18) and 0xfff
                val targetId = packed and 0x3ffff
                consumer(
                    keyStr,
                    ZeroQueryNgramHit(
                        target = decodeString(targetId),
                        quantizedScore = score,
                        kind = ZeroQueryNgramKind.fromCode(kindCode),
                    ),
                )
            }
        }
    }

    private fun binarySearchKey(targetUtf8: ByteArray, targetLen: Int): Int {
        var low = 0
        var high = keyCount - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val strId = buffer.getInt(keysPos + mid * 8)
            val cmp = comparePoolString(strId, targetUtf8, targetLen)
            when {
                cmp < 0 -> low = mid + 1
                cmp > 0 -> high = mid - 1
                else -> return mid
            }
        }
        return -1
    }

    private fun comparePoolString(stringId: Int, query: ByteArray, queryLen: Int): Int {
        val start = buffer.getInt(offsetsPos + stringId * 4)
        val end = buffer.getInt(offsetsPos + (stringId + 1) * 4)
        val poolLen = end - start
        val minLen = minOf(poolLen, queryLen)
        val base = poolPos + start
        for (i in 0 until minLen) {
            val a = bytes[base + i].toInt() and 0xff
            val b = query[i].toInt() and 0xff
            if (a != b) return a - b
        }
        return poolLen - queryLen
    }

    private fun decodeString(stringId: Int): String {
        require(stringId in 0 until stringCount) {
            "ZQNG targetStringId out of bounds: $stringId (stringCount=$stringCount)"
        }
        val start = buffer.getInt(offsetsPos + stringId * 4)
        val end = buffer.getInt(offsetsPos + (stringId + 1) * 4)
        return String(bytes, poolPos + start, end - start, StandardCharsets.UTF_8)
    }

    private fun encodeUtf8Into(str: String, dst: ByteArray): Int {
        var pos = 0
        var i = 0
        while (i < str.length) {
            val ch = str[i]
            val cp = if (ch.isHighSurrogate() && i + 1 < str.length && str[i + 1].isLowSurrogate()) {
                Character.toCodePoint(ch, str[++i])
            } else if (ch.isSurrogate()) {
                return -1
            } else {
                ch.code
            }
            when {
                cp < 0x80 -> dst[pos++] = cp.toByte()
                cp < 0x800 -> {
                    dst[pos++] = (0xc0 or (cp ushr 6)).toByte()
                    dst[pos++] = (0x80 or (cp and 0x3f)).toByte()
                }
                cp < 0x10000 -> {
                    dst[pos++] = (0xe0 or (cp ushr 12)).toByte()
                    dst[pos++] = (0x80 or ((cp ushr 6) and 0x3f)).toByte()
                    dst[pos++] = (0x80 or (cp and 0x3f)).toByte()
                }
                else -> {
                    dst[pos++] = (0xf0 or (cp ushr 18)).toByte()
                    dst[pos++] = (0x80 or ((cp ushr 12) and 0x3f)).toByte()
                    dst[pos++] = (0x80 or ((cp ushr 6) and 0x3f)).toByte()
                    dst[pos++] = (0x80 or (cp and 0x3f)).toByte()
                }
            }
            i++
        }
        return pos
    }
}
