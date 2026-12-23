package com.kazumaproject.mozc.zeroquery

object ZeroQueryMerger {
    fun mergeOfficial(
        ruleDict: Map<String, List<ZeroQueryEntry>>,
        emojiDict: Map<String, List<ZeroQueryEntry>>,
        emoticonDict: Map<String, List<ZeroQueryEntry>>,
        symbolDict: Map<String, List<ZeroQueryEntry>>,
    ): ZeroQueryEntryMap =
        mergeWithCustom(
            ruleDict = ruleDict,
            emojiDict = emojiDict,
            emoticonDict = emoticonDict,
            symbolDict = symbolDict,
            customRuleDict = emptyMap(),
        )

    /**
     * Places word/phrase entries (`ruleDict` + `customRuleDict`) ahead of emoji, emoticon,
     * and symbol entries for the same trigger key while keeping byte-for-byte official Mozc
     * parity whenever `customRuleDict` is empty.
     */
    fun mergeWithCustom(
        ruleDict: Map<String, List<ZeroQueryEntry>>,
        emojiDict: Map<String, List<ZeroQueryEntry>>,
        emoticonDict: Map<String, List<ZeroQueryEntry>>,
        symbolDict: Map<String, List<ZeroQueryEntry>>,
        customRuleDict: Map<String, List<ZeroQueryEntry>>,
    ): ZeroQueryEntryMap {
        val merged = ZeroQueryEntryMap()

        appendAll(merged, ruleDict)
        if (customRuleDict.isNotEmpty()) {
            appendDeduplicated(merged, customRuleDict)
        }

        val deduplicateLaterLayers = customRuleDict.isNotEmpty()

        emojiDict.forEach { (key, entries) ->
            if (!isAsciiKey(key) && entries.size <= 3) {
                if (deduplicateLaterLayers) {
                    appendDeduplicated(merged, key, entries)
                } else {
                    appendAll(merged, key, entries)
                }
            }
        }

        emoticonDict.forEach { (key, entries) ->
            if (!isAsciiKey(key)) {
                val limited = entries.take(3)
                if (deduplicateLaterLayers) {
                    appendDeduplicated(merged, key, limited)
                } else {
                    appendAll(merged, key, limited)
                }
            }
        }

        symbolDict.forEach { (key, entries) ->
            if (!isAsciiKey(key) && entries.size <= 3) {
                if (deduplicateLaterLayers) {
                    appendDeduplicated(merged, key, entries)
                } else {
                    appendAll(merged, key, entries)
                }
            }
        }

        return merged
    }

    fun appendCustom(
        merged: ZeroQueryEntryMap,
        customRuleDict: Map<String, List<ZeroQueryEntry>>,
    ) {
        customRuleDict.forEach { (key, customEntries) ->
            val entries = merged.getOrPut(key) { mutableListOf() }
            // Insert custom word entries before the first emoji/emoticon entry for this key
            val firstNonWordIndex = entries.indexOfFirst {
                it.type == ZeroQueryType.ZERO_QUERY_EMOJI || it.type == ZeroQueryType.ZERO_QUERY_EMOTICON
            }
            var insertIndex = if (firstNonWordIndex >= 0) firstNonWordIndex else entries.size
            val seenValues = entries.mapTo(linkedSetOf()) { it.value }
            customEntries.forEach { entry ->
                require(entry.key == key) {
                    "Custom zero query entry key does not match map key: map key='$key', entry key='${entry.key}'"
                }
                if (seenValues.add(entry.value)) {
                    entries.add(insertIndex, entry)
                    insertIndex += 1
                }
            }
        }
    }

    private fun appendDeduplicated(target: ZeroQueryEntryMap, source: Map<String, List<ZeroQueryEntry>>) {
        source.forEach { (key, entries) -> appendDeduplicated(target, key, entries) }
    }

    private fun appendDeduplicated(target: ZeroQueryEntryMap, key: String, entries: List<ZeroQueryEntry>) {
        if (entries.isEmpty()) return
        val targetEntries = target.getOrPut(key) { mutableListOf() }
        val seenValues = targetEntries.mapTo(linkedSetOf()) { it.value }
        entries.forEach { entry ->
            require(entry.key == key) {
                "Zero query entry key does not match map key: map key='$key', entry key='${entry.key}'"
            }
            if (seenValues.add(entry.value)) {
                targetEntries += entry
            }
        }
    }

    private fun appendAll(target: ZeroQueryEntryMap, source: Map<String, List<ZeroQueryEntry>>) {
        source.forEach { (key, entries) -> appendAll(target, key, entries) }
    }

    private fun appendAll(target: ZeroQueryEntryMap, key: String, entries: List<ZeroQueryEntry>) {
        if (entries.isEmpty()) {
            return
        }
        val targetEntries = target.getOrPut(key) { mutableListOf() }
        entries.forEach { entry ->
            require(entry.key == key) {
                "Zero query entry key does not match map key: map key='$key', entry key='${entry.key}'"
            }
            targetEntries += entry
        }
    }
}
