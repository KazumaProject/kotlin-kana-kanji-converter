package integration

import com.kazumaproject.Louds.LOUDS
import com.kazumaproject.Louds.with_term_id.LOUDSWithTermId
import com.kazumaproject.buildAndWriteDictionaryArtifacts
import com.kazumaproject.dictionary.TokenArray
import com.kazumaproject.dictionary.models.Dictionary
import com.kazumaproject.hiraToKata
import java.io.BufferedInputStream
import java.io.FileInputStream
import java.io.ObjectInputStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DictionarySentinelAndOrderTest {

    @Test
    fun exactSentinelsPreserveKanaVariantsAndAlignLeafOrderAndSortedSiblings() {
        val tempDir = Files.createTempDirectory("dict-sentinel-order-")
        try {
            val entries = listOf(
                Dictionary("ばいおりん", 1, 1, 5400, "バイオリン"),
                Dictionary("ばいおりん", 1, 1, 6400, "ヴァイオリン"),
                Dictionary("さーばー", 1, 1, 4000, "サーバー"),
                Dictionary("さーばー", 1, 1, 4200, "サーバ"),
                Dictionary("さーばー", 1, 1, 4300, "サーヴァー"),
                Dictionary("ずつ", 1, 1, 100, "ずつ"),
                Dictionary("ずつ", 1, 1, 1400, "づつ"),
                Dictionary("えゔぁ", 1, 1, 3400, "エヴァ"),
                Dictionary("えー", 1, 1, 5000, "E\u0301"),
                Dictionary("あか", 1, 1, 3000, "赤"),
                Dictionary("あお", 1, 1, 3000, "青"),
                Dictionary("ん", 1, 1, 3000, "ん"),
                Dictionary("あ", 1, 1, 3000, "あ"),
            ).groupBy { it.yomi }.toSortedMap(compareBy({ it.length }, { it }))

            val posBuildPath = tempDir.resolve("pos_build.dat").toString()
            val yomiPath = tempDir.resolve("yomi.dat").toString()
            val tangoPath = tempDir.resolve("tango.dat").toString()
            val tokenPath = tempDir.resolve("token.dat").toString()

            TokenArray().buildPOSTableWithIndex(entries, mode = 1, outputPath = posBuildPath)
            buildAndWriteDictionaryArtifacts(
                dictionaryList = entries,
                yomiOutputPath = yomiPath,
                tangoOutputPath = tangoPath,
                tokenOutputPath = tokenPath,
                mode = 1,
                skipKanaOnlyTango = true,
                posTableForBuildPath = posBuildPath,
            )

            val yomi = ObjectInputStream(BufferedInputStream(FileInputStream(yomiPath))).use {
                LOUDSWithTermId().readExternalNotCompress(it)
            }
            val tango = ObjectInputStream(BufferedInputStream(FileInputStream(tangoPath))).use {
                LOUDS().readExternalNotCompress(it)
            }
            val token = TokenArray().apply {
                ObjectInputStream(BufferedInputStream(FileInputStream(tokenPath))).use {
                    readExternalNotCompressStrict(it)
                }
            }

            // 1. termIds must be exact 1..N identity aligned to BFS leaf order
            assertEquals(entries.size, yomi.termIdsSave.size)
            for (i in yomi.termIdsSave.indices) {
                assertEquals(i + 1, yomi.termIdsSave[i], "termId at leaf index $i must be ${i + 1}")
            }

            // 2. All sibling ranges in yomi LOUDS must be strictly sorted in UTF-16 order
            var pos = 2
            var labelIdx = 2
            while (pos < yomi.LBS.length()) {
                var prevChar: Char? = null
                while (pos < yomi.LBS.length() && yomi.LBS[pos]) {
                    val ch = yomi.labels[labelIdx]
                    if (prevChar != null) {
                        assertTrue(prevChar < ch, "Unsorted siblings at bit $pos: '$prevChar' >= '$ch'")
                    }
                    prevChar = ch
                    pos++
                    labelIdx++
                }
                pos++ // skip 0 delimiter
            }

            // 3. Reconstruct every reading and confirm zero surface corruption
            fun lookupSurfaces(reading: String): List<String> {
                val nodeIdx = yomi.getNodeIndex(reading)
                assertTrue(nodeIdx > 0, "Missing reading: $reading")
                val termId = yomi.getTermId(nodeIdx)
                return token.getListDictionaryByYomiTermId(termId).map { t ->
                    when (t.nodeId) {
                        -2 -> reading
                        -1 -> reading.hiraToKata()
                        else -> tango.getLetter(t.nodeId)
                    }
                }
            }

            assertEquals(listOf("バイオリン", "ヴァイオリン"), lookupSurfaces("ばいおりん"))
            assertEquals(listOf("サーバー", "サーバ", "サーヴァー"), lookupSurfaces("さーばー"))
            assertEquals(listOf("ずつ", "づつ"), lookupSurfaces("ずつ"))
            assertEquals(listOf("エヴァ"), lookupSurfaces("えゔぁ"))
            assertEquals(listOf("É"), lookupSurfaces("えー"))
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun truncatedRegionNoFragmentsAreExcludedWhileValidPlaceNamesAndParticlesRemain() {
        val pos1924 = com.kazumaproject.IdDefConstants.`名詞,固有名詞,地域,一般,*,*,*`
        assertTrue(com.kazumaproject.BaselineDictionaryInputs.isTruncatedRegionNoFragment(pos1924, pos1924, "仲の"))
        assertTrue(com.kazumaproject.BaselineDictionaryInputs.isTruncatedRegionNoFragment(pos1924, pos1924, "上の"))
        assertTrue(com.kazumaproject.BaselineDictionaryInputs.isTruncatedRegionNoFragment(pos1924, pos1924, "春の"))
        kotlin.test.assertFalse(com.kazumaproject.BaselineDictionaryInputs.isTruncatedRegionNoFragment(pos1924, pos1924, "中野"))
        kotlin.test.assertFalse(com.kazumaproject.BaselineDictionaryInputs.isTruncatedRegionNoFragment(pos1924, pos1924, "上野"))
        kotlin.test.assertFalse(com.kazumaproject.BaselineDictionaryInputs.isTruncatedRegionNoFragment(pos1924, pos1924, "仲の町"))
        kotlin.test.assertFalse(com.kazumaproject.BaselineDictionaryInputs.isTruncatedRegionNoFragment(pos1924, pos1924, "みの"))
        kotlin.test.assertFalse(com.kazumaproject.BaselineDictionaryInputs.isTruncatedRegionNoFragment(pos1924, pos1924, "すすきの"))
        kotlin.test.assertFalse(com.kazumaproject.BaselineDictionaryInputs.isTruncatedRegionNoFragment(1851, 1851, "仲の"))
    }
}
