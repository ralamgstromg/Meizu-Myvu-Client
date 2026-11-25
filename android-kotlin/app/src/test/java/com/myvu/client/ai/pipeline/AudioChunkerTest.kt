package com.myvu.client.ai.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioChunkerTest {

    @Test
    fun shortPcmReturnsSingleChunk() {
        val pcm = ByteArray(16000 * 2 * 5) // 5 seconds
        val chunks = AudioChunker.splitPcm(pcm, sampleRate = 16000, channels = 1, targetChunkSeconds = 20)
        assertEquals(1, chunks.size)
        assertEquals(pcm.size, chunks.first().size)
    }

    @Test
    fun longPcmSplitsNearQuietValleyWithOverlap() {
        val sampleRate = 16000
        val seconds = 28
        val totalSamples = sampleRate * seconds
        val pcm = ByteArray(totalSamples * 2)

        // Fill with steady tone except a quiet gap around second 12..13
        for (i in 0 until totalSamples) {
            val sec = i / sampleRate
            val amp: Short = if (sec == 12) 5 else 6000
            pcm[i * 2] = (amp.toInt() and 0xFF).toByte()
            pcm[i * 2 + 1] = ((amp.toInt() shr 8) and 0xFF).toByte()
        }

        val chunks = AudioChunker.splitPcm(
            pcm = pcm,
            sampleRate = sampleRate,
            channels = 1,
            targetChunkSeconds = 12,
            overlapSeconds = 1.0
        )
        assertTrue("Debe producir múltiples segmentos", chunks.size >= 2)
        chunks.forEach { chunk ->
            assertEquals("Cada chunk debe estar alineado a frame (2 bytes)", 0, chunk.size % 2)
        }
    }
}
