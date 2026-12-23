package com.kazumaproject.mozc.zeroquery.ngram

import com.kazumaproject.classification.DictionaryFilter
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream

object BuildZeroQueryNgramDictionary {
    @JvmStatic
    fun main(args: Array<String>) {
        val opts = parseArgs(args.toList())
        val filter = if (opts.allowEmptyFilter && System.getenv("DICTIONARY_FILTER_SNAPSHOT").isNullOrBlank()) {
            DictionaryFilter.empty()
        } else {
            DictionaryFilter.fromEnvironment()
        }

        val rawRows = readSourceRows(opts.input)
        val filteredRows = rawRows.filterNot { row ->
            isExcludedByFilter(filter, row)
        }
        require(filteredRows.isNotEmpty()) {
            "No zero-query n-gram rows remained after filtering: input=${opts.input}"
        }

        val bytes = ZeroQueryNgramBinaryWriter.write(filteredRows, opts.output)
        val dict = ZeroQueryNgramDict(bytes)
        // Verify required canonical lookups (including v0.2.0+ particle_punct kind)
        require(dict.lookup("お疲れ様").any { it.target == "です" }) {
            "ZQNG verification lookup failed for key='お疲れ様'"
        }
        require(dict.lookup("ご確認のほど").any { it.target == "よろしくお願いいたします" }) {
            "ZQNG verification lookup failed for key='ご確認のほど'"
        }
        require(dict.lookup("お疲れ様です").any { it.target == "。" && it.kind == ZeroQueryNgramKind.PARTICLE_OR_PUNCT }) {
            "ZQNG verification lookup failed for particle_punct key='お疲れ様です'"
        }

        println(
            "Built ZQNG v1 zero-query n-gram dictionary: output=${opts.output}, " +
                "bytes=${bytes.size}, vocab=${dict.stringCount}, keys=${dict.keyCount}, " +
                "edges=${dict.edgeCount}, filteredOut=${rawRows.size - filteredRows.size}, " +
                "filterRevision=${filter.revision}"
        )
    }

    internal fun isExcludedByFilter(filter: DictionaryFilter, row: ZeroQueryNgramSourceRow): Boolean {
        if (filter.contains(row.targetReading, row.target)) return true
        if (filter.contains(row.target, row.target)) return true
        if (filter.contains(row.contextKey, row.contextKey)) return true
        if (filter.contains(row.prev1, row.prev1)) return true
        if (row.prev2.isNotEmpty() && filter.contains(row.prev2, row.prev2)) return true
        return false
    }

    fun readSourceRows(path: Path): List<ZeroQueryNgramSourceRow> {
        require(Files.isRegularFile(path)) { "Missing zero-query n-gram source file: $path" }
        val fileName = path.fileName.toString()
        val process: Process? = if (fileName.endsWith(".zst")) {
            ProcessBuilder("zstd", "-dc", path.toString())
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start()
        } else {
            null
        }
        val stream = when {
            process != null -> process.inputStream
            fileName.endsWith(".gz") -> GZIPInputStream(Files.newInputStream(path))
            else -> Files.newInputStream(path)
        }

        val rows = ArrayList<ZeroQueryNgramSourceRow>(96_000)
        try {
            BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).useLines { lines ->
                lines.forEachIndexed { idx, rawLine ->
                    val lineNo = idx + 1
                    val trimmed = rawLine.trim()
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEachIndexed
                    val cols = rawLine.trimEnd('\r', '\n').split('\t')
                    require(cols.size == 8) {
                        "Expected 8 TSV columns at $path:$lineNo, got ${cols.size}"
                    }
                    val order = cols[0].toInt()
                    require(order == 2 || order == 3) { "Invalid order $order at $path:$lineNo" }
                    val contextKey = cols[1]
                    val prev2 = if (cols[2] == "-") "" else cols[2]
                    val prev1 = cols[3]
                    val target = cols[4]
                    val targetReading = cols[5]
                    val qScore = cols[6].toInt()
                    val kind = when (cols[7]) {
                        "curated" -> ZeroQueryNgramKind.CURATED
                        "particle_punct" -> ZeroQueryNgramKind.PARTICLE_OR_PUNCT
                        else -> if (order == 3) ZeroQueryNgramKind.TRIGRAM else ZeroQueryNgramKind.BIGRAM
                    }
                    rows += ZeroQueryNgramSourceRow(
                        order = order,
                        contextKey = contextKey,
                        prev2 = prev2,
                        prev1 = prev1,
                        target = target,
                        targetReading = targetReading,
                        quantizedScore = qScore,
                        kind = kind,
                    )
                }
            }
            if (process != null) {
                val exit = process.waitFor()
                require(exit == 0) { "zstd decompression failed with exit code $exit for $path" }
            }
        } finally {
            process?.destroy()
        }
        return rows
    }

    private data class CliOptions(
        val input: Path,
        val output: Path,
        val allowEmptyFilter: Boolean,
    )

    private fun parseArgs(args: List<String>): CliOptions {
        var input: Path? = null
        var output: Path? = null
        var allowEmptyFilter = false
        var i = 0
        while (i < args.size) {
            when (val flag = args[i]) {
                "--input" -> {
                    require(i + 1 < args.size) { "Missing value for --input" }
                    input = Path.of(args[++i])
                }
                "--output" -> {
                    require(i + 1 < args.size) { "Missing value for --output" }
                    output = Path.of(args[++i])
                }
                "--allow-empty-filter" -> {
                    allowEmptyFilter = true
                }
                else -> error("Unknown argument for BuildZeroQueryNgramDictionary: $flag")
            }
            i++
        }
        return CliOptions(
            input = requireNotNull(input) { "Missing --input" },
            output = requireNotNull(output) { "Missing --output" },
            allowEmptyFilter = allowEmptyFilter,
        )
    }
}
