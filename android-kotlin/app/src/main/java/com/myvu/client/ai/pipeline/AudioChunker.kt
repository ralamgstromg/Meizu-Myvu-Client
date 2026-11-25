package com.myvu.client.ai.pipeline

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.myvu.client.ai.OpusStream
import com.myvu.client.core.LogBus
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Splits long PCM buffers or audio files into small, overlapping chunks for reliable
 * STT processing on local/small Whisper models without HTTP timeouts.
 */
object AudioChunker {

    const val DEFAULT_CHUNK_SECONDS = 45
    const val DEFAULT_OVERLAP_SECONDS = 1.5
    private const val DIRECT_FILE_THRESHOLD_BYTES = 1_500_000L

    /**
     * Splits raw 16-bit signed little-endian PCM bytes into overlapping chunks, seeking
     * the quietest boundary near each target cut to avoid slicing mid-word.
     */
    fun splitPcm(
        pcm: ByteArray,
        sampleRate: Int = 16000,
        channels: Int = 1,
        targetChunkSeconds: Int = DEFAULT_CHUNK_SECONDS,
        overlapSeconds: Double = DEFAULT_OVERLAP_SECONDS
    ): List<ByteArray> {
        if (pcm.isEmpty()) return emptyList()
        val frameBytes = (channels.coerceAtLeast(1)) * 2
        val bytesPerSec = sampleRate.coerceAtLeast(8000) * frameBytes
        val targetBytes = alignToFrame(targetChunkSeconds.coerceAtLeast(10) * bytesPerSec, frameBytes)
        if (pcm.size <= targetBytes) return listOf(pcm)

        val overlapBytes = alignToFrame((overlapSeconds.coerceIn(0.0, 5.0) * bytesPerSec).toInt(), frameBytes)
        val searchRadius = alignToFrame(2 * bytesPerSec, frameBytes)
        val windowBytes = alignToFrame(bytesPerSec / 10, frameBytes).coerceAtLeast(frameBytes) // 100ms window

        val chunks = mutableListOf<ByteArray>()
        var start = 0
        while (start < pcm.size) {
            val nominalEnd = (start + targetBytes).coerceAtMost(pcm.size)
            val end = if (nominalEnd >= pcm.size) {
                pcm.size
            } else {
                findQuietestSplit(pcm, nominalEnd, searchRadius, windowBytes, start + targetBytes / 2, pcm.size, frameBytes)
            }
            if (end <= start) break
            chunks.add(pcm.copyOfRange(start, end))
            if (end >= pcm.size) break
            val nextStart = alignToFrame((end - overlapBytes).coerceAtLeast(start + frameBytes), frameBytes)
            start = nextStart
        }
        return chunks
    }

    private fun findQuietestSplit(
        pcm: ByteArray,
        nominalEnd: Int,
        radius: Int,
        windowBytes: Int,
        minEnd: Int,
        maxEnd: Int,
        frameBytes: Int
    ): Int {
        val lo = alignToFrame((nominalEnd - radius).coerceAtLeast(minEnd), frameBytes)
        val hi = alignToFrame((nominalEnd + radius).coerceAtMost(maxEnd - windowBytes), frameBytes)
        if (lo >= hi) return alignToFrame(nominalEnd, frameBytes)

        var bestOffset = alignToFrame(nominalEnd, frameBytes)
        var lowestEnergy = Long.MAX_VALUE
        var pos = lo
        while (pos <= hi) {
            val energy = meanAbsAmplitude(pcm, pos, windowBytes)
            if (energy < lowestEnergy) {
                lowestEnergy = energy
                bestOffset = pos + alignToFrame(windowBytes / 2, frameBytes)
            }
            pos += windowBytes
        }
        return alignToFrame(bestOffset.coerceIn(minEnd, maxEnd), frameBytes)
    }

    private fun meanAbsAmplitude(pcm: ByteArray, offset: Int, len: Int): Long {
        val end = (offset + len).coerceAtMost(pcm.size - 1)
        if (end <= offset) return Long.MAX_VALUE
        var sum = 0L
        var count = 0
        var i = offset
        while (i + 1 <= end) {
            val sample = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toInt()
            sum += abs(sample)
            count++
            i += 2
        }
        return if (count == 0) Long.MAX_VALUE else sum / count
    }

    private fun alignToFrame(value: Int, frameBytes: Int): Int {
        return (value / frameBytes) * frameBytes
    }

    /**
     * Decodes a large audio file into temporary mono 16kHz WAV chunks (returns null if the
     * file is already small enough for direct single-shot upload or cannot be decoded).
     * Callers are responsible for deleting returned files after use.
     */
    fun decodeAndSplitFile(
        file: File,
        cacheDir: File,
        targetChunkSeconds: Int = DEFAULT_CHUNK_SECONDS,
        overlapSeconds: Double = DEFAULT_OVERLAP_SECONDS
    ): List<File>? {
        if (!file.exists() || file.length() <= DIRECT_FILE_THRESHOLD_BYTES) {
            return null
        }
        return try {
            val decoded = decodeFileToMono16kPcm(file) ?: return null
            val pcmChunks = splitPcm(decoded.pcm, decoded.sampleRate, decoded.channels, targetChunkSeconds, overlapSeconds)
            if (pcmChunks.size <= 1) return null

            val outFiles = ArrayList<File>(pcmChunks.size)
            pcmChunks.forEachIndexed { idx, chunkPcm ->
                val wavBytes = OpusStream.toWav(chunkPcm, decoded.sampleRate, decoded.channels)
                val tmp = File(cacheDir, "stt_chunk_${System.currentTimeMillis()}_$idx.wav")
                FileOutputStream(tmp).use { it.write(wavBytes) }
                outFiles.add(tmp)
            }
            outFiles
        } catch (t: Throwable) {
            LogBus.warn("AudioChunker: Could not chunk ${file.name}, falling back to single upload: ${t.message}")
            null
        }
    }

    private data class DecodedPcm(val pcm: ByteArray, val sampleRate: Int, val channels: Int)

    private fun decodeFileToMono16kPcm(file: File): DecodedPcm? {
        if (file.name.endsWith(".wav", ignoreCase = true)) {
            val bytes = file.readBytes()
            if (bytes.size > 44 && String(bytes, 0, 4) == "RIFF") {
                val channels = ByteBuffer.wrap(bytes, 22, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt().coerceAtLeast(1)
                val rate = ByteBuffer.wrap(bytes, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int.coerceAtLeast(8000)
                return DecodedPcm(bytes.copyOfRange(44, bytes.size), rate, channels)
            }
        }

        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(file.absolutePath)
            var audioTrack = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrack = i
                    format = f
                    break
                }
            }
            if (audioTrack < 0 || format == null) return null
            extractor.selectTrack(audioTrack)

            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            val outPcm = ByteArrayOutputStream()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(buf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                    outIdx >= 0 -> {
                        if (info.size > 0) {
                            val outBuf = codec.getOutputBuffer(outIdx)!!
                            val chunk = ByteArray(info.size)
                            outBuf.position(info.offset)
                            outBuf.get(chunk)
                            outPcm.write(chunk)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }
            DecodedPcm(outPcm.toByteArray(), sampleRate, channels)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }
}
