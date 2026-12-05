package com.kazumaproject.specialist

import com.kazumaproject.BaselineDictionaryInputs
import com.kazumaproject.canUseHiraganaSentinel
import com.kazumaproject.canUseKatakanaSentinel
import com.kazumaproject.classification.DictionaryFilter
import com.kazumaproject.dictionary.models.Dictionary
import com.kazumaproject.hiraToKata
import kotlinx.serialization.json.*
import java.io.File
import java.text.Normalizer
import java.util.zip.GZIPOutputStream

/** Surface reconstructed by TokenArray's exact sentinels and NFC-normalized tangoTrie. */
internal fun effectiveSurface(entry: Dictionary, literalSurfaces: Set<String>? = null): String = when {
    canUseHiraganaSentinel(entry.yomi, entry.tango) -> entry.yomi
    canUseKatakanaSentinel(entry.yomi, entry.tango) -> entry.yomi.hiraToKata()
    else -> Normalizer.normalize(entry.tango, Normalizer.Form.NFC)
}

internal fun writeInventory(inputs: Map<String, List<Dictionary>>, output: File) {
    output.parentFile.mkdirs()
    GZIPOutputStream(output.outputStream().buffered()).bufferedWriter(Charsets.UTF_8).use { writer ->
        inputs.toSortedMap().forEach { (source, entries) ->
            val literalSurfaces = entries.mapTo(HashSet()) { it.tango }
            entries.asSequence().map { it.yomi to effectiveSurface(it, literalSurfaces) }.distinct()
                .sortedWith(compareBy({ it.first }, { it.second })).forEach { (reading, surface) ->
                    writer.appendLine(buildJsonObject {
                        put("dictionary", source); put("reading", reading); put("surface", surface)
                    }.toString())
                }
        }
    }
}

fun main(args: Array<String>) {
    require(args.size >= 2 && args[0] == "--output") {
        "Usage: --output <existing-pairs.jsonl.gz> [--classified-directory <directory>] [--filtered]"
    }
    val options = args.drop(2)
    val filtered = options.lastOrNull() == "--filtered"
    val directoryOption = if (filtered) options.dropLast(1) else options
    require(directoryOption.isEmpty() || directoryOption.size == 2 && directoryOption[0] == "--classified-directory") {
        "Unknown inventory option"
    }
    val directory = if (directoryOption.isEmpty()) File("src/main/classification") else File(directoryOption[1])
    val inputs = if (filtered) BaselineDictionaryInputs.filtered(DictionaryFilter.fromEnvironment(), directory)
        else BaselineDictionaryInputs.load(directory)
    writeInventory(inputs, File(args[1]))
}
