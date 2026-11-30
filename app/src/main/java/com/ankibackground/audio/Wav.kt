package com.ankibackground.audio

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** Require a complete RIFF/WAVE container with a format and a non-empty audio payload. */
internal fun File.isValidWav(): Boolean {
    if (!isFile || length() < 44L) return false
    return try {
        RandomAccessFile(this, "r").use { input ->
            if (input.readInt() != RIFF) return false
            val end = input.readLittleEndianSize() + 8L
            if (end > input.length() || input.readInt() != WAVE) return false

            var hasFormat = false
            var hasAudio = false
            while (input.filePointer + 8L <= end) {
                val chunk = input.readInt()
                val size = input.readLittleEndianSize()
                val chunkEnd = input.filePointer + size
                if (chunkEnd > end) return false
                if (chunk == FORMAT && size >= 16) hasFormat = input.hasWaveFormat()
                if (chunk == DATA && size > 0) hasAudio = true
                input.seek(chunkEnd + size % 2)
            }
            hasFormat && hasAudio
        }
    } catch (_: IOException) {
        false
    }
}

private fun RandomAccessFile.readLittleEndianSize(): Long =
    Integer.toUnsignedLong(Integer.reverseBytes(readInt()))

private fun RandomAccessFile.hasWaveFormat(): Boolean =
    readUnsignedShort() != 0 && readUnsignedShort() != 0 &&
        readLittleEndianSize() > 0 && readLittleEndianSize() > 0 && readUnsignedShort() != 0

private const val RIFF = 0x52494646
private const val WAVE = 0x57415645
private const val FORMAT = 0x666d7420
private const val DATA = 0x64617461
