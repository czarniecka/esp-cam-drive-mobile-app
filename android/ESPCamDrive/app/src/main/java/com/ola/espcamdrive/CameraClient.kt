package com.ola.espcamdrive

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.EOFException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/** Połączenia do kamery idą przez WiFi, nawet gdy sieć WiFi kamery nie ma internetu. */
object Net {
    fun openLocal(url: URL): HttpURLConnection {
        val cm = EspApp.instance.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val wifi = cm.allNetworks.firstOrNull {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
        return (wifi?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
    }
}

/**
 * Zakłada standardowy szkic Arduino "CameraWebServer":
 *   zdjęcie:  http://IP/capture   (port 80)
 *   strumień: http://IP:81/stream (MJPEG)
 */
class CameraClient(private val host: String) {
    private val base: String
        get() {
            var h = host.trim()
            for (p in listOf("http://", "https://")) if (h.startsWith(p)) h = h.removePrefix(p)
            return h.trimEnd('/')
        }
    private val hostOnly: String get() = base.split(":").firstOrNull().orEmpty()

    val captureURL: URL? get() = runCatching { URL("http://$base/capture") }.getOrNull()
    val streamURL: URL? get() = runCatching { URL("http://$hostOnly:81/stream") }.getOrNull()

    suspend fun captureJPEG(timeoutSec: Int = 10): ByteArray = withContext(Dispatchers.IO) {
        val url = captureURL ?: throw AppError("Nieprawidłowy adres kamery")
        val conn = Net.openLocal(url)
        try {
            conn.connectTimeout = timeoutSec * 1000
            conn.readTimeout = timeoutSec * 1000
            conn.useCaches = false
            val code = conn.responseCode
            val data = if (code == 200) conn.inputStream.use { it.readBytes() } else ByteArray(0)
            if (code != 200 || data.size <= 1000 ||
                data[0] != 0xFF.toByte() || data[1] != 0xD8.toByte()
            ) throw AppError("Kamera nie zwróciła zdjęcia (sprawdź adres IP)")
            data
        } finally {
            conn.disconnect()
        }
    }
}

/** Bezpieczna dla wątków flaga "zakończ nagrywanie". */
class StopFlag {
    private val v = AtomicBoolean(false)
    val isSet: Boolean get() = v.get()
    fun set() = v.set(true)
}

/** Only camera transport failures are retried; encoder and disk errors stop recording. */
class CameraDisconnected(cause: IOException) : IOException("Utracono połączenie z kamerą", cause)

/** One MJPEG connection feeds both the preview and independently finalized MP4 segments. */
object MJPEGRecorder {
    suspend fun record(
        camera: CameraClient,
        stop: StopFlag,
        segmentSeconds: Int = 60,
        newFile: () -> File,
        onPreview: suspend (Bitmap, Double) -> Unit,
        onSegment: suspend (File) -> Unit,
        recordingLocation: android.location.Location? = null,
    ) = withContext(Dispatchers.IO) {
        val streamURL = camera.streamURL ?: throw AppError("Nieprawidłowy adres kamery")
        val conn = Net.openLocal(streamURL)
        conn.connectTimeout = 5_000
        conn.readTimeout = 5_000
        conn.useCaches = false
        var encoder: Mp4Encoder? = null
        var target: File? = null
        var partial: File? = null
        var segmentStart = 0L
        var lastPreview = 0L
        var sampleStart = System.nanoTime()
        var sampleFrames = 0
        var fps = 0.0

        suspend fun finishSegment() {
            val enc = encoder ?: return
            encoder = null
            if (!enc.finish()) throw AppError("Nie udało się zapisać filmu")
            val tmp = partial ?: throw AppError("Brak pliku nagrania")
            val file = target ?: throw AppError("Brak nazwy nagrania")
            if (!tmp.renameTo(file)) throw AppError("Nie udało się zakończyć zapisu filmu")
            partial = null
            target = null
            onSegment(file)
        }

        try {
            val code = try { conn.responseCode } catch (e: IOException) { throw CameraDisconnected(e) }
            if (code != 200) throw CameraDisconnected(IOException("Kamera HTTP $code"))
            val input = try {
                BufferedInputStream(conn.inputStream, 64 * 1024)
            } catch (e: IOException) { throw CameraDisconnected(e) }
            input.use {
                val parser = JpegFrames()
                val chunk = ByteArray(16 * 1024)
                var lastFrame = System.nanoTime()
                while (!stop.isSet) {
                    val count = try { it.read(chunk) } catch (e: IOException) { throw CameraDisconnected(e) }
                    if (count < 0) throw CameraDisconnected(EOFException("Koniec strumienia"))
                    for (i in 0 until count) {
                        if (stop.isSet) break
                        val bytes = parser.accept(chunk[i].toInt() and 0xff) ?: continue
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: continue
                        try {
                            val now = System.nanoTime()
                            lastFrame = now
                            if (encoder != null && now - segmentStart >= segmentSeconds * 1_000_000_000L) {
                                finishSegment()
                            }
                            if (encoder == null) {
                                val file = newFile()
                                // Leave space for finalization and other apps; never fill the disk completely.
                                if (file.parentFile!!.usableSpace < 100L * 1024 * 1024) {
                                    throw AppError("Za mało miejsca na nagranie (wymagane 100 MB)")
                                }
                                target = file
                                val tmp = File(file.path + ".part")
                                partial = tmp
                                encoder = Mp4Encoder(tmp, bmp.width, bmp.height, recordingLocation)
                                segmentStart = now
                            }
                            encoder!!.addFrame(bmp)
                            sampleFrames++
                            if (now - sampleStart >= 1_000_000_000L) {
                                fps = sampleFrames * 1e9 / (now - sampleStart)
                                sampleStart = now
                                sampleFrames = 0
                            }
                            // Preview up to 25 fps; the encoder still receives every decoded frame.
                            if (now - lastPreview >= 40_000_000L) {
                                val scale = minOf(1.0, 800.0 / maxOf(bmp.width, bmp.height))
                                val preview = Bitmap.createScaledBitmap(bmp,
                                    (bmp.width * scale).toInt().coerceAtLeast(1),
                                    (bmp.height * scale).toInt().coerceAtLeast(1), true)
                                // createScaledBitmap may return its input, which is recycled below.
                                val owned = if (preview === bmp) bmp.copy(Bitmap.Config.ARGB_8888, false) else preview
                                if (owned != null) onPreview(owned, fps)
                                lastPreview = now
                            }
                        } finally {
                            bmp.recycle()
                        }
                    }
                    if (System.nanoTime() - lastFrame > 10_000_000_000L) {
                        throw CameraDisconnected(IOException("Brak poprawnych klatek przez 10 s"))
                    }
                }
            }
            finishSegment()
        } catch (e: CameraDisconnected) {
            // Finalize all frames already received before reconnecting.
            finishSegment()
            if (!stop.isSet) throw e
        } finally {
            encoder?.abort()
            partial?.delete()
            conn.disconnect()
        }
    }
}

/** Koder H.264 z wejściem przez Surface; klatki dostają znaczniki czasu rzeczywistego. */
internal class Mp4Encoder(
    file: File, srcW: Int, srcH: Int, recordingLocation: android.location.Location? = null,
) {
    private val w = srcW and 1.inv()
    private val h = srcH and 1.inv()
    private val codec: MediaCodec
    private val surface: android.view.Surface
    private val renderer: EncoderSurface
    private val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var muxerStarted = false
    private var firstPts = -1L
    private var written = 0

    init {
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, (w * h * 4).coerceIn(1_000_000, 8_000_000))
            setInteger(MediaFormat.KEY_FRAME_RATE, 20)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        codec = try {
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        } catch (e: Exception) {
            muxer.release()
            throw e
        }
        var createdSurface: android.view.Surface? = null
        try {
            // MP4 location metadata (ISO 6709) must be set before muxer.start().
            // Every segment receives the same snapshot from the start of the recording session.
            recordingLocation?.let { muxer.setLocation(it.latitude.toFloat(), it.longitude.toFloat()) }
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            createdSurface = codec.createInputSurface()
            codec.start()
        } catch (e: Exception) {
            createdSurface?.release()
            codec.release()
            muxer.release()
            throw e
        }
        surface = createdSurface
        renderer = try {
            EncoderSurface(surface, w, h)
        } catch (e: Exception) {
            runCatching { codec.stop() }
            codec.release()
            surface.release()
            muxer.release()
            throw e
        }
    }

    fun addFrame(bmp: Bitmap, timestampNs: Long = System.nanoTime()) {
        drain(false)
        renderer.draw(bmp, timestampNs)
        drain(false)
    }

    /** Zamyka plik. Zwraca false, gdy nic nie zapisano. */
    fun finish(): Boolean {
        return try {
            codec.signalEndOfInputStream()
            drain(true)
            if (muxerStarted) {
                muxer.stop()
                muxerStarted = false
            }
            written > 0
        } finally {
            release()
        }
    }

    fun abort() = release()

    private fun release() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
        runCatching { renderer.release() }
        runCatching { surface.release() }
        runCatching { if (muxerStarted) muxer.stop() }
        runCatching { muxer.release() }
        muxerStarted = false
    }

    private fun drain(untilEnd: Boolean) {
        var idle = 0
        while (true) {
            val i = codec.dequeueOutputBuffer(info, if (untilEnd) 10_000 else 0)
            when {
                i == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!untilEnd) return
                    if (++idle > 300) throw AppError("Koder nie zakończył zapisu filmu")
                }
                i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                    muxerStarted = true
                }
                i >= 0 -> {
                    val data = codec.getOutputBuffer(i)
                    val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (data != null && info.size > 0 && !isConfig && muxerStarted) {
                        if (firstPts < 0) firstPts = info.presentationTimeUs
                        info.presentationTimeUs -= firstPts
                        data.position(info.offset)
                        data.limit(info.offset + info.size)
                        muxer.writeSampleData(track, data, info)
                        written++
                    }
                    codec.releaseOutputBuffer(i, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }
}
