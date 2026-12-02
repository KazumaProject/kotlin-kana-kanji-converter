package com.kazumaproject.engine

import com.kazumaproject.Louds.LOUDS
import com.kazumaproject.Louds.with_term_id.LOUDSWithTermId
import com.kazumaproject.dictionary.TokenArray
import com.kazumaproject.dictionary.models.TokenEntry
import com.kazumaproject.hiraToKata
import com.kazumaproject.mozc.ConnectionMatrix
import java.text.Normalizer
import java.util.BitSet

// Normalize width and combining marks only within kana, preserving other input verbatim.
private val kanaRun = Regex("[ぁ-ゖゝゞァ-ヺヽヾー\u3099\u309A\uFF66-\uFF9F]+")
private fun Char.toHiragana(): Char = when (this) {
    in 'ァ'..'ヶ', 'ヽ', 'ヾ' -> this - 0x60
    else -> this
}

private fun String.expandVoicedWaKana(): String = replace("ヷ", "わ\u3099").replace("ヸ", "ゐ\u3099")
    .replace("ヹ", "ゑ\u3099").replace("ヺ", "を\u3099")

private fun isKanji(codePoint: Int): Boolean = Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN
private fun String.hasKanji(): Boolean = codePoints().anyMatch(::isKanji)

private fun String.foldKatakana(): String = buildString(length) {
    for (letter in this@foldKatakana) append(letter.toHiragana())
}

private fun Char.isReadingKana(): Boolean = this in 'ぁ'..'ゖ' || this in '\u3099'..'\u309E' || this == 'ー'

internal fun reverseReading(
    text: String,
    matrix: ConnectionMatrix,
    addDictionaries: (ReverseReadingLattice) -> Unit,
): String {
    val surface = kanaRun.replace(text) { Normalizer.normalize(it.value, Normalizer.Form.NFKC) }
    val folded = surface.foldKatakana()
    if (!surface.hasKanji()) return folded.expandVoicedWaKana()
    val lattice = ReverseReadingLattice(surface, folded)
    addDictionaries(lattice)
    return lattice.bestReading(matrix).expandVoicedWaKana()
}

internal class ReverseReadingLattice(private val surface: String, private val folded: String) {
    private data class Word(val end: Int, val reading: String, val left: Short, val right: Short, val cost: Int)
    private val words = Array(surface.length) { mutableListOf<Word>() }

    fun addDictionary(yomi: LOUDSWithTermId, tango: LOUDS, tokens: TokenArray) {
        val spansByNode = mutableMapOf<Int, MutableList<IntRange>>()
        val surfaceNodes = BitSet()
        for (start in surface.indices) {
            tango.forEachTerminalPrefix(surface, start) { node, end ->
                if (surface.substring(start, end).hasKanji()) {
                    surfaceNodes.set(node)
                    spansByNode.getOrPut(node) { mutableListOf() }.add(start until end)
                }
            }
            if (folded[start].isReadingKana()) addKanaWords(start, yomi, tokens)
        }
        if (surfaceNodes.isEmpty) return

        // Batch every matched surface in the sentence into one scan of each
        // serialized column. Only matching postings and readings are retained.
        val termIds = BitSet()
        val postings = mutableMapOf<Int, MutableList<TokenEntry>>()
        tokens.forEachTokenWithSurface(surfaceNodes) { term, token ->
            termIds.set(term)
            postings.getOrPut(term) { mutableListOf() }.add(token)
        }
        yomi.forEachReading(termIds) { term, key ->
            val reading = key.foldKatakana().expandVoicedWaKana()
            if (reading.isNotEmpty() && reading.all { it.isReadingKana() }) {
                for (token in postings.getValue(term)) {
                    for (span in spansByNode.getValue(token.nodeId)) {
                        addWord(span.first, span.last + 1, reading, tokens, token)
                    }
                }
            }
        }
    }

    // Kana-only tokens omit the surface node. Retain their POS and costs when
    // the forward spelling matches the kana at this position.
    private fun addKanaWords(start: Int, yomi: LOUDSWithTermId, tokens: TokenArray) {
        yomi.forEachTerminalPrefix(folded, start) { node, end ->
            val reading = folded.substring(start, end)
            if (!reading.all { it.isReadingKana() }) return@forEachTerminalPrefix
            val hiragana = surface.regionMatches(start, reading, 0, reading.length)
            val katakana = surface.regionMatches(start, reading.hiraToKata(), 0, reading.length)
            for (token in tokens.getListDictionaryByYomiTermId(yomi.getTermId(node))) {
                if ((token.nodeId == -2 && hiragana) || (token.nodeId == -1 && katakana)) {
                    addWord(start, end, reading, tokens, token)
                }
            }
        }
    }

    private fun addWord(start: Int, end: Int, reading: String, tokens: TokenArray, token: TokenEntry) {
        val pos = token.posTableIndex.toInt()
        words[start].add(Word(end, reading, tokens.leftIds[pos], tokens.rightIds[pos], token.wordCost.toInt()))
    }

    private data class Path(
        val prev: Path?,
        val reading: String,
        val unreadKanji: Int,
        val preferredWords: Int,
        val cost: Long,
    )

    fun bestReading(matrix: ConnectionMatrix): String {
        // Viterbi state is (surface offset, previous right POS). First minimize
        // unread kanji, then prefer context-matched readings. Word and connection
        // costs (including BOS/EOS) decide between equally supported paths.
        val preferences = preferredReverseReadings(folded)
        val paths = Array(surface.length + 2) { mutableMapOf<Short, Path>() }
        paths[0][0] = Path(null, "", 0, 0, 0)
        fun extend(start: Int, word: Word, unreadKanji: Int, preferred: Boolean = false) {
            val next = paths[word.end]
            for ((right, path) in paths[start]) {
                val missing = path.unreadKanji + unreadKanji
                val cost = path.cost + matrix.getCost(right, word.left) + word.cost
                val matches = path.preferredWords + if (preferred) 1 else 0
                val best = next[word.right]
                val better = when {
                    best == null -> true
                    missing != best.unreadKanji -> missing < best.unreadKanji
                    matches != best.preferredWords -> matches > best.preferredWords
                    else -> cost < best.cost
                }
                if (better) {
                    next[word.right] = Path(path, word.reading, missing, matches, cost)
                }
            }
        }
        for (start in surface.indices) {
            if (paths[start].isEmpty()) continue
            for (word in words[start]) {
                extend(start, word, 0, preferences[word.end]?.matches(start, word.reading) == true)
            }
            val codePoint = surface.codePointAt(start)
            val end = start + Character.charCount(codePoint)
            val literal = Word(end, folded.substring(start, end), 0, 0, Short.MAX_VALUE.toInt())
            extend(start, literal, if (isKanji(codePoint)) 1 else 0)
        }
        extend(surface.length, Word(surface.length + 1, "", 0, 0, 0), 0)
        val readings = mutableListOf<String>()
        var path = paths.last().getValue(0).prev
        while (path != null) {
            readings.add(path.reading)
            path = path.prev
        }
        return readings.asReversed().joinToString("")
    }
}
