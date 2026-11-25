package com.myvu.client.ai.pipeline

import java.text.Normalizer

/**
 * Joins sequential STT chunk transcriptions while removing duplicated boundary words
 * introduced by overlapping audio windows.
 */
object TranscriptMerger {

    private val WHITESPACE = Regex("\\s+")
    private val NON_ALNUM = Regex("[^\\p{L}\\p{N}]")

    fun merge(segments: List<String>, maxOverlapWords: Int = 18): String {
        val cleanSegments = segments.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanSegments.isEmpty()) return ""
        if (cleanSegments.size == 1) return cleanSegments.first()

        val mergedWords = cleanSegments.first().split(WHITESPACE).toMutableList()
        for (i in 1 until cleanSegments.size) {
            val nextWords = cleanSegments[i].split(WHITESPACE).filter { it.isNotEmpty() }
            if (nextWords.isEmpty()) continue

            val overlap = findOverlapWordCount(mergedWords, nextWords, maxOverlapWords)
            if (overlap < nextWords.size) {
                mergedWords.addAll(nextWords.subList(overlap, nextWords.size))
            }
        }
        return mergedWords.joinToString(" ").trim()
    }

    internal fun findOverlapWordCount(
        left: List<String>,
        right: List<String>,
        maxWindow: Int = 18
    ): Int {
        val maxLen = minOf(left.size, right.size, maxWindow)
        for (len in maxLen downTo 2) {
            var allMatch = true
            for (k in 0 until len) {
                val a = normalizeToken(left[left.size - len + k])
                val b = normalizeToken(right[k])
                if (a.isEmpty() || a != b) {
                    allMatch = false
                    break
                }
            }
            if (allMatch) return len
        }
        // Single-word overlap only if exact normalized non-trivial word (>3 chars)
        if (left.isNotEmpty() && right.isNotEmpty()) {
            val a = normalizeToken(left.last())
            val b = normalizeToken(right.first())
            if (a.length > 3 && a == b) return 1
        }
        return 0
    }

    private fun normalizeToken(token: String): String {
        val nfd = Normalizer.normalize(token.lowercase(), Normalizer.Form.NFD)
        return nfd.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace(NON_ALNUM, "")
    }
}
