package com.ola.espcamdrive

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

/** USB is used only to provision Wi-Fi. Video continues to use the existing HTTP client. */
class UsbCameraSetup(context: Context) {
    private val app = context.applicationContext
    private val manager = app.getSystemService(Context.USB_SERVICE) as UsbManager

    fun devices(): List<UsbSerialDriver> = UsbSerialProber.getDefaultProber().findAllDrivers(manager)

    private suspend fun permission(device: UsbDevice) {
        if (manager.hasPermission(device)) return
        val action = "${app.packageName}.USB_PERMISSION.${UUID.randomUUID()}"
        val answer = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == action) answer.complete(manager.hasPermission(device))
            }
        }
        ContextCompat.registerReceiver(app, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        val callback = PendingIntent.getBroadcast(app, 0, Intent(action).setPackage(app.packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        try {
            manager.requestPermission(device, callback)
            if (withTimeoutOrNull(60_000) { answer.await() } != true) {
                throw AppError("Nie udzielono dostępu do urządzenia USB. Wykryj płytkę ponownie i zaakceptuj komunikat Androida")
            }
        } finally {
            app.unregisterReceiver(receiver)
            callback.cancel()
        }
    }

    private suspend fun <T> session(driver: UsbSerialDriver, action: suspend (SerialSession) -> T): T {
        permission(driver.device)
        return withContext(Dispatchers.IO) {
            val connection = manager.openDevice(driver.device) ?: throw AppError("Nie można otworzyć USB. Podłącz płytkę ponownie")
            val port = driver.ports.firstOrNull() ?: run {
                connection.close()
                throw AppError("Urządzenie nie ma portu szeregowego")
            }
            try {
                port.open(connection)
                port.setParameters(115200, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
                // Do not put the ESP32-CAM-MB into its bootloader while opening the port.
                port.setDTR(false)
                port.setRTS(false)
                val serial = SerialSession(port)
                serial.exchange(setupRequest("hello"), timeoutMs = 12_000, resend = true)
                action(serial)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                throw AppError("Błąd USB. Sprawdź kabel, zasilanie i czy płytka nadal jest podłączona")
            } finally {
                runCatching { port.close() }
                connection.close()
            }
        }
    }

    suspend fun scan(driver: UsbSerialDriver): List<CameraNetwork> = session(driver) { serial ->
        val reply = serial.exchange(setupRequest("scan"), 15_000)
        val array = reply.optJSONArray("networks") ?: throw AppError("Kamera nie zwróciła listy sieci")
        (0 until array.length()).map { index ->
            val network = array.getJSONObject(index)
            CameraNetwork(network.getString("ssid"), network.getInt("rssi"), network.getBoolean("secure"))
        }.distinctBy { it.ssid }.sortedByDescending { it.rssi }
    }

    suspend fun currentConnection(driver: UsbSerialDriver): CameraConnection = session(driver) { serial ->
        val reply = serial.exchange(setupRequest("status"))
        if (reply.optString("state") != "connected") throw AppError("Kamera nie jest jeszcze połączona z Wi-Fi")
        connectionFromStatus(reply)
    }

    suspend fun configure(driver: UsbSerialDriver, ssid: String, password: String, open: Boolean): CameraConnection {
        credentialError(ssid, password, open)?.let { throw AppError(it) }
        return session(driver) { serial ->
            val request = setupRequest("wifi_config").put("ssid", ssid).put("password", password).put("open", open)
            val id = request.getString("id")
            serial.exchange(request)
            val deadline = SystemClock.elapsedRealtime() + 40_000
            while (SystemClock.elapsedRealtime() < deadline) {
                currentCoroutineContext().ensureActive()
                val reply = serial.exchange(setupRequest("status"))
                if (reply.optString("config_id") == id) {
                    when (reply.optString("config_state")) {
                        "connected" -> return@session connectionFromStatus(reply)
                        "failed" -> throw AppError(reply.optString("message", "Nie udało się połączyć z Wi-Fi"))
                    }
                }
                delay(500)
            }
            throw AppError("Minął czas konfiguracji. Odczytaj adres kamery po USB lub ponów próbę")
        }
    }

    private class SerialSession(private val port: UsbSerialPort) {
        private val lines = SetupLines()

        suspend fun exchange(request: JSONObject, timeoutMs: Long = 5000, resend: Boolean = false): JSONObject {
            val id = request.getString("id")
            val payload = (request.toString() + "\n").toByteArray(Charsets.UTF_8)
            val buffer = ByteArray(1024)
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            var nextSend = 0L
            while (SystemClock.elapsedRealtime() < deadline) {
                currentCoroutineContext().ensureActive()
                val now = SystemClock.elapsedRealtime()
                if (nextSend == 0L || (resend && now >= nextSend)) {
                    port.write(payload, 2000)
                    nextSend = now + 1000
                }
                val count = port.read(buffer, 300)
                for (reply in lines.feed(buffer, count)) {
                    if (reply.optString("id") != id) continue
                    if (reply.optString("type") == "error") {
                        throw AppError(reply.optString("message", "Kamera odrzuciła polecenie"))
                    }
                    return reply
                }
            }
            throw AppError("Brak odpowiedzi kamery. Wgraj firmware ESPCamDrive i upewnij się, że płytka nie jest w trybie BOOT")
        }
    }
}
