package com.myvu.client.ai.pipeline

/**
 * Splits long text into small-model-friendly chunks along natural paragraph, sentence,
 * line, or word boundaries. Supports optional overlap for map-reduce analysis and strict
 * zero-overlap splitting for TTS and translation batches.
 */
object TextChunker {

    private val PARAGRAPH_SPLIT = Regex("\\n\\s*\\n+")
    private val SENTENCE_SPLIT = Regex("(?<=[.!?…])\\s+")
    private val WHITESPACE = Regex("\\s+")

    /**
     * Splits [text] into semantic chunks of at most [maxChunkChars] characters.
     * When [overlapChars] > 0, prefixes subsequent chunks with up to [overlapChars]
     * characters from the previous chunk's tail (aligned on a word boundary) so small LLMs
     * retain cross-chunk context without middle truncation.
     */
    fun chunkText(
        text: String,
        maxChunkChars: Int = 1800,
        overlapChars: Int = 120
    ): List<String> {
        val clean = text.trim()
        if (clean.isEmpty()) return emptyList()
        val limit = maxChunkChars.coerceAtLeast(120)
        if (clean.length <= limit) return listOf(clean)

        val baseChunks = splitWithoutOverlap(clean, limit)
        if (overlapChars <= 0 || baseChunks.size <= 1) return baseChunks

        val safeOverlap = overlapChars.coerceAtMost(limit / 3)
        val overlapped = ArrayList<String>(baseChunks.size)
        overlapped.add(baseChunks.first())

        for (i in 1 until baseChunks.size) {
            val prev = baseChunks[i - 1]
            val cur = baseChunks[i]
            val tail = wordAlignedTail(prev, safeOverlap)
            if (tail.isNotEmpty() && tail.length + 1 + cur.length <= limit + safeOverlap) {
                overlapped.add("$tail $cur")
            } else {
                overlapped.add(cur)
            }
        }
        return overlapped
    }

    /**
     * Splits [text] into sentence/clause batches of at most [maxChunkChars] characters
     * with no overlap. Ideal for streaming TTS synthesis and batch translation.
     */
    fun splitSentences(text: String, maxChunkChars: Int = 360): List<String> {
        val clean = text.trim()
        if (clean.isEmpty()) return emptyList()
        return splitWithoutOverlap(clean, maxChunkChars.coerceAtLeast(80))
    }

    private fun splitWithoutOverlap(text: String, limit: Int): List<String> {
        val paragraphs = text.split(PARAGRAPH_SPLIT).map { it.trim() }.filter { it.isNotEmpty() }
        val rawUnits = mutableListOf<String>()
        for (para in paragraphs) {
            if (para.length <= limit) {
                rawUnits.add(para)
            } else {
                val lines = para.lines().map { it.trim() }.filter { it.isNotEmpty() }
                for (line in lines) {
                    if (line.length <= limit) {
                        rawUnits.add(line)
                    } else {
                        val sentences = line.split(SENTENCE_SPLIT).map { it.trim() }.filter { it.isNotEmpty() }
                        for (sentence in sentences) {
                            if (sentence.length <= limit) {
                                rawUnits.add(sentence)
                            } else {
                                rawUnits.addAll(splitByClausesOrWords(sentence, limit))
                            }
                        }
                    }
                }
            }
        }

        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        fun flush() {
            if (current.isNotEmpty()) {
                chunks.add(current.toString().trim())
                current.setLength(0)
            }
        }

        for (unit in rawUnits) {
            if (unit.length > limit) {
                flush()
                chunks.addAll(splitByClausesOrWords(unit, limit))
                continue
            }
            val sepLen = if (current.isEmpty()) 0 else 1
            if (current.length + sepLen + unit.length > limit) {
                flush()
            }
            if (current.isNotEmpty()) current.append('\n')
            current.append(unit)
        }
        flush()
        return chunks
    }

    private fun splitByClausesOrWords(text: String, limit: Int): List<String> {
        val out = mutableListOf<String>()
        val words = text.trim().split(WHITESPACE).filter { it.isNotEmpty() }
        val current = StringBuilder()
        for (word in words) {
            if (word.length > limit) {
                if (current.isNotEmpty()) {
                    out.add(current.toString())
                    current.setLength(0)
                }
                var idx = 0
                while (idx < word.length) {
                    val end = (idx + limit).coerceAtMost(word.length)
                    out.add(word.substring(idx, end))
                    idx = end
                }
                continue
            }
            val sep = if (current.isEmpty()) 0 else 1
            if (current.length + sep + word.length > limit) {
                out.add(current.toString())
                current.setLength(0)
            }
            if (current.isNotEmpty()) current.append(' ')
            current.append(word)
        }
        if (current.isNotEmpty()) out.add(current.toString())
        return out
    }

    private fun wordAlignedTail(text: String, maxChars: Int): String {
        val trimmed = text.trim()
        if (trimmed.length <= maxChars) return trimmed
        val sliceStart = trimmed.length - maxChars
        val spaceIdx = trimmed.indexOf(' ', startIndex = sliceStart)
        return if (spaceIdx in (sliceStart until trimmed.length - 1)) {
            trimmed.substring(spaceIdx + 1).trim()
        } else {
            trimmed.substring(sliceStart).trim()
        }
    }
}
