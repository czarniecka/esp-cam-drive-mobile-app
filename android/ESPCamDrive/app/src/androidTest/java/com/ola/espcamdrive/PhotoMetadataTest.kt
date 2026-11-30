package com.ola.espcamdrive

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.location.Location
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PhotoMetadataTest {
    @Test fun gpsSurvivesSavingWithoutChangingPixels() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("photo-gps-", ".jpg.part", context.cacheDir)
        val source = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        source.eraseColor(android.graphics.Color.BLUE)
        try {
            file.outputStream().use { source.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            val before = BitmapFactory.decodeFile(file.path)
            val position = Location("gps").apply {
                latitude = -33.8688
                longitude = -151.2093
                altitude = 42.5
                accuracy = 7f
                time = 1_800_000_000_000L
            }
            PhotoMetadata.writeLocation(file, position)
            val exif = ExifInterface(file)
            val coordinates = exif.latLong!!
            assertEquals(position.latitude, coordinates[0], 0.00001)
            assertEquals(position.longitude, coordinates[1], 0.00001)
            assertEquals(position.altitude, exif.getAltitude(0.0), 0.01)
            assertEquals(7.0, exif.getAttributeDouble(ExifInterface.TAG_GPS_H_POSITIONING_ERROR, 0.0), 0.01)
            assertNotNull(exif.getAttribute(ExifInterface.TAG_GPS_DATESTAMP))
            val after = BitmapFactory.decodeFile(file.path)
            try {
                assertTrue("EXIF update preserves decoded image", before.sameAs(after))
            } finally { before.recycle(); after.recycle() }
        } finally { source.recycle(); file.delete() }
    }

    @Test fun excludesStaleFutureAndInvalidPositions() {
        val now = 100_000_000_000L
        val fix = Location("gps").apply {
            latitude = 52.2297; longitude = 21.0122; accuracy = 5f
            elapsedRealtimeNanos = now
        }
        assertNotNull(PhotoLocation.freshLocation(fix, now))
        assertNotNull(PhotoLocation.freshLocation(fix, now + PhotoLocation.MAX_AGE_NANOS))
        assertNull(PhotoLocation.freshLocation(fix, now + PhotoLocation.MAX_AGE_NANOS + 1))
        assertNull(PhotoLocation.freshLocation(fix, now - 1))
        assertNull(PhotoLocation.freshLocation(null, now))
        fix.latitude = Double.NaN
        assertNull(PhotoLocation.freshLocation(fix, now))
        fix.latitude = 52.2297
        fix.removeAccuracy()
        assertNull(PhotoLocation.freshLocation(fix, now))
    }
}
