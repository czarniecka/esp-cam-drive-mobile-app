package com.ola.espcamdrive

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.UUID

internal const val SETUP_PREFIX = "ESPCAM "

/** Bounded line framing: tolerates boot logs, fragmented USB reads and a damaged line. */
internal class SetupLines(private val maxBytes: Int = 8192) {
    private val bytes = ByteArrayOutputStream()
    private var discard = false

    fun feed(chunk: ByteArray, count: Int = chunk.size): List<JSONObject> {
        val replies = mutableListOf<JSONObject>()
        for (index in 0 until count) {
            val value = chunk[index].toInt() and 0xff
            if (value == 10) {
                if (!discard) {
                    val line = bytes.toString(Charsets.UTF_8.name()).trimEnd('\r')
                    if (line.startsWith(SETUP_PREFIX)) {
                        val json = runCatching { JSONObject(line.removePrefix(SETUP_PREFIX)) }.getOrNull()
                        if (json?.optInt("v") == 1 && json.optString("id").isNotEmpty()) replies += json
                    }
                }
                bytes.reset()
                discard = false
            } else if (!discard) {
                if (bytes.size() >= maxBytes) { discard = true; bytes.reset() }
                else bytes.write(value)
            }
        }
        return replies
    }
}

internal fun setupRequest(op: String): JSONObject = JSONObject()
    .put("v", 1).put("id", UUID.randomUUID().toString()).put("op", op)

internal fun credentialError(ssid: String, password: String, open: Boolean): String? {
    if (ssid.toByteArray(Charsets.UTF_8).size !in 1..32 || '\u0000' in ssid) {
        return "Nazwa sieci musi mieć od 1 do 32 bajtów"
    }
    if (open) return if (password.isEmpty()) null else "Sieć otwarta nie używa hasła"
    val length = password.toByteArray(Charsets.UTF_8).size
    if ('\u0000' in password || (length !in 8..63 &&
            !(length == 64 && password.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }))) {
        return "Hasło WPA musi mieć 8–63 bajty lub być 64-cyfrowym kluczem szesnastkowym"
    }
    return null
}

data class CameraConnection(val host: String, val deviceId: String, val cameraReady: Boolean = true)
data class CameraNetwork(val ssid: String, val rssi: Int, val secure: Boolean)

internal fun connectionFromStatus(json: JSONObject): CameraConnection {
    val host = json.optString("ip")
    val parts = host.split('.')
    if (parts.size != 4 || parts.any { it.toIntOrNull() !in 0..255 } || host == "0.0.0.0") {
        throw AppError("Kamera nie zwróciła poprawnego adresu IP")
    }
    val id = json.optString("device_id")
    if (!id.matches(Regex("[0-9a-f]{12}"))) throw AppError("Nieprawidłowy identyfikator kamery")
    return CameraConnection(host, id, json.optBoolean("camera_ready") && json.optBoolean("server_ready"))
}
