package com.kazumaproject.dictionary

import com.kazumaproject.*
import com.kazumaproject.Louds.LOUDS
import com.kazumaproject.bitset.SuccinctBitVector
import com.kazumaproject.bitset.rank1
import com.kazumaproject.bitset.select0
import com.kazumaproject.connection_id.deflate
import com.kazumaproject.connection_id.inflate
import com.kazumaproject.dictionary.models.Dictionary
import com.kazumaproject.dictionary.models.TokenEntry
import java.io.*
import java.text.Normalizer
import java.util.*

class TokenArray {
    private var posTableIndexList: MutableList<Short> = arrayListOf()
    private var wordCostList: MutableList<Short> = arrayListOf()
    private var nodeIdList: MutableList<Int> = arrayListOf()
    private var bitListTemp: MutableList<Boolean> = arrayListOf()
    private var bitvector: BitSet = BitSet()
    @Transient
    private var postingsSuccinct: SuccinctBitVector? = null
    var posTable: List<Pair<Short, Short>> = listOf()
    var leftIds: List<Short> = listOf()
    var rightIds: List<Short> = listOf()

    internal val entryCount: Int
        get() {
            check(wordCostList.size == nodeIdList.size && wordCostList.size == posTableIndexList.size) {
                "Token array column lengths differ"
            }
            return wordCostList.size
        }

    fun getListDictionaryByYomiTermId(
        nodeId: Int,
    ): List<TokenEntry> {
        val succinct = postingsSuccinct()
        val b = succinct.rank1(succinct.select0(nodeId))
        val endSeparator = succinct.select0(nodeId + 1)
        val c = if (endSeparator < 0) entryCount else succinct.rank1(endSeparator)
        val tempList2 = mutableListOf<TokenEntry>()
        for (i in b..<c) {
            tempList2.add(tokenAt(i))
        }
        return tempList2
    }

    private fun tokenAt(index: Int) = TokenEntry(posTableIndexList[index], wordCostList[index], nodeIdList[index])

    internal fun forEachTokenWithSurface(nodeIds: BitSet, match: (termId: Int, token: TokenEntry) -> Unit) {
        val postings = postingsSuccinct()
        nodeIdList.forEachIndexed { index, node ->
            if (node >= 0 && nodeIds[node]) {
                // A zero starts each one-based reading group, a one denotes each token.
                val termId = postings.rank0(postings.select1(index + 1))
                match(termId, tokenAt(index))
            }
        }
    }

    fun buildTokenArray(
        dictionaries: Map<String, List<Dictionary>>,
        tangoTrie: LOUDS,
        out: ObjectOutput,
        mode: Int,
        posTableForBuildPath: String? = null,
    ) {

        val posTableWithIndex = readPOSTableWithIndex(mode, posTableForBuildPath)
        for ((key, dictionaryList) in dictionaries) {
            bitListTemp.add(false)
            for (dictionary in dictionaryList) {
                bitListTemp.add(true)
                val posIndex = posTableWithIndex.getValue(Pair(dictionary.leftId, dictionary.rightId))
                posTableIndexList.add(posIndex.toShort())
                wordCostList.add(dictionary.cost)
                val nodeId = getNodeIdForDictionary(dictionary, tangoTrie, key)
                nodeIdList.add(nodeId)
            }
        }
        writeExternalNotCompress(out)
    }

    private val HIRAGANA_SENTINEL = -2
    private val KATAKANA_SENTINEL = -1

    private fun getNodeIdForDictionary(
        dictionary: Dictionary,
        tangoTrie: LOUDS,
        key: String // 使わない（判定には不要）
    ): Int {
        val t = dictionary.tango

        // まず「かなだけ」かどうかを判定（あなたの Pure 系ユーティリティを採用）
        return when {
            key == t -> HIRAGANA_SENTINEL
            t.isHiraganaOnlyPure() -> HIRAGANA_SENTINEL
            t.isKatakanaOnlyPure() -> KATAKANA_SENTINEL
            else -> {
                val normalized = Normalizer.normalize(t, Normalizer.Form.NFC)
                tangoTrie.getNodeIndex(normalized)
            }
        }
    }

    private fun writeExternal(
        out: ObjectOutput
    ) {
        try {
            out.apply {
                writeInt(posTableIndexList.toByteArrayFromListShort().size)
                writeInt(wordCostList.toByteArrayFromListShort().size)
                writeInt(nodeIdList.toByteArray().size)

                writeObject(posTableIndexList.toByteArrayFromListShort().deflate())
                writeObject(wordCostList.toByteArrayFromListShort().deflate())
                writeObject(nodeIdList.toByteArray().deflate())
                writeObject(bitListTemp.toBitSet())

                flush()
                close()
            }
        } catch (e: IOException) {
            println(e.stackTraceToString())
        }
    }

    fun readExternal(objectInput: ObjectInput): TokenArray {
        objectInput.apply {
            try {
                val posTableIndexListSize = readInt()
                val wordCostListSize = readInt()
                val nodeIdListSize = readInt()

                posTableIndexList =
                    (readObject() as ByteArray).inflate(posTableIndexListSize).byteArrayToShortList().toMutableList()
                wordCostList =
                    (readObject() as ByteArray).inflate(wordCostListSize).byteArrayToShortList().toMutableList()
                nodeIdList = (readObject() as ByteArray).inflate(nodeIdListSize).toListInt().toMutableList()
                bitvector = readObject() as BitSet
                rebuildCache()
                close()
            } catch (e: Exception) {
                println(e.stackTraceToString())
            }
        }
        return TokenArray()
    }

    private fun writeExternalNotCompress(
        out: ObjectOutput
    ) {
        try {
            out.apply {
                writeObject(posTableIndexList.toShortArray())
                writeObject(wordCostList.toShortArray())
                writeObject(nodeIdList.toIntArray())
                writeObject(bitListTemp.toBitSet())
                flush()
                close()
            }
        } catch (e: IOException) {
            println(e.stackTraceToString())
        }
    }

    fun readExternalNotCompress(objectInput: ObjectInput): TokenArray {
        objectInput.apply {
            try {
                readExternalNotCompressStrict(this)
                close()
            } catch (e: Exception) {
                println(e.stackTraceToString())
            }
        }
        return TokenArray()
    }

    internal fun readExternalNotCompressStrict(input: ObjectInput) {
        posTableIndexList = (input.readObject() as ShortArray).toMutableList()
        wordCostList = (input.readObject() as ShortArray).toMutableList()
        nodeIdList = (input.readObject() as IntArray).toMutableList()
        bitvector = input.readObject() as BitSet
        rebuildCache()
        check(entryCount >= 0)
    }

    /**
     *
     * @param fileMap dictionary00 ~ dictionary09
     * @param mode file out dist 0:test else:main
     *
     **/
    fun buildPOSTable(
        fileMap: SortedMap<String, List<Dictionary>>,
        mode: Int,
        outputPath: String = defaultPosTablePath(mode),
    ) {
        val tempMap: MutableMap<Pair<Short, Short>, Int> = mutableMapOf()
        var counter = 0 // This will track the incremented values for new pairs

        // Iterate through the map
        fileMap.forEach { (_, dictionaryList) ->
            dictionaryList.forEach { dictionary ->
                val key = Pair(dictionary.leftId, dictionary.rightId)

                // Only assign a value if the key is not already present
                if (key !in tempMap) {
                    tempMap[key] = counter
                    counter++ // Increment the counter only for new pairs
                }
            }
        }

        // Sort the result by value in descending order (optional)
        val result = tempMap.toList().sortedByDescending { (_, value) -> value }.toMap()

        // Separate the left and right IDs into two lists
        val leftIds2 = result.keys.map { it.first }.toShortArray()
        val rightIds2 = result.keys.map { it.second }.toShortArray()

        // Define the output file path based on mode
        // Write the results to the appropriate file using try-with-resources
        try {
            ObjectOutputStream(FileOutputStream(outputPath)).use { objectOutput ->
                objectOutput.writeObject(leftIds2)
                objectOutput.writeObject(rightIds2)
            }
        } catch (e: Exception) {
            println(e.stackTraceToString())
        }
    }

    /**
     *
     * @param fileMap dictionary00 ~ dictionary09
     * @param mode file out dist 0:test else:main
     *
     **/
    fun buildPOSTableWithIndex(
        fileMap: SortedMap<String, List<Dictionary>>,
        mode: Int,
        outputPath: String = defaultPosTableForBuildPath(mode),
    ) {
        val tempMap: MutableMap<Pair<Short, Short>, Int> = mutableMapOf()
        var counter = 0 // Initialize a counter to track unique indices

        // Iterate through the map
        fileMap.forEach { (_, dictionaryList) ->
            dictionaryList.forEach { dictionary ->
                val key = Pair(dictionary.leftId, dictionary.rightId)

                // Assign a unique value only if the key is not already present
                if (key !in tempMap) {
                    tempMap[key] = counter
                    counter++ // Increment the counter for new pairs
                }
            }
        }

        // Sort the result by value in descending order (optional)
        val result = tempMap.toList().sortedByDescending { (_, value) -> value }.toMap()

        // Define the output file path based on mode
        // Create a map with index for each pair
        val mapToSave = result.keys.toList().mapIndexed { index, pair -> pair to index }.toMap()

        // Use try-with-resources to ensure file is closed automatically
        try {
            ObjectOutputStream(FileOutputStream(outputPath)).use { objectOutput ->
                objectOutput.writeObject(mapToSave)
            }
        } catch (e: Exception) {
            println(e.stackTraceToString())
        }
    }

    /**
     *
     * @param mode 0:test else:main
     *
     **/
    fun readPOSTable(mode: Int, inputPath: String? = null) {
        val objectInput = ObjectInputStream(
            BufferedInputStream(FileInputStream(inputPath ?: defaultPosTablePath(mode))),
        )
        objectInput.apply {
            leftIds = (readObject() as ShortArray).toList()
            rightIds = (readObject() as ShortArray).toList()
        }
    }

    /**
     *
     * @param mode 0:test else:main
     *
     **/
    private fun readPOSTableWithIndex(
        mode: Int,
        inputPath: String? = null,
    ): Map<Pair<Short, Short>, Int> {
        val objectInput = ObjectInputStream(FileInputStream(inputPath ?: defaultPosTableForBuildPath(mode)))
        var a: Map<Pair<Short, Short>, Int>
        objectInput.apply {
            a = (readObject() as Map<Pair<Short, Short>, Int>)
        }
        return a
    }

    private fun postingsSuccinct(): SuccinctBitVector {
        return postingsSuccinct ?: SuccinctBitVector(bitvector).also { postingsSuccinct = it }
    }

    private fun rebuildCache() {
        postingsSuccinct = SuccinctBitVector(bitvector)
    }

    companion object {
        private fun defaultPosTablePath(mode: Int): String {
            return if (mode == 0) {
                "./src/test/resources/pos_table.dat"
            } else {
                "./src/main/resources/pos_table.dat"
            }
        }

        private fun defaultPosTableForBuildPath(mode: Int): String {
            return if (mode == 0) {
                "./src/test/resources/pos_table_for_build.dat"
            } else {
                "./src/main/resources/pos_table_for_build.dat"
            }
        }
    }

}
