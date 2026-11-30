package com.ola.espcamdrive

import android.app.Activity
import android.app.Application
import android.content.Context
import android.location.Location
import android.os.SystemClock
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class Item(
    val file: File,
    val id: UUID = UUID.nameUUIDFromBytes(file.name.toByteArray()),
    val isVideo: Boolean,
    val uploaded: Boolean = false,
    val thumb: Bitmap? = null,
)

/** Cały stan aplikacji. Żyje w obiekcie Application, więc pętla przetrwa zamknięcie ekranu. */
class AppModel(private val app: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Ogólne
    var items by mutableStateOf<List<Item>>(emptyList()); private set
    var status by mutableStateOf("Skonfiguruj kamerę i konto Google (ikona ⚙︎)"); private set
    var statusIsError by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var recording by mutableStateOf(false); private set
    var elapsed by mutableStateOf(0); private set
    var fps by mutableStateOf(0.0); private set
    var connection by mutableStateOf("Gotowa"); private set
    var sending by mutableStateOf<Set<UUID>>(emptySet()); private set
    var uploadError by mutableStateOf<String?>(null); private set
    var lastImage by mutableStateOf<Bitmap?>(null); private set

    // Tryb cykliczny
    var autoRunning by mutableStateOf(false); private set
    var autoStart by mutableStateOf<Long?>(null); private set
    var autoEnd by mutableStateOf<Long?>(null); private set
    var captured by mutableStateOf(0); private set
    var uploaded by mutableStateOf(0); private set
    var failed by mutableStateOf(0); private set
    var pending by mutableStateOf(0); private set

    val auth = GoogleAuth(app)
    private val drive = DriveUploader(auth, scope)
    private var autoJob: Job? = null
    private var stopFlag: StopFlag? = null
    private var cameraErrors = 0
    private var uploadErrorShown = false
    private var runningText = ""
    private val library = app.getSharedPreferences("library", Context.MODE_PRIVATE)
    private val locationPrefs = app.getSharedPreferences("photo-location", Context.MODE_PRIVATE)
    val photoLocation = PhotoLocation(app)
    var geotagPhotos by mutableStateOf(locationPrefs.getBoolean("enabled", false)); private set
    var photoLocationResult by mutableStateOf(""); private set
    var videoLocationResult by mutableStateOf(""); private set
    private var activityVisible = false
    private var locationServiceActive = false

    fun updateGeotagPhotos(enabled: Boolean) {
        if (busy || autoRunning) return
        geotagPhotos = enabled && photoLocation.hasPermission
        locationPrefs.edit().putBoolean("enabled", geotagPhotos).apply()
        refreshLocation()
    }

    fun setActivityVisible(visible: Boolean) {
        activityVisible = visible
        refreshLocation()
    }

    fun setLocationServiceActive(active: Boolean) {
        locationServiceActive = active
        refreshLocation()
    }

    private fun refreshLocation() {
        if (geotagPhotos && (activityVisible || locationServiceActive)) photoLocation.start()
        else photoLocation.stop()
    }

    init {
        scope.launch {
            val restored = withContext(Dispatchers.IO) {
                mediaDirectory().listFiles().orEmpty()
                    .filter { it.extension in setOf("jpg", "mp4") && it.length() > 0 }
                    .sortedByDescending { it.lastModified() }
                    .map { Item(file = it, isVideo = it.extension == "mp4",
                        uploaded = library.getBoolean("sent:${it.name}", false)) }
            }
            // A capture may have completed while the directory was being scanned.
            items = (items + restored).distinctBy { it.id }.sortedByDescending { it.file.lastModified() }
        }
    }

    private fun setStatus(text: String, error: Boolean = false) {
        status = text
        statusIsError = error
    }

    // region Google

    suspend fun signIn(activity: Activity) {
        try {
            auth.signIn(activity)
            setStatus("Zalogowano do Google")
        } catch (e: Exception) {
            setStatus("Logowanie: ${e.pl}", error = true)
        }
    }

    // endregion

    // region Zdjęcie / film (ręcznie)

    suspend fun photo(host: String, autoUpload: Boolean, folder: String) {
        if (busy || autoRunning) return
        busy = true
        try {
            setStatus("Pobieram zdjęcie…")
            val location = if (geotagPhotos) photoLocation.snapshot() else null
            val data = CameraClient(host).captureJPEG()
            val file = newFile("IMG", "jpg")
            photoLocationResult = savePhoto(file, data, location)
            lastImage = decode(data, 800)
            val item = Item(file = file, isVideo = false, thumb = decode(data, 120))
            insert(item)
            setStatus("Zdjęcie zapisane. $photoLocationResult")
            if (autoUpload) uploadItem(item.id, folder)
        } catch (e: Exception) {
            setStatus("Błąd: ${e.pl}", error = true)
        } finally {
            busy = false
        }
    }

    /** Owned by the application scope, so leaving the Compose screen cannot cancel it. */
    fun startRecording(host: String, autoUpload: Boolean, folder: String) {
        if (busy || autoRunning || recording) return
        // Capture exactly once, before connecting. Keep this snapshot across segments/reconnects.
        val recordingLocation = if (geotagPhotos) photoLocation.snapshot() else null
        videoLocationResult = when {
            recordingLocation != null -> "pozycja z początku nagrywania (±${recordingLocation.accuracy.toInt()} m)"
            geotagPhotos -> "brak świeżej pozycji przy starcie — film bez GPS"
            else -> "wyłączony"
        }
        busy = true
        recording = true
        elapsed = 0
        fps = 0.0
        connection = "Łączenie…"
        val flag = StopFlag()
        stopFlag = flag
        scope.launch {
            val started = SystemClock.elapsedRealtime()
            var segments = 0
            val ticker = launch {
                while (isActive) {
                    delay(1000)
                    elapsed = ((SystemClock.elapsedRealtime() - started) / 1000).toInt()
                }
            }
            try {
                KeepAliveService.start(app, "Nagrywanie — film zapisywany co minutę")
                setStatus("Łączę z kamerą…")
                var retries = 0
                while (!flag.isSet) {
                    try {
                        MJPEGRecorder.record(
                            CameraClient(host), stop = flag,
                            recordingLocation = recordingLocation,
                            newFile = { newFile("VID", "mp4") },
                            onPreview = { image, measuredFps ->
                                withContext(Dispatchers.Main.immediate) {
                                    lastImage = image
                                    fps = measuredFps
                                    if (!flag.isSet && connection != "Połączono") {
                                        connection = "Połączono"
                                        setStatus("Nagrywam — zapis fragmentów co minutę")
                                    }
                                    retries = 0
                                }
                            },
                            onSegment = { file ->
                                withContext(Dispatchers.Main.immediate) {
                                    segments++
                                    val item = Item(file = file, isVideo = true)
                                    insert(item)
                                    if (autoUpload) scope.launch { uploadItem(item.id, folder) }
                                }
                            },
                        )
                    } catch (e: CameraDisconnected) {
                        if (flag.isSet) break
                        retries++
                        fps = 0.0
                        val waitSeconds = minOf(15, retries * 2)
                        connection = "Ponawianie połączenia ($retries)"
                        setStatus("Brak obrazu. Ponowna próba za ${waitSeconds} s…", error = true)
                        // Check Stop frequently even while waiting for the next attempt.
                        repeat(waitSeconds * 4) { if (!flag.isSet) delay(250) }
                    }
                }
                setStatus(if (segments > 0) "Zapisano fragmenty filmu: $segments" else "Zatrzymano — brak nagrania")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setStatus("Nagrywanie zatrzymane: ${e.pl}. Zapisane fragmenty pozostają na telefonie.", true)
            } finally {
                ticker.cancel()
                recording = false
                stopFlag = null
                busy = false
                fps = 0.0
                connection = "Gotowa"
                KeepAliveService.stop(app)
            }
        }
    }

    fun stopRecording() {
        stopFlag?.set()
        setStatus("Kończę nagrywanie…")
    }

    private fun insert(item: Item) {
        items = (listOf(item) + items).distinctBy { it.id }
    }

    // endregion

    // region Wysyłka (ręczna)

    fun sendItem(id: UUID, folder: String) {
        scope.launch { uploadItem(id, folder) }
    }

    suspend fun uploadItem(id: UUID, folder: String) {
        val item = items.firstOrNull { it.id == id } ?: return
        if (item.uploaded || id in sending) return
        sending = sending + id
        // Persist the intended destination before attempting the network operation.
        library.edit().putString("pending:${item.file.name}", folder).apply()
        if (!recording && !autoRunning) setStatus("Wysyłam ${item.file.name}…")
        try {
            drive.upload(item.file, if (item.isVideo) "video/mp4" else "image/jpeg", folder)
            library.edit().putBoolean("sent:${item.file.name}", true)
                .remove("pending:${item.file.name}").apply()
            uploadError = null
            items = items.map { if (it.id == id) it.copy(uploaded = true) else it }
            if (!recording && !autoRunning) setStatus("Wysłano na Dysk: ${item.file.name}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            uploadError = "Nie wysłano ${item.file.name}: ${e.pl}. Plik jest na telefonie."
            if (!recording && !autoRunning) setStatus("Błąd wysyłki: ${e.pl}. Możesz ponowić wysyłkę.", true)
        } finally {
            sending = sending - id
        }
    }

    /** Retry persisted destinations, including after process restart. */
    fun retryUploads() {
        if (!auth.isSignedIn) {
            setStatus("Zaloguj się do Google, aby ponowić wysyłkę", true)
            return
        }
        items.filter { !it.uploaded && library.contains("pending:${it.file.name}") }.forEach { item ->
            val folder = library.getString("pending:${item.file.name}", null) ?: return@forEach
            scope.launch { uploadItem(item.id, folder) }
        }
    }

    // endregion

    // region Tryb cykliczny

    /**
     * Zdjęcia robione ze stałą częstotliwością. Wysyłka działa równolegle w tle,
     * więc wolne łącze nie opóźnia kolejnych zdjęć.
     */
    fun startAuto(host: String, interval: Double, folder: String, deleteAfter: Boolean) {
        if (autoJob != null || busy || recording) return
        captured = 0; uploaded = 0; failed = 0; pending = 0
        cameraErrors = 0
        uploadErrorShown = false
        autoStart = System.currentTimeMillis()
        autoEnd = null
        autoRunning = true
        runningText = "Cykl działa: zdjęcie co ${formatInterval(interval)}"

        try {
            KeepAliveService.start(app, runningText, trackLocation = geotagPhotos)
        } catch (e: Exception) {
            autoRunning = false
            autoEnd = System.currentTimeMillis()
            setStatus("Nie można uruchomić cyklu: ${e.pl}", true)
            return
        }
        setStatus(runningText)

        val camera = CameraClient(host)
        autoJob = scope.launch {
            val step = (interval * 1000).toLong().coerceAtLeast(1)
            var next = System.nanoTime()
            while (isActive) {
                next += step * 1_000_000
                autoShot(camera, folder, deleteAfter)
                val now = System.nanoTime()
                if (now > next) next = now   // spóźnione klatki pomijamy, nie nadganiamy
                delay((next - now) / 1_000_000)
            }
        }
    }

    fun stopAuto() {
        autoJob?.cancel()
        autoJob = null
        autoRunning = false
        autoEnd = System.currentTimeMillis()
        KeepAliveService.stop(app)
        setStatus("Zatrzymano")
    }

    private suspend fun autoShot(camera: CameraClient, folder: String, deleteAfter: Boolean) {
        try {
            val location = if (geotagPhotos) photoLocation.snapshot() else null
            val data = camera.captureJPEG(timeoutSec = 5)
            if (!autoRunning) return
            val file = newFile("IMG", "jpg")
            photoLocationResult = savePhoto(file, data, location)
            captured += 1
            insert(Item(file = file, isVideo = false))
            library.edit().putString("pending:${file.name}", folder).apply()
            lastImage = decode(data, 800)
            if (cameraErrors > 0) {
                cameraErrors = 0
                setStatus(runningText)
            }
            pending += 1
            scope.launch { autoUpload(file, folder, deleteAfter) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!autoRunning) return
            cameraErrors += 1
            failed += 1
            setStatus("Kamera nie odpowiada ($cameraErrors z rzędu): ${e.pl}", error = true)
        }
    }

    private suspend fun autoUpload(file: File, folder: String, deleteAfter: Boolean) {
        val id = UUID.nameUUIDFromBytes(file.name.toByteArray())
        if (id in sending) { pending -= 1; return }
        sending = sending + id
        try {
            drive.upload(file, "image/jpeg", folder)
            uploaded += 1
            library.edit().putBoolean("sent:${file.name}", true).remove("pending:${file.name}").apply()
            items = items.map { if (it.file == file) it.copy(uploaded = true) else it }
            if (deleteAfter && withContext(Dispatchers.IO) { file.delete() }) {
                items = items.filterNot { it.file == file }
                library.edit().remove("sent:${file.name}").apply()
            }
            if (uploadErrorShown && cameraErrors == 0) {
                uploadErrorShown = false
                if (autoRunning) setStatus(runningText)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Plik zostaje na telefonie (Android/data/com.ola.espcamdrive/files/ESPCam).
            failed += 1
            uploadErrorShown = true
            setStatus("Błąd wysyłki: ${e.pl}", error = true)
        } finally {
            sending = sending - id
            pending -= 1
        }
    }

    // endregion

    // region Pliki

    private val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)   // z milisekundami: przy 0,5 s nazwy muszą być unikalne

    private fun mediaDirectory(): File =
        File(app.getExternalFilesDir(null) ?: app.filesDir, "ESPCam").apply { mkdirs() }

    private fun newFile(prefix: String, ext: String): File {
        return File(mediaDirectory(), "${prefix}_${synchronized(stamp) { stamp.format(Date()) }}_${UUID.randomUUID().toString().take(8)}.$ext")
    }

    private suspend fun savePhoto(file: File, data: ByteArray, location: Location?): String = withContext(Dispatchers.IO) {
        val partial = File(file.path + ".part")
        try {
            partial.writeBytes(data)
            val result = if (location != null) {
                try {
                    PhotoMetadata.writeLocation(partial, location)
                    "GPS zapisany w EXIF (±${location.accuracy.toInt()} m)"
                } catch (_: Exception) {
                    // A metadata error must not lose the original photo or publish a damaged file.
                    partial.writeBytes(data)
                    "Nie udało się zapisać GPS — zdjęcie bez lokalizacji"
                }
            } else if (geotagPhotos) "Brak świeżej pozycji — zdjęcie bez GPS" else "GPS wyłączony"
            if (!partial.renameTo(file)) throw AppError("Nie udało się zapisać zdjęcia")
            result
        } finally {
            partial.delete()
        }
    }

    /** Dekoduje JPEG do miniatury o boku nie większym niż [max] px. */
    private suspend fun decode(data: ByteArray, max: Int): Bitmap? = withContext(Dispatchers.Default) {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, o)
        var s = 1
        while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= max) s *= 2
        BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = s })
    }

    // endregion
}
