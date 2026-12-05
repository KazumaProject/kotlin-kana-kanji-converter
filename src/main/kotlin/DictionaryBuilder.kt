package com.kazumaproject

import com.kazumaproject.Louds.Converter
import com.kazumaproject.Louds.with_term_id.ConverterWithTermId
import com.kazumaproject.dictionary.TokenArray
import com.kazumaproject.dictionary.models.Dictionary
import com.kazumaproject.prefix.PrefixTree
import com.kazumaproject.prefix.with_term_id.PrefixTreeWithTermId
import java.io.BufferedOutputStream
import java.io.FileOutputStream
import java.io.ObjectOutputStream
import java.text.Normalizer
import java.util.SortedMap

internal fun buildAndWriteDictionaryArtifacts(
    dictionaryList: SortedMap<String, List<Dictionary>>,
    yomiOutputPath: String,
    tangoOutputPath: String,
    tokenOutputPath: String,
    mode: Int = 1,
    skipKanaOnlyTango: Boolean = false,
    posTableForBuildPath: String? = null,
) {
    val yomiTree = PrefixTreeWithTermId()
    val tangoTree = PrefixTree()

    dictionaryList.forEach { (yomi, dictionaries) ->
        yomiTree.insert(yomi)
        dictionaries.forEach { dictionary ->
            if (!skipKanaOnlyTango || !isSentinelEncodedSurface(yomi, dictionary.tango)) {
                tangoTree.insert(Normalizer.normalize(dictionary.tango, Normalizer.Form.NFC))
            }
        }
    }

    val yomiConverted = ConverterWithTermId().convertWithLeafOrder(yomiTree.root)
    val yomiLOUDS = yomiConverted.louds.apply {
        convertListToBitSet()
    }
    val tangoLOUDS = Converter().convert(tangoTree.root).apply {
        convertListToBitSet()
    }
    val leafOrderedDictionaries = LinkedHashMap<String, List<Dictionary>>(yomiConverted.leafReadingsInOrder.size)
    yomiConverted.leafReadingsInOrder.forEach { reading ->
        leafOrderedDictionaries[reading] = dictionaryList.getValue(reading)
    }

    ObjectOutputStream(BufferedOutputStream(FileOutputStream(yomiOutputPath))).use { out ->
        yomiLOUDS.writeExternalNotCompress(out)
    }
    ObjectOutputStream(BufferedOutputStream(FileOutputStream(tangoOutputPath))).use { out ->
        tangoLOUDS.writeExternalNotCompress(out)
    }
    ObjectOutputStream(BufferedOutputStream(FileOutputStream(tokenOutputPath))).use { out ->
        TokenArray().buildTokenArray(leafOrderedDictionaries, tangoLOUDS, out, mode, posTableForBuildPath)
    }
}
