package engine

import com.kazumaproject.buildAndWriteDictionaryArtifacts
import com.kazumaproject.connection_id.ConnectionIdBuilder
import com.kazumaproject.dictionary.TokenArray
import com.kazumaproject.dictionary.models.Dictionary
import com.kazumaproject.engine.KanaKanjiEngine
import com.kazumaproject.mozc.ConnectionMatrix
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class ReverseConversionTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun choosesReadingsUsingKanaTokenPosAndTheConnectionMatrix() {
        val entries = listOf(
            Dictionary("なま", 1, 1, 0, "生"),
            Dictionary("せい", 2, 2, 10, "生"),
            Dictionary("の", 3, 3, 0, "の"),
            Dictionary("びーる", 4, 4, 0, "ビール"),
        )
        val costs = ShortArray(25).apply {
            this[1 * 5 + 0] = 20 // EOS makes せい cheaper in isolation.
            this[2 * 5 + 3] = 50 // 生の and 生ビール instead prefer なま.
            this[2 * 5 + 4] = 50
        }
        val engine = buildEngine(entries, matrix = ConnectionMatrix(5, costs))
        assertEquals("せい", engine.reverseConvert("生"))
        assertEquals("なまの", engine.reverseConvert("生の"))
        assertEquals("なまびーる", engine.reverseConvert("生ビール"))
        assertEquals("なまびーる", engine.reverseConvert("生ﾋﾞｰﾙ"))
        assertEquals("せいびーる", engine.reverseConvert("生びーる")) // No hiragana token for ビール.
    }

    @Test
    fun comparesOverlappingWordsAcrossLoadedDictionariesAndRestoresEachOccurrence() {
        val system = listOf(
            Dictionary("きょう", 0, 0, 1, "今日"),
            Dictionary("こんにち", 0, 0, 20, "今日"),
            Dictionary("きょうと", 0, 0, 50, "京都"),
            Dictionary("みやこ", 0, 0, 5, "都"),
            Dictionary("きょう", 0, 0, 1, "京"),
        )
        val extra = listOf(Dictionary("えき", 0, 0, 2, "駅"))
        val engine = buildEngine(system, extra)
        assertEquals("きょうきょう", engine.reverseConvert("今日今日"))
        assertEquals("きょうみやこえき", engine.reverseConvert("京都駅"))
        assertEquals("今日", engine.nBestPath("こんにち", 1).single())
    }

    @Test
    fun preservesUnknownCodePointsAndPunctuationAndFoldsOnlyKana() {
        val engine = buildEngine(listOf(
            Dictionary("めん", 0, 0, 1, "麺"),
            Dictionary("かっぷめん", 0, 0, 1, "カップ麺"),
            Dictionary("けしごむ", 0, 0, 1, "消しゴム"),
            Dictionary("まる", 0, 0, 1, "。"),
            Dictionary("よし", 0, 0, 1, "𠮷"),
        ))
        assertEquals("", engine.reverseConvert(""))
        assertEquals("ひらがな・ゔぁー", engine.reverseConvert("ひらがな・ｳﾞｧｰ"))
        assertEquals("けしごむ", engine.reverseConvert("消しコ\u3099ム"))
        assertEquals("𠀀よし😊 かっぷめん。\nＡ1", engine.reverseConvert("𠀀𠮷😊 ｶｯﾌﾟ麺。\nＡ1"))
    }

    @Test
    fun looksUpPostingTermIdsEvenWhenTerminalOrderDiffers() {
        // の is inserted first. At depth two, のり precedes あお in the
        // breadth-first trie, while あお precedes のり in the token array.
        val engine = buildEngine(listOf(
            Dictionary("の", 0, 0, 1, "の"),
            Dictionary("あお", 0, 0, 1, "青"),
            Dictionary("のり", 0, 0, 1, "海苔"),
        ))
        assertEquals("あおのり", engine.reverseConvert("青海苔"))
        assertEquals("海", engine.reverseConvert("海"))
    }

    @Test
    fun dateContextCanBeatALongerSurnameFromAnotherDictionary() {
        val engine = buildEngine(
            system = listOf(
                Dictionary("しがつ", 0, 0, 0, "四月"),
                Dictionary("いちにち", 0, 0, 0, "一日"),
                Dictionary("ついたち", 0, 0, 100, "一日"),
            ),
            extra = listOf(Dictionary("わたぬき", 0, 0, -100, "四月一日")),
        )
        assertEquals("しがつついたちまで", engine.reverseConvert("四月一日まで"))
        assertEquals("わたぬきさん", engine.reverseConvert("四月一日さん"))
    }

    @Test
    fun contextCannotSupplyAnAbsentReadingOrLeaveMoreKanjiUnread() {
        val engine = buildEngine(listOf(
            Dictionary("じょうず", 0, 0, 0, "上手"),
            Dictionary("にっぽんばし", 0, 0, 0, "日本橋"),
            Dictionary("おおさかにほんばし", 0, 0, 0, "大阪日本橋"),
        ))
        assertEquals("すてーじのじょうずから", engine.reverseConvert("ステージの上手から"))
        // Only the longer entry can read 大阪 here.
        assertEquals("おおさかにほんばし", engine.reverseConvert("大阪日本橋"))
    }

    private fun buildEngine(
        system: List<Dictionary>,
        extra: List<Dictionary> = emptyList(),
        matrix: ConnectionMatrix = ConnectionMatrix(1, shortArrayOf(0)),
    ): KanaKanjiEngine {
        val all = (system + extra).groupBy { it.yomi }.toSortedMap()
        val pos = directory.resolve("pos_table_for_build.dat").path
        TokenArray().buildPOSTableWithIndex(all, 1, pos)
        TokenArray().buildPOSTable(all, 1, directory.resolve("pos_table.dat").path)
        ConnectionIdBuilder().writeMatrixAsBytes(matrix, directory.resolve("connectionId.dat").path)
        fun write(target: File, entries: List<Dictionary>) {
            target.mkdirs()
            buildAndWriteDictionaryArtifacts(
                entries.groupBy { it.yomi }.toSortedMap(compareBy({ it.length }, { it })),
                target.resolve("yomi.dat").path, target.resolve("tango.dat").path,
                target.resolve("token.dat").path, skipKanaOnlyTango = true, posTableForBuildPath = pos,
            )
        }
        write(directory, system)
        val additional = if (extra.isEmpty()) emptyList() else {
            val target = directory.resolve("extra")
            write(target, extra)
            listOf(target.path)
        }
        return KanaKanjiEngine().apply { buildEngineFromResourceDirectory(directory.path, 1, additional) }
    }
}
