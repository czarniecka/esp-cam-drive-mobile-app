package com.ola.espcamdrive

import java.io.ByteArrayOutputStream

/** Incremental MJPEG reader. A damaged frame cannot grow the buffer without limit. */
internal class JpegFrames(private val maxBytes: Int = 4 * 1024 * 1024) {
    private val buffer = ByteArrayOutputStream(120_000)
    private var previous = -1
    private var inside = false

    fun accept(value: Int): ByteArray? {
        var frame: ByteArray? = null
        if (previous == 0xff && value == 0xd8) {
            buffer.reset()
            buffer.write(0xff)
            buffer.write(0xd8)
            inside = true
        } else if (inside) {
            buffer.write(value)
            if (buffer.size() > maxBytes) {
                buffer.reset()
                inside = false
            } else if (previous == 0xff && value == 0xd9) {
                frame = buffer.toByteArray()
                buffer.reset()
                inside = false
            }
        }
        previous = value
        return frame
    }
}
