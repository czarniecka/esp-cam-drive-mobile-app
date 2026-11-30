package com.ola.espcamdrive

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class JpegFramesTest {
    private fun frames(parser: JpegFrames, vararg bytes: Int): List<ByteArray> =
        bytes.asSequence().mapNotNull { parser.accept(it) }.toList()

    @Test fun ignoresMultipartHeadersAndSeparatesFrames() {
        val result = frames(JpegFrames(), 13, 10, 65, 0xff, 0xd8, 1, 0xff, 0xd9,
            13, 10, 0xff, 0xd8, 2, 0xff, 0xd9)
        assertEquals(2, result.size)
        assertArrayEquals(byteArrayOf(-1, -40, 1, -1, -39), result[0])
        assertArrayEquals(byteArrayOf(-1, -40, 2, -1, -39), result[1])
    }

    @Test fun markersCanSpanNetworkReads() {
        val parser = JpegFrames()
        assertEquals(0, frames(parser, 0xff).size)
        assertEquals(0, frames(parser, 0xd8, 12, 0xff).size)
        assertArrayEquals(byteArrayOf(-1, -40, 12, -1, -39), frames(parser, 0xd9).single())
    }

    @Test fun truncatedFrameIsDiscardedAtNextStart() {
        val result = frames(JpegFrames(), 0xff, 0xd8, 3, 4, 0xff, 0xd8, 5, 0xff, 0xd9)
        assertArrayEquals(byteArrayOf(-1, -40, 5, -1, -39), result.single())
    }

    @Test fun oversizedFrameIsDiscardedAndParserRecovers() {
        val parser = JpegFrames(maxBytes = 6)
        assertEquals(0, frames(parser, 0xff, 0xd8, 1, 2, 3, 4, 5, 0xff, 0xd9).size)
        assertArrayEquals(byteArrayOf(-1, -40, 6, -1, -39),
            frames(parser, 0xff, 0xd8, 6, 0xff, 0xd9).single())
    }

    @Test fun escapedJpegBytesDoNotEndTheFrame() {
        val result = frames(JpegFrames(), 0xff, 0xd8, 0xff, 0, 0xd9, 0xff, 0xd9)
        assertArrayEquals(byteArrayOf(-1, -40, -1, 0, -39, -1, -39), result.single())
    }
}
