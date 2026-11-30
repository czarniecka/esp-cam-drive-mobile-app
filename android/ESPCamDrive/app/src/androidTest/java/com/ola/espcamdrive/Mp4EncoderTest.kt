package com.ola.espcamdrive

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.location.Location
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Device test: proves MP4 timestamps, image orientation, and EGL handoff between IO threads. */
@RunWith(AndroidJUnit4::class)
class Mp4EncoderTest {
    @Test fun recordsPlayableFramesAcrossThreads() {
        verifyRecording(null)
    }

    @Test fun storesStartingLocationInPlayableMp4() {
        verifyRecording(Location("gps").apply {
            latitude = -33.8688
            longitude = -151.2093
        })
    }

    private fun verifyRecording(location: Location?) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("encoder-test-", ".mp4", context.cacheDir)
        val frame = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
        Canvas(frame).apply {
            drawColor(Color.BLUE)
            drawRect(0f, 0f, 320f, 120f, Paint().apply { color = Color.RED })
        }
        val workers = List(2) { Executors.newSingleThreadExecutor() }
        var encoder: Mp4Encoder? = null
        try {
            val active = Mp4Encoder(file, 320, 240, location)
            encoder = active
            repeat(12) { index ->
                workers[index % 2].submit {
                    active.addFrame(frame, 1_000_000_000L + index * 100_000_000L)
                }.get(10, TimeUnit.SECONDS)
            }
            assertTrue(active.finish())
            encoder = null
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(file.path)
                assertEquals("video/mp4", reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE))
                assertEquals("320", reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH))
                val gps = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)
                if (location == null) {
                    assertNull("No fabricated position when location is unavailable/disabled", gps)
                } else {
                    assertNotNull("MP4 contains ISO 6709 location", gps)
                    val coordinates = Regex("([+-]\\d+(?:\\.\\d+)?)([+-]\\d+(?:\\.\\d+)?)/")
                        .matchEntire(gps!!)!!
                    assertEquals(location.latitude, coordinates.groupValues[1].toDouble(), 0.0002)
                    assertEquals(location.longitude, coordinates.groupValues[2].toDouble(), 0.0002)
                }
                val duration = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
                assertTrue("Duration follows input timestamps: $duration", duration in 1000..1500)
                val decoded = reader.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)!!
                try {
                    val top = decoded.getPixel(160, 30)
                    val bottom = decoded.getPixel(160, 210)
                    assertTrue("Red stays at top", Color.red(top) > 180 && Color.blue(top) < 60)
                    assertTrue("Blue stays at bottom", Color.blue(bottom) > 180 && Color.red(bottom) < 60)
                } finally {
                    decoded.recycle()
                }
            } finally {
                reader.release()
            }
        } finally {
            encoder?.abort()
            workers.forEach { it.shutdownNow() }
            frame.recycle()
            file.delete()
        }
    }
}
