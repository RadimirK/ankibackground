package com.ankibackground.audio

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal fun File.writeTestWav() {
    val wav = ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN)
    wav.put("RIFF".toByteArray()).putInt(38).put("WAVE".toByteArray())
    wav.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
    wav.putInt(16_000).putInt(32_000).putShort(2).putShort(16)
    wav.put("data".toByteArray()).putInt(2).putShort(1)
    writeBytes(wav.array())
}
