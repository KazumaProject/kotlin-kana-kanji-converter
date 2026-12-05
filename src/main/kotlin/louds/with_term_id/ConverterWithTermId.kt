package com.kazumaproject.Louds.with_term_id

import com.kazumaproject.prefix.with_term_id.PrefixNodeWithTermId
import java.util.*

class ConverterWithTermId {

    data class ConvertResult(
        val louds: LOUDSWithTermId,
        val leafReadingsInOrder: List<String>,
    )

    fun convert(
        rootNode: PrefixNodeWithTermId,
    ): LOUDSWithTermId {
        val louds = LOUDSWithTermId()
        val queue: Queue<PrefixNodeWithTermId> = ArrayDeque()
        queue.add(rootNode)

        while (!queue.isEmpty()) {
            processQueue(queue, louds)
        }
        return louds
    }

    /**
     * Converts [rootNode] to LOUDS with siblings sorted in ascending UTF-16 code unit order
     * and assigns sequential 1-based termIds (`1..N`) matching BFS leaf order so TokenArray
     * can be aligned to leaf order without a permutation table.
     */
    fun convertWithLeafOrder(
        rootNode: PrefixNodeWithTermId,
    ): ConvertResult {
        val louds = LOUDSWithTermId()
        val queue: Queue<Pair<PrefixNodeWithTermId, String>> = ArrayDeque()
        val leafReadings = ArrayList<String>()
        var nextTermId = 1
        queue.add(rootNode to "")

        while (!queue.isEmpty()) {
            val (node, prefix) = queue.poll()
            if (node.hasChild()) {
                node.children.entries.sortedBy { it.key }.forEach { entry ->
                    val child = entry.value.second
                    val childWord = prefix + entry.key
                    queue.add(child to childWord)
                    louds.apply {
                        LBSTemp.add(true)
                        labels.add(entry.key)
                        isLeafTemp.add(child.isWord)
                        if (child.isWord) {
                            termIds.add(nextTermId++)
                            leafReadings.add(childWord)
                        }
                    }
                }
            }
            louds.apply {
                LBSTemp.add(false)
                isLeafTemp.add(false)
            }
        }
        return ConvertResult(louds, leafReadings)
    }

    private fun processQueue(queue: Queue<PrefixNodeWithTermId>, louds: LOUDSWithTermId) {
        val node: PrefixNodeWithTermId = queue.poll()
        if (node.hasChild()) {
            node.children.entries.sortedBy { it.key }.forEach { entry ->
                queue.add(entry.value.second)
                louds.apply {
                    LBSTemp.add(true)
                    labels.add(entry.key)
                    isLeafTemp.add(entry.value.second.isWord)
                    if (entry.value.second.isWord){
                        termIds.add(entry.value.second.termId)
                    }
                }
            }
        }

        louds.apply {
            LBSTemp.add(false)
            isLeafTemp.add(false)
        }

    }

}