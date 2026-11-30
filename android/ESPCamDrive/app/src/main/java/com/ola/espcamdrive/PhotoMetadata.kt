package com.ola.espcamdrive

import android.location.Location
import androidx.exifinterface.media.ExifInterface
import java.io.File

object PhotoMetadata {
    /** Called on a private .part file before publication/upload; no JPEG recompression. */
    fun writeLocation(file: File, location: Location) {
        ExifInterface(file).apply {
            setGpsInfo(location)
            if (location.hasAccuracy()) {
                setAttribute(ExifInterface.TAG_GPS_H_POSITIONING_ERROR, location.accuracy.toString())
            }
            saveAttributes()
        }
    }
}
