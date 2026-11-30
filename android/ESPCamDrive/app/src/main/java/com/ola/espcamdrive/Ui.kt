package com.ola.espcamdrive

import android.content.Context
import android.content.Intent
import android.Manifest
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.CameraEnhance
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import java.util.Locale

private val Green = Color(0xFF34C759)
private val Red = Color(0xFFFF3B30)
private val Orange = Color(0xFFFF9500)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        android.os.Build.VERSION.SDK_INT >= 31 ->
            if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

/** Ustawienia zapamiętywane między uruchomieniami (odpowiednik @AppStorage). */
private class Prefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    var host by mutableStateOf(p.getString("host", "") ?: "")
    var cameraId by mutableStateOf(p.getString("cameraId", "") ?: "")
    var folder by mutableStateOf(p.getString("folder", "ESP32-CAM") ?: "ESP32-CAM")
    var autoMode by mutableStateOf(p.getBoolean("autoMode", false))
    var interval by mutableStateOf(p.getFloat("intervalSec", 1f).toDouble())
    var uploadVideo by mutableStateOf(p.getBoolean("uploadVideo", false))
    var deleteAfter by mutableStateOf(p.getBoolean("deleteAfter", true))

    fun save() = p.edit()
        .putString("host", host).putString("folder", folder)
        .putString("cameraId", cameraId)
        .putBoolean("autoMode", autoMode).putFloat("intervalSec", interval.toFloat())
        .putBoolean("uploadVideo", uploadVideo).putBoolean("deleteAfter", deleteAfter).apply()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContentScreen(model: AppModel, activity: android.app.Activity, ensureNotifications: () -> Unit) {
    val prefs = remember { Prefs(activity) }
    var showSettings by remember { mutableStateOf(prefs.host.isBlank()) }
    val signedIn = model.auth.isSignedIn
    val hostEmpty = prefs.host.isBlank()

    LaunchedEffect(Unit) {
        val initialId = prefs.cameraId
        val initialHost = prefs.host
        if (initialId.isNotBlank() || initialHost.isBlank()) {
            try {
                val cameras = CameraDiscovery(activity).find()
                val camera = if (initialId.isNotBlank()) cameras.find { it.deviceId == initialId }
                    else cameras.singleOrNull()
                if (camera != null && !model.busy && !model.autoRunning &&
                    prefs.cameraId == initialId && prefs.host == initialHost) {
                    prefs.host = camera.host
                    prefs.cameraId = camera.deviceId
                    prefs.save()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Manual IP and the explicit discovery/USB controls remain available.
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("ESP Cam Drive", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Filled.Settings, contentDescription = "Ustawienia")
                    }
                },
            )
        },
    ) { pad ->
        LazyColumn(
            modifier = Modifier.padding(pad).fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (hostEmpty || !signedIn) item { SetupBanner(hostEmpty, signedIn) { showSettings = true } }
            item { PreviewSection(model) }
            item { ControlsSection(model, prefs, signedIn, hostEmpty, ensureNotifications) }
            if (prefs.autoMode && (model.autoRunning || model.autoStart != null)) item { StatsSection(model) }
            if (model.items.isNotEmpty()) {
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Pliki (${model.items.size})", Modifier.weight(1f))
                        TextButton(onClick = { model.retryUploads() }, enabled = signedIn) {
                            Text("Ponów wysyłki")
                        }
                    }
                }
                items(model.items, key = { it.id }) { item ->
                    ItemRow(item, item.id in model.sending,
                        onOpen = { openMedia(activity, item, false) },
                        onShare = { openMedia(activity, item, true) },
                        onUpload = { model.sendItem(item.id, prefs.folder) })
                }
            }
        }
    }

    if (showSettings) {
        SettingsSheet(model, prefs, activity) { prefs.save(); showSettings = false }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text.uppercase(Locale.getDefault()), fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp))
}

@Composable
private fun SetupBanner(hostEmpty: Boolean, signedIn: Boolean, onOpen: () -> Unit) {
    val text = listOfNotNull(
        if (hostEmpty) "podaj adres IP kamery" else null,
        if (signedIn) null else "zaloguj się do Google, jeśli chcesz wysyłać pliki na Dysk",
    ).joinToString(", ").replaceFirstChar { it.uppercase() }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Filled.Warning, null, tint = Orange, modifier = Modifier.size(18.dp))
                Text("Konfiguracja aplikacji", color = Orange, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            }
            Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = onOpen, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                Text("Otwórz ustawienia")
            }
        }
    }
}

@Composable
private fun PreviewSection(model: AppModel) {
    LaunchedEffect(model.geotagPhotos) {
        while (model.geotagPhotos) {
            model.photoLocation.tick()
            kotlinx.coroutines.delay(1000)
        }
    }
    val statusColor = when {
        model.statusIsError -> Red
        model.autoRunning || model.recording -> Green
        else -> Color.Gray
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                Modifier.fillMaxWidth().height(220.dp).clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                val img = model.lastImage
                if (img != null) {
                    Image(img.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.CameraEnhance, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Brak podglądu", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (model.recording) {
                    Row(
                        Modifier.align(Alignment.TopStart).padding(8.dp).clip(CircleShape).background(Red)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(Icons.Filled.FiberManualRecord, null, Modifier.size(10.dp), tint = Color.White)
                        Text("REC ${formatDuration(model.elapsed.toDouble())}", color = Color.White,
                            fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    }
                }
            }
            Row(Modifier.padding(horizontal = 8.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.padding(top = 5.dp).size(10.dp).clip(CircleShape).background(statusColor))
                Text(model.status, fontSize = 13.sp)
            }
            if (model.recording) {
                Text("${model.connection} • ${String.format(Locale.getDefault(), "%.1f", model.fps)} FPS",
                    modifier = Modifier.padding(horizontal = 8.dp), fontSize = 12.sp)
            }
            if (model.geotagPhotos) {
                Text(model.photoLocation.status, fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 8.dp))
            }
            if (model.photoLocationResult.isNotEmpty()) {
                Text("Ostatnie zdjęcie: ${model.photoLocationResult}", fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 8.dp))
            }
            if (model.videoLocationResult.isNotEmpty()) {
                Text("GPS filmu: ${model.videoLocationResult}", fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 8.dp))
            }
            if (model.sending.isNotEmpty()) {
                Text("Pliki w wysyłce: ${model.sending.size}", fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 8.dp))
            }
            model.uploadError?.let { error ->
                Text(error, color = Orange, fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 8.dp))
            }
        }
    }
}

@Composable
private fun ControlsSection(
    model: AppModel, prefs: Prefs, signedIn: Boolean, hostEmpty: Boolean, ensureNotifications: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val lockMode = model.autoRunning || model.recording
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionTitle("Sterowanie")
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val modes = listOf("Ręczny" to false, "Cykliczny" to true)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    modes.forEachIndexed { i, (label, value) ->
                        SegmentedButton(
                            selected = prefs.autoMode == value,
                            onClick = { prefs.autoMode = value; prefs.save() },
                            enabled = !lockMode,
                            shape = SegmentedButtonDefaults.itemShape(i, modes.size),
                        ) { Text(label) }
                    }
                }
                Text(
                    if (prefs.autoMode) "Zdjęcia robią się same w wybranym odstępie i od razu trafiają na Dysk."
                    else "Zdjęcie lub film pojawia się na liście, na Dysk wysyłasz je przyciskiem przy pliku.",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Wysyłaj fragmenty filmu na Dysk", Modifier.weight(1f))
                    Switch(prefs.uploadVideo, { prefs.uploadVideo = it; prefs.save() },
                        enabled = !lockMode && signedIn)
                }
                Text("Film zapisuje się co minutę. Podgląd działa również podczas nagrywania.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

                if (prefs.autoMode) {
                    IntervalPicker(prefs.interval, enabled = !model.autoRunning) { prefs.interval = it; prefs.save() }

                    if (prefs.interval < 1) {
                        Text(
                            "Przy takim odstępie kamera i internet muszą wyrabiać ok. ${(1 / prefs.interval).let { Math.round(it).toInt() }} zdjęcia na sekundę. Jeśli nie zdążą, spóźnione klatki zostaną pominięte.",
                            fontSize = 13.sp, color = Orange,
                        )
                    }

                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Usuń z telefonu po wysłaniu", Modifier.weight(1f))
                        Switch(prefs.deleteAfter, { prefs.deleteAfter = it; prefs.save() }, enabled = !model.autoRunning)
                    }

                    if (model.autoRunning) {
                        Button(
                            onClick = { model.stopAuto() },
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Red),
                        ) {
                            Icon(Icons.Filled.Stop, null); Spacer(Modifier.width(8.dp)); Text("Zatrzymaj")
                        }
                    } else {
                        Button(
                            onClick = {
                                ensureNotifications()
                                model.startAuto(prefs.host, prefs.interval, prefs.folder, prefs.deleteAfter)
                            },
                            enabled = !(hostEmpty || !signedIn || model.busy),
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Green),
                        ) {
                            Icon(Icons.Filled.PlayArrow, null); Spacer(Modifier.width(8.dp))
                            Text("Start: zdjęcie co ${formatInterval(prefs.interval)}")
                        }
                    }
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(
                        onClick = { scope.launch { model.photo(prefs.host, prefs.autoMode, prefs.folder) } },
                        enabled = !(model.busy || model.autoRunning || hostEmpty),
                        modifier = Modifier.weight(1f).height(48.dp),
                    ) {
                        Icon(Icons.Filled.CameraAlt, null); Spacer(Modifier.width(6.dp)); Text("Zdjęcie")
                    }
                    if (model.recording) {
                        OutlinedButton(
                            onClick = { model.stopRecording() },
                            modifier = Modifier.weight(1f).height(48.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Red),
                        ) {
                            Icon(Icons.Filled.StopCircle, null); Spacer(Modifier.width(6.dp)); Text("Zakończ")
                        }
                    } else {
                        OutlinedButton(
                            onClick = {
                                ensureNotifications()
                                model.startRecording(prefs.host, prefs.uploadVideo && signedIn, prefs.folder)
                            },
                            enabled = !(model.busy || model.autoRunning || hostEmpty),
                            modifier = Modifier.weight(1f).height(48.dp),
                        ) {
                            Icon(Icons.Filled.Videocam, null); Spacer(Modifier.width(6.dp)); Text("Nagrywaj")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IntervalPicker(value: Double, enabled: Boolean, onChange: (Double) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Odstęp", Modifier.weight(1f))
        Box {
            TextButton(onClick = { open = true }, enabled = enabled) { Text(formatInterval(value)) }
            DropdownMenu(open, { open = false }) {
                intervalOptions.forEach {
                    DropdownMenuItem(text = { Text(formatInterval(it)) }, onClick = { onChange(it); open = false })
                }
            }
        }
    }
}

@Composable
private fun StatsSection(model: AppModel) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(model.autoRunning) {
        while (model.autoRunning) {
            now = System.currentTimeMillis()
            kotlinx.coroutines.delay(1000)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionTitle("Cykl")
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth()) {
                    StatTile("${model.captured}", "Zrobione", Modifier.weight(1f))
                    StatTile("${model.uploaded}", "Wysłane", Modifier.weight(1f))
                    StatTile("${model.pending}", "W kolejce", Modifier.weight(1f))
                    StatTile("${model.failed}", "Błędy", Modifier.weight(1f),
                        tint = if (model.failed > 0) Red else MaterialTheme.colorScheme.onSurface)
                }
                model.autoStart?.let { start ->
                    Row(Modifier.fillMaxWidth()) {
                        Text("Czas działania", Modifier.weight(1f))
                        val end = model.autoEnd ?: now
                        Text(formatDuration((end - start) / 1000.0), fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }
}

@Composable
private fun StatTile(value: String, label: String, modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.onSurface) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, color = tint)
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ItemRow(item: Item, sending: Boolean, onOpen: () -> Unit, onShare: () -> Unit, onUpload: () -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors()) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(56.dp).clickable(onClick = onOpen).clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center,
            ) {
                val t = item.thumb
                if (t != null) Image(t.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else Icon(if (item.isVideo) Icons.Filled.Videocam else Icons.Filled.Image, null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Column(Modifier.weight(1f).clickable(onClick = onOpen)) {
                Text(item.file.name, fontSize = 13.sp)
                Text(if (sending) "Wysyłanie…" else "Otwórz", fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onShare) { Icon(Icons.Filled.Share, "Udostępnij") }
            if (item.uploaded) Icon(Icons.Filled.CloudDone, "Wysłano", tint = Green)
            else IconButton(onClick = onUpload, enabled = !sending) {
                Icon(Icons.Filled.CloudUpload, "Wyślij na Dysk")
            }
        }
    }
}

private fun openMedia(context: Context, item: Item, share: Boolean) {
    try {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", item.file)
        val mime = if (item.isVideo) "video/mp4" else "image/jpeg"
        val intent = if (share) Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
        } else Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(if (share) Intent.createChooser(intent, "Udostępnij nagranie") else intent)
    } catch (e: Exception) {
        Toast.makeText(context, "Nie można otworzyć pliku. Zainstaluj odtwarzacz lub sprawdź, czy plik istnieje.", Toast.LENGTH_LONG).show()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSheet(model: AppModel, prefs: Prefs, activity: android.app.Activity, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val locationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        model.updateGeotagPhotos(model.photoLocation.hasPermission)
        if (!model.photoLocation.hasPermission) {
            Toast.makeText(activity, "Brak zgody na lokalizację. Zdjęcia i filmy będą bez GPS; zgodę możesz zmienić w ustawieniach Androida.",
                Toast.LENGTH_LONG).show()
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDone,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Ustawienia", fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = onDone) { Text("Gotowe") }
            }

            SectionTitle("Kamera ESP32-CAM")
            val setupEnabled = !model.busy && !model.autoRunning
            UsbSetupSection(enabled = setupEnabled) { camera ->
                prefs.host = camera.host
                prefs.cameraId = camera.deviceId
                prefs.save()
            }
            HorizontalDivider()
            CameraDiscoverySection(enabled = setupEnabled) { camera ->
                prefs.host = camera.host
                prefs.cameraId = camera.deviceId
                prefs.save()
            }
            OutlinedTextField(
                prefs.host, { prefs.host = it; prefs.cameraId = "" },
                label = { Text("Adres IP, np. 192.168.1.50") },
                singleLine = true,
                enabled = setupEnabled,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            Text("Telefon i kamera muszą mieć łączność w tej samej sieci WiFi. Konfiguracja USB i wyszukiwanie wymagają firmware ESPCamDrive; ręczne IP działa także z CameraWebServer.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

            HorizontalDivider()
            SectionTitle("Lokalizacja zdjęć i filmów")
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Zapisuj GPS telefonu w zdjęciach i filmach", Modifier.weight(1f))
                Switch(model.geotagPhotos, { enabled ->
                    if (enabled && !model.photoLocation.hasPermission) {
                        locationPermission.launch(arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                        ))
                    } else model.updateGeotagPhotos(enabled)
                }, enabled = !model.busy && !model.autoRunning)
            }
            Text("Wybierz dokładną lokalizację. Telefon powinien być blisko kamery. Zdjęcia zapisują GPS w EXIF, a wszystkie fragmenty filmu — tę samą pozycję z chwili naciśnięcia Nagrywaj. Pozycja starsza niż 30 s jest pomijana; brak GPS nie blokuje zapisu. Współrzędne zostają również w pliku wysłanym na Dysk lub udostępnionym.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (model.geotagPhotos) Text(model.photoLocation.status, fontSize = 12.sp)

            HorizontalDivider()
            SectionTitle("Dysk Google")
            if (model.auth.isSignedIn) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, null, tint = Green)
                    Spacer(Modifier.width(8.dp))
                    Text("Zalogowano", color = Green, modifier = Modifier.weight(1f))
                    TextButton(onClick = { model.auth.signOut() }) { Text("Wyloguj") }
                }
            } else {
                TextButton(onClick = { scope.launch { model.signIn(activity) } }) {
                    Icon(Icons.Filled.AccountCircle, null); Spacer(Modifier.width(8.dp)); Text("Zaloguj się do Google")
                }
            }
            OutlinedTextField(
                prefs.folder, { prefs.folder = it },
                label = { Text("Folder na Dysku") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text("Aplikacja widzi tylko foldery i pliki, które sama utworzyła. Jeśli folder o tej nazwie nie istnieje, zostanie założony.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

            if (model.status.isNotEmpty()) {
                HorizontalDivider()
                SectionTitle("Status")
                Text(model.status, fontSize = 13.sp,
                    color = if (model.statusIsError) Red else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
