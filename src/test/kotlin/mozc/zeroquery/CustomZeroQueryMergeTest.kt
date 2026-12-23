package mozc.zeroquery

import com.kazumaproject.mozc.zeroquery.ZeroQueryEntry
import com.kazumaproject.mozc.zeroquery.ZeroQueryMerger
import com.kazumaproject.mozc.zeroquery.ZeroQueryType
import kotlin.test.Test
import kotlin.test.assertEquals

class CustomZeroQueryMergeTest {
    @Test
    fun placesCustomWordEntriesAfterOfficialRulesButBeforeEmojiAndRemovesDuplicates() {
        val ruleDict = linkedMapOf(
            "ありがとう" to mutableListOf(
                entry("ありがとう", "。"),
                entry("ありがとう", "ございます"),
            ),
        )
        val emojiDict = linkedMapOf(
            "ありがとう" to listOf(
                ZeroQueryEntry("ありがとう", "😊", ZeroQueryType.ZERO_QUERY_EMOJI),
            ),
            "電話" to listOf(
                ZeroQueryEntry("電話", "📞", ZeroQueryType.ZERO_QUERY_EMOJI),
            ),
        )
        val custom = linkedMapOf(
            "ありがとう" to mutableListOf(
                entry("ありがとう", "ございます"),
                entry("ありがとう", "助かりました"),
            ),
            "電話" to mutableListOf(entry("電話", "をかける")),
            "服を" to mutableListOf(entry("服を", "着る")),
        )

        val merged = ZeroQueryMerger.mergeWithCustom(
            ruleDict = ruleDict,
            emojiDict = emojiDict,
            emoticonDict = emptyMap(),
            symbolDict = emptyMap(),
            customRuleDict = custom,
        )

        assertEquals(
            listOf("。", "ございます", "助かりました", "😊"),
            merged.getValue("ありがとう").map { it.value },
        )
        assertEquals(
            listOf("をかける", "📞"),
            merged.getValue("電話").map { it.value },
        )
        assertEquals(listOf("着る"), merged.getValue("服を").map { it.value })
    }

    private fun entry(key: String, value: String) =
        ZeroQueryEntry(key, value, ZeroQueryType.ZERO_QUERY_NONE)
}
