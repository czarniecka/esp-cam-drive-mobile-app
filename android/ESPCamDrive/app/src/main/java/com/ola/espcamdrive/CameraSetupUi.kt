package com.ola.espcamdrive

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hoho.android.usbserial.driver.UsbSerialDriver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun UsbSetupSection(enabled: Boolean, onConfigured: (CameraConnection) -> Unit) {
    val context = LocalContext.current
    val usb = remember { UsbCameraSetup(context) }
    val scope = rememberCoroutineScope()
    var devices by remember { mutableStateOf<List<UsbSerialDriver>>(emptyList()) }
    var selected by remember { mutableStateOf<UsbSerialDriver?>(null) }
    var networks by remember { mutableStateOf<List<CameraNetwork>>(emptyList()) }
    var ssid by remember { mutableStateOf("") }
    // Credentials deliberately stay in memory only; closing this sheet forgets the password.
    var password by remember { mutableStateOf("") }
    var open by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }

    fun refresh() {
        devices = usb.devices()
        selected = devices.firstOrNull { it.device.deviceId == selected?.device?.deviceId }
            ?: devices.singleOrNull()
        status = if (devices.isEmpty()) "Nie wykryto płytki. Podłącz ESP32-CAM-MB kablem danych przez USB OTG." else "Wykryto urządzenia USB: ${devices.size}"
        error = false
    }

    fun runOperation(message: String, operation: suspend () -> Unit) {
        if (busy || !enabled) return
        busy = true
        status = message
        error = false
        scope.launch {
            try {
                operation()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = e.pl
                error = true
            } finally {
                busy = false
            }
        }
    }

    fun accept(camera: CameraConnection) {
        onConfigured(camera)
        password = ""
        status = if (camera.cameraReady) "Połączono z Wi-Fi. Adres kamery zapisany: ${camera.host}" else
            "Wi-Fi działa (${camera.host}), ale kamera lub serwer nie wystartowały. Sprawdź taśmę kamery i zasilanie."
        error = !camera.cameraReady
    }

    LaunchedEffect(Unit) { refresh() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Konfiguracja kamery po USB", style = MaterialTheme.typography.titleMedium)
        Text("Wgraj raz firmware ESPCamDrive na ESP32-CAM. Potem podłącz podstawkę MB do telefonu przez USB OTG. Przy konfiguracji używaj Wi-Fi 2,4 GHz.", fontSize = 12.sp)
        OutlinedButton(onClick = { refresh() }, enabled = enabled && !busy) { Text("Wykryj płytkę USB") }
        if (devices.size > 1) {
            devices.forEach { driver ->
                TextButton(onClick = { selected = driver }, enabled = enabled && !busy) {
                    Text("${if (driver == selected) "✓ " else ""}${driver.device.productName ?: "USB Serial"} (${driver.device.deviceName})")
                }
            }
        }
        val driver = selected
        if (driver != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    runOperation("Wyszukuję sieci przez kamerę…") {
                        networks = usb.scan(driver)
                        status = if (networks.isEmpty()) "Nie znaleziono sieci 2,4 GHz. Możesz wpisać nazwę ręcznie." else "Wybierz sieć poniżej"
                    }
                }, enabled = enabled && !busy) { Text("Sieci Wi-Fi") }
                OutlinedButton(onClick = {
                    runOperation("Odczytuję połączenie kamery…") { accept(usb.currentConnection(driver)) }
                }, enabled = enabled && !busy) { Text("Odczytaj adres") }
            }
            if (networks.isNotEmpty()) {
                Column(Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState())) {
                    networks.forEach { network ->
                        TextButton(onClick = {
                            ssid = network.ssid
                            open = !network.secure
                            password = ""
                        }, enabled = enabled && !busy) {
                            Text("${network.ssid} · ${network.rssi} dBm${if (network.secure) "" else " · otwarta"}")
                        }
                    }
                }
            }
            OutlinedTextField(ssid, { ssid = it }, label = { Text("Nazwa sieci Wi-Fi") },
                singleLine = true, enabled = enabled && !busy, modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(open, { open = it; password = "" }, enabled = enabled && !busy)
                Text("Sieć otwarta (bez hasła)")
            }
            if (!open) {
                OutlinedTextField(password, { password = it }, label = { Text("Hasło Wi-Fi") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    enabled = enabled && !busy, modifier = Modifier.fillMaxWidth())
            }
            Button(onClick = {
                runOperation("Łączę kamerę z Wi-Fi… Może to potrwać około 30 sekund.") {
                    accept(usb.configure(driver, ssid, password, open))
                }
            }, enabled = enabled && !busy && credentialError(ssid, password, open) == null,
                modifier = Modifier.fillMaxWidth()) { Text("Połącz kamerę z Wi-Fi") }
        }
        if (busy) CircularProgressIndicator()
        if (status.isNotEmpty()) Text(status, fontSize = 12.sp,
            color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Po konfiguracji możesz odłączyć kabel. Do nagrywania telefon i kamera muszą mieć łączność w tej samej sieci Wi-Fi.", fontSize = 12.sp)
    }
}

@Composable
fun CameraDiscoverySection(enabled: Boolean, onSelected: (CameraConnection) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var cameras by remember { mutableStateOf<List<CameraConnection>>(emptyList()) }
    var status by remember { mutableStateOf("") }
    OutlinedButton(onClick = {
        busy = true
        status = "Szukam kamer w Wi-Fi…"
        scope.launch {
            try {
                cameras = CameraDiscovery(context).find()
                status = if (cameras.isEmpty()) "Nie znaleziono kamer. Sprawdź sieć Wi-Fi albo odczytaj adres po USB." else "Wybierz kamerę"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = e.pl
            } finally {
                busy = false
            }
        }
    }, enabled = enabled && !busy) { Text(if (busy) "Wyszukiwanie…" else "Znajdź kamery w Wi-Fi") }
    cameras.forEach { camera ->
        TextButton(onClick = { onSelected(camera); status = "Adres kamery zapisany" }, enabled = enabled) {
            Text("${camera.deviceId} · ${camera.host}")
        }
    }
    if (status.isNotEmpty()) Text(status, fontSize = 12.sp)
}
