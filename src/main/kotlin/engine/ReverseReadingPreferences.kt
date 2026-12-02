package com.kazumaproject.engine

/** Indexed by the surface end. Also recognize the reading at the end of a longer dictionary entry. */
internal data class PreferredReading(val start: Int, val reading: String) {
    fun matches(wordStart: Int, wordReading: String): Boolean = when {
        wordStart == start -> wordReading == reading
        wordStart < start -> wordReading.endsWith(reading)
        else -> false
    }
}

// The single capture is the word whose reading is ambiguous. Keep contextual
// cues outside it so they retain their own dictionary segmentation and costs.
private class ReadingRule(pattern: String, val reading: (String) -> String) {
    val regex = Regex(pattern)
    constructor(pattern: String, reading: String) : this(pattern, { reading })
}

private const val month = "(?:十[一二]?|[一二三四五六七八九]|1[012]|[1-9]|１[０１２]|[１-９])月"
private const val place = "(?:路地(?:裏)?|通り|廊下|境内|公園|構内|駅前|広場|館内)"
private const val instrument = "(?:ぴあの|ぎたー|ばいおりん|ゔぁいおりん|ちぇろ|べーす|琴|三味線|楽器)"
private const val stage = "(?:舞台|すてーじ)の?"
private const val direction = "(?=から|へ|側|袖|奥)"
private val counterReadings = mapOf(
    '一' to "いっぽん", '二' to "にほん", '三' to "さんぼん", '四' to "よんほん", '五' to "ごほん",
    '六' to "ろっぽん", '七' to "ななほん", '八' to "はっぽん", '九' to "きゅうほん",
)

private val readingRules = listOf(
    // Calendar day, as opposed to duration (一日中) or a name (四月一日さん).
    ReadingRule("${month}([一1１]日)(?=に|の|は|から|まで|付|です|でした)", "ついたち"),
    // In a quantity expression, the final digit determines the sound of 本.
    // Require quantity syntax to avoid splitting names such as 三本松.
    ReadingRule("([一二三四五六七八九]本)(?=ずつ|だけ|ほど|以上|以下|未満|目|[買売飲持折使][ぁ-ゖ]|食べ|借り)") {
        counterReadings.getValue(it.first())
    },
    ReadingRule("${place}に(?:は|も)?(人気)(?=[がもの](?:な[いかく]|無[いかく]))", "ひとけ"),
    ReadingRule("(?:^|[、。「『！？\\s])(人気)(?=の(?:ない|無い)${place})", "ひとけ"),
    ReadingRule("${instrument}を(弾[かきくけこい])") { "ひ" + it.last() },
    ReadingRule("${stage}(上手)${direction}", "かみて"),
    ReadingRule("${stage}(下手)${direction}", "しもて"),
    ReadingRule("""(?<![お\p{IsHan}])(金)(?=を(?:支)?払[わいうえおっ])""", "かね"),
    // A city followed by a ward, e.g. 横浜市中区. Keep city-name entries
    // eligible too (大阪市 already contains the suffix reading).
    ReadingRule("""(?<=\p{IsHan})(市)(?=(?:中央|浪速|[東西南北中])区)""", "し"),
    ReadingRule("大阪(?:府)?(?:大阪市|市)?(?:中央区|浪速区)?の?(日本橋)", "にっぽんばし"),
)

internal fun preferredReverseReadings(foldedSurface: String): Map<Int, PreferredReading> = buildMap {
    for (rule in readingRules) {
        for (match in rule.regex.findAll(foldedSurface)) {
            val word = requireNotNull(match.groups[1])
            put(word.range.last + 1, PreferredReading(word.range.first, rule.reading(word.value)))
        }
    }
}
