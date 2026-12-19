package com.daraza.app.ai.sarvam

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Facts read from a RIFF/WAVE header, used to validate a recording before spending a network call on it. */
data class WavInfo(val sampleRate: Int, val channels: Int, val bitsPerSample: Int, val dataBytes: Long) {
    val durationMillis: Long
        get() = if (sampleRate <= 0 || channels <= 0 || bitsPerSample <= 0) 0 else dataBytes * 1000 / (sampleRate.toLong() * channels * (bitsPerSample / 8))

    companion object {
        /** Null when the file is not a PCM WAV we can read. */
        fun read(file: File): WavInfo? = try {
            RandomAccessFile(file, "r").use { f ->
                if (f.length() < 44) return null
                val head = ByteArray(12).also(f::readFully)
                if (String(head, 0, 4, Charsets.US_ASCII) != "RIFF" || String(head, 8, 4, Charsets.US_ASCII) != "WAVE") return null
                var sampleRate = 0; var channels = 0; var bits = 0; var dataBytes = -1L
                while (f.filePointer + 8 <= f.length()) {
                    val ch = ByteArray(8).also(f::readFully)
                    val id = String(ch, 0, 4, Charsets.US_ASCII)
                    val size = ByteBuffer.wrap(ch, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
                    if (id == "fmt ") {
                        val fmt = ByteArray(minOf(size, 16L).toInt()).also(f::readFully)
                        val b = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                        b.short // audio format
                        channels = b.short.toInt(); sampleRate = b.int; b.int; b.short; bits = b.short.toInt()
                        f.seek(f.filePointer + (size - fmt.size) + (size and 1))
                    } else if (id == "data") {
                        // A streaming writer may leave the size unset; trust the real file length if the header is larger.
                        dataBytes = minOf(size, f.length() - f.filePointer)
                        break
                    } else {
                        f.seek(f.filePointer + size + (size and 1))
                    }
                }
                if (dataBytes < 0 || sampleRate <= 0 || channels <= 0 || bits <= 0) null else WavInfo(sampleRate, channels, bits, dataBytes)
            }
        } catch (_: Exception) {
            null
        }

        /** A canonical 44-byte header for 16-bit PCM. */
        fun header(dataBytes: Int, sampleRate: Int, channels: Int = 1, bits: Int = 16): ByteArray {
            val b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray()).putInt(36 + dataBytes).put("WAVE".toByteArray())
            b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort()).putInt(sampleRate)
                .putInt(sampleRate * channels * bits / 8).putShort((channels * bits / 8).toShort()).putShort(bits.toShort())
            b.put("data".toByteArray()).putInt(dataBytes)
            return b.array()
        }
    }
}
