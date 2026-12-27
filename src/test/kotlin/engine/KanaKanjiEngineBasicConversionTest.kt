package engine

import com.kazumaproject.Louds.LOUDS
import com.kazumaproject.Louds.with_term_id.LOUDSWithTermId
import com.kazumaproject.dictionary.TokenArray
import com.kazumaproject.engine.ConversionPathNode
import com.kazumaproject.engine.KanaKanjiEngine
import com.kazumaproject.graph.GraphBuilder
import java.io.File
import java.io.ObjectInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class KanaKanjiEngineBasicConversionTest {
    @Test
    fun bestPathMatchesJapaneseKeyboardBasicConversionGoldenCases() {
        assertBestPath(
            input = "へんかん",
            value = "変換",
            nodes = listOf(
                expectedNode("へんかん", "変換", 1845, 1845, 0, 5140, 0, 4),
            ),
        )
        assertBestPath(
            input = "きょう",
            value = "今日",
            nodes = listOf(
                expectedNode("きょう", "今日", 1913, 1913, 121, 4326, 0, 3),
            ),
        )
        assertBestPath(
            input = "わたしは",
            value = "私は",
            nodes = listOf(
                expectedNode("わたし", "私", 1902, 1902, 263, 3753, 0, 3),
                expectedNode("は", "は", 283, 283, 0, 4423, 3, 4),
            ),
        )
        assertBestPath(
            input = "やまだたろう",
            value = "山田太郎",
            nodes = listOf(
                expectedNode("やまだ", "山田", 1923, 1923, 2899, 5562, 0, 3),
                expectedNode("たろう", "太郎", 1922, 1922, 2988, 8983, 3, 6),
            ),
        )
    }

    @Test
    fun conversionPreferenceRegressionCases() {
        assertEquals("目の前", engine.viterbiAlgorithm("めのまえ"))

        // The generator's engine does not load system_ngram.dat. These
        // candidates are promoted by JapaneseKeyboard after this project
        // packages the generated scoreless n-gram asset.
        mapOf(
            "でいうと" to "でいうと",
            "いります" to "いります",
            "いんくじぇっとし" to "インクジェット紙",
        ).forEach { (input, expected) ->
            assertTrue(
                expected in engine.nBestPath(input, 64),
                "Candidate must remain available for system n-gram reranking: $input -> $expected",
            )
        }
    }

    @Test
    fun kansaiNenUsesAnExplanatoryParticleAnalysisAfterPredicates() {
        mapOf(
            "やめるねん" to "やめるねん",
            "とめるねん" to "止めるねん",
            "するねん" to "するねん",
            "くるねん" to "くるねん",
            "いくねん" to "行くねん",
            "よむねん" to "読むねん",
            "たかいねん" to "高いねん",
        ).forEach { (input, expected) ->
            assertEquals(expected, engine.viterbiAlgorithm(input), input)
        }

        val particle = engine.convert("やめるねん").bestPath.last()
        assertEquals("ねん", particle.key)
        assertEquals("ねん", particle.value)
        assertEquals(424, particle.lid)
        assertEquals(423, particle.rid)
        assertEquals(400, particle.wcost)
    }

    @Test
    fun kansaiNenAnalysisPreservesYearAndLexicalNenConversions() {
        mapOf(
            "ねん" to "年",
            "さんねん" to "3年",
            "きょねん" to "去年",
            "らいねん" to "来年",
            "ねんど" to "年度",
            "ねんかん" to "年間",
            "ねんきん" to "年金",
            "ねんれい" to "年齢",
            "やめるねんど" to "やめる年度",
            "やめるねんかん" to "やめる年間",
            "しねん" to "思念",
            "じゃねん" to "邪念",
        ).forEach { (input, expected) ->
            assertEquals(expected, engine.viterbiAlgorithm(input), input)
        }

        assertTrue("やめる年" in engine.nBestPath("やめるねん", 64))
        assertTrue("止める年" in engine.nBestPath("とめるねん", 64))
    }

    @Test
    fun nBestReturnsBasicCandidatesInCostOrder() {
        assertEquals(
            listOf("変換", "返還", "偏官"),
            engine.nBestPath("へんかん", 3),
        )
        assertEquals(emptyList(), engine.nBestPath("へんかん", 0))
    }

    @Test
    fun seitekiAndStaticTypingRankFirst() {
        val candidates = engine.nBestPath("せいてき", 8)
        assertEquals("静的", candidates.first())
        assertTrue("性的" in candidates)
        assertEquals("静的型付け", engine.nBestPath("せいてきかたづけ", 8).first())
    }

    @Test
    fun mikomittoRanksUncommittedFirstAsOneWord() {
        assertEquals("未コミット", engine.nBestPath("みこみっと", 8).first())
        val word = engine.convert("みこみっと").bestPath.single()
        assertEquals("みこみっと", word.key)
        assertEquals("未コミット", word.value)
    }

    @Test
    fun okottaAndOkotteIncludeBothCommonVerbs() {
        for (ending in listOf("た", "て")) {
            val candidates = engine.nBestPath("おこっ$ending", 2)
            assertEquals(setOf("起こっ$ending", "怒っ$ending"), candidates.toSet())
        }
    }

    @Test
    fun himonoPrefersTheCommonNounOverHimoAndNo() {
        val word = engine.convert("ひもの").bestPath.single()
        assertEquals("干物", word.value)
        assertEquals(1851, word.lid)
        assertEquals(1851, word.rid)
        assertEquals(5400, word.wcost)

        val candidates = engine.nBestPath("ひもの", 10)
        assertEquals("干物", candidates.first())
        assertTrue("紐の" in candidates)
    }

    @Test
    fun commonNounsKeepTheirAdjustedCostsAndSingleWordPaths() {
        fun checkReading(reading: String, surface: String, cost: Int, split: String) {
            val word = engine.convert(reading).bestPath.single()
            assertEquals(surface, word.value, reading)
            assertEquals(1851, word.lid, reading)
            assertEquals(1851, word.rid, reading)
            assertEquals(cost, word.wcost, reading)
            val candidates = engine.nBestPath(reading, 4)
            assertEquals(surface, candidates.first(), reading)
            assertTrue(split in candidates, reading)
        }

        checkReading("いもの", "鋳物", 5738, "芋の")
        checkReading("すその", "裾野", 5587, "裾の")
        checkReading("あんきも", "あん肝", 6998, "暗記も")
        checkReading("いたで", "痛手", 5795, "板で")
        checkReading("いちや", "一夜", 5433, "位置や")
        checkReading("いもに", "芋煮", 6039, "芋に")
        checkReading("くつや", "靴屋", 6253, "靴や")
        checkReading("しょうげきは", "衝撃波", 5658, "衝撃は")
        checkReading("へきが", "壁画", 5304, "壁が")
    }

    @Test
    fun properNounsRemainAvailableAlongsideTheSplitReadings() {
        val resources = File("src/main/resources")
        fun open(file: String) = ObjectInputStream(resources.resolve(file).inputStream().buffered())
        val yomi = open("yomi.dat").use { LOUDSWithTermId().readExternalNotCompress(it) }
        val tango = open("tango.dat").use { LOUDS().readExternalNotCompress(it) }
        val tokens = TokenArray().apply {
            open("token.dat").use { readExternalNotCompressStrict(it) }
            readPOSTable(mode = 1, inputPath = resources.resolve("pos_table.dat").path)
        }

        fun checkReading(reading: String, name: String, pos: Int, cost: Int, split: String) {
            val graph = GraphBuilder().constructGraph(reading, yomi, tango, tokens)
            val entry = graph[reading.length].flatten().single { it.key == reading && it.tango == name }
            assertEquals(pos, entry.l.toInt(), reading)
            assertEquals(pos, entry.r.toInt(), reading)
            assertEquals(cost, entry.wcost, reading)

            // This engine does not apply JapaneseKeyboard's bunsetsu suffix penalty.
            val candidates = engine.nBestPath(reading, 32)
            assertEquals(split, candidates.first(), reading)
            assertTrue(name in candidates, reading)
        }

        checkReading("ひものがわ", "日物川", 1924, 8247, "干物側")
        checkReading("すそのたい", "裾野平", 1920, 8618, "裾野帯")
    }

    @Test
    fun idiomsAndWaitingExpressionsKeepTheirFullReading() {
        mapOf(
            "いじをとおす" to "意地を通す",
            "いじをとおし" to "意地を通し",
            "はなをあかす" to "鼻を明かす",
            "ようりょうをえる" to "要領を得る",
            "きけんをおかす" to "危険を冒す",
            "きげんをなおす" to "機嫌を直す",
            "しゅうはをおくれ" to "秋波を送れ",
            "ちんもくをやぶれ" to "沈黙を破れ",
            "かいとうまち" to "回答待ち",
            "れんらくまち" to "連絡待ち",
            "かくにんまち" to "確認待ち",
            "よやくまち" to "予約待ち",
            "れんさいもの" to "連載もの",
        ).forEach { (reading, expected) ->
            assertEquals(expected, engine.convert(reading).bestPath.single().value, reading)
        }
    }

    @Test
    fun nazunaConvertsAsACommonNoun() {
        val word = engine.convert("なずな").bestPath.single()
        assertEquals("なずな", word.key)
        assertEquals("なずな", word.value)
        assertEquals(1851, word.lid)
        assertEquals(1851, word.rid)

        assertEquals(listOf("なずな", "ナズナ", "薺"), engine.nBestPath("なずな", 3))
    }

    @Test
    fun nazunaNoHanaRanksFirst() {
        assertEquals("なずなの花", engine.nBestPath("なずなのはな", 10).first())
        val path = engine.convert("なずなのはな").bestPath
        assertEquals(listOf("なずな", "の", "花"), path.map { it.value })
        assertEquals(1851, path.first().lid)
        assertEquals(1851, path.first().rid)
    }

    @Test
    fun shitaIsFirstAndShitaDownIsSecond() {
        assertEquals(listOf("した", "下"), engine.nBestPath("した", 2))
    }

    @Test
    fun peAndHinshiPreferRequestedSpellingsWhileRetainingAlternatives() {
        assertEquals(listOf("ぺ", "ペ"), engine.nBestPath("ぺ", 2))
        assertEquals(listOf("品詞", "瀕死"), engine.nBestPath("ひんし", 2))
    }

    @Test
    fun hiraganaPreferencesPreserveCompoundConversions() {
        mapOf(
            "しろい" to "白い",
            "しろくろ" to "白黒",
            "しろあり" to "シロアリ",
            "なのかな" to "なのかな",
            "なのかもしれない" to "なのかもしれない",
        ).forEach { (input, expected) ->
            assertEquals(expected, engine.nBestPath(input, 1).single(), input)
        }
    }

    @Test
    fun literalIuKotoPrecedesDictionaryIuKoto() {
        assertEquals(listOf("いうこと", "言うこと"), engine.nBestPath("いうこと", 2))
        assertEquals("いうこと", engine.viterbiAlgorithm("いうこと"))
    }

    @Test
    fun houseDemolitionExistsInTheSystemCandidatePool() {
        val candidates = engine.nBestPath("いえをかいたい", 64)

        assertTrue("家を解体" in candidates, "System n-gram can only rerank candidates that already exist")
    }

    @Test
    fun trajectoryCandidatesExistForSystemNgramReranking() {
        mapOf(
            "ゆびのきせき" to "指の軌跡",
            "たいやのきせき" to "タイヤの軌跡",
            "きせきにそって" to "軌跡に沿って",
        ).forEach { (input, expected) ->
            assertTrue(
                expected in engine.nBestPath(input, 64),
                "Candidate must remain available for system n-gram reranking: $input -> $expected",
            )
        }
    }

    @Test
    fun aiAndOaAreAvailableForTheirReadings() {
        val candidates = engine.nBestPath("えーあい", 64)
        assertTrue("AI" in candidates)
        assertTrue("OA" !in candidates)
        assertTrue("OA" in engine.nBestPath("おーえい", 64))
    }

    @Test
    fun englishReadingCandidatesAreNotMergedIntoTheSystemDictionary() {
        assertTrue("car" !in engine.nBestPath("かー", 64))
    }

    private fun assertBestPath(
        input: String,
        value: String,
        nodes: List<ConversionPathNode>,
    ) {
        val result = engine.convert(input)

        assertEquals(value, result.value)
        assertEquals(nodes, result.bestPath)
        assertEquals(value, engine.viterbiAlgorithm(input))
    }

    private fun expectedNode(
        key: String,
        value: String,
        lid: Int,
        rid: Int,
        wcost: Int,
        cost: Int,
        start: Int,
        end: Int,
    ): ConversionPathNode =
        ConversionPathNode(
            key = key,
            value = value,
            lid = lid,
            rid = rid,
            wcost = wcost,
            cost = cost,
            start = start,
            end = end,
        )

    private companion object {
        val engine: KanaKanjiEngine by lazy {
            KanaKanjiEngine().apply { buildEngine() }
        }
    }
}
