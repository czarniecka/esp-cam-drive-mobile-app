package com.ola.espcamdrive

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SetupProtocolTest {
    private fun reply(id: String = "request", version: Int = 1) =
        "ESPCAM {\"v\":$version,\"id\":\"$id\",\"type\":\"status\"}\r\n".toByteArray()

    @Test fun bootNoiseAndMultipleRepliesInOneRead() {
        val parser = SetupLines()
        val bytes = "ets Jun 8 2016\r\n{\"v\":1,\"id\":\"noise\"}\n".toByteArray() + reply("a") + reply("b")
        assertEquals(listOf("a", "b"), parser.feed(bytes).map { it.getString("id") })
    }

    @Test fun arbitrarilySplitUtf8Response() {
        val parser = SetupLines()
        val bytes = "ESPCAM {\"v\":1,\"id\":\"a\",\"ssid\":\"zażółć\"}\n".toByteArray()
        val responses = bytes.flatMap { parser.feed(byteArrayOf(it)) }
        assertEquals("zażółć", responses.single().getString("ssid"))
    }

    @Test fun ignoresUnsupportedVersionAndDamagedJson() {
        val parser = SetupLines()
        assertTrue(parser.feed(reply(version = 2) + "ESPCAM {invalid}\n".toByteArray()).isEmpty())
        assertEquals("ok", parser.feed(reply("ok")).single().getString("id"))
    }

    @Test fun oversizedLineDoesNotSwallowNextResponse() {
        val parser = SetupLines(100)
        assertTrue(parser.feed(ByteArray(1000) { 65 }).isEmpty())
        assertEquals("ok", parser.feed("\n".toByteArray() + reply("ok")).single().getString("id"))
    }

    @Test fun checksUtf8ByteLimitsNotCharacterCounts() {
        assertNull(credentialError("ą".repeat(16), "12345678", false))
        assertNotNull(credentialError("ą".repeat(17), "12345678", false))
        assertNotNull(credentialError("wifi", "ą".repeat(32), false))
    }

    @Test fun openNetworksRequireExplicitChoice() {
        assertNotNull(credentialError("wifi", "", false))
        assertNull(credentialError("wifi", "", true))
        assertNotNull(credentialError("wifi", "password", true))
    }

    @Test fun rejectsNullsAndAcceptsValidRawPsk() {
        assertNotNull(credentialError("wifi\u0000other", "12345678", false))
        assertNotNull(credentialError("wifi", "12345678\u0000", false))
        assertNull(credentialError("wifi", "aF01".repeat(16), false))
        assertNotNull(credentialError("wifi", "z".repeat(64), false))
    }

    @Test fun requestsHaveIndependentIdsAndEscapeCredentials() {
        val first = setupRequest("wifi_config").put("ssid", "sieć \"dom\"").put("password", "hasło\\123")
        val second = setupRequest("status")
        assertNotEquals(first.getString("id"), second.getString("id"))
        val decoded = JSONObject(first.toString())
        assertEquals("sieć \"dom\"", decoded.getString("ssid"))
        assertEquals("hasło\\123", decoded.getString("password"))
        assertFalse(first.toString().contains('\n'))
    }

    @Test fun acceptsOnlyUsableDeviceAddress() {
        val json = JSONObject().put("ip", "192.168.1.42").put("device_id", "112233aabbcc")
            .put("camera_ready", true).put("server_ready", true)
        assertEquals(CameraConnection("192.168.1.42", "112233aabbcc"), connectionFromStatus(json))
        assertFalse(connectionFromStatus(json.put("camera_ready", false)).cameraReady)
    }

    @Test(expected = AppError::class) fun rejectsMissingIp() {
        connectionFromStatus(JSONObject().put("ip", "0.0.0.0").put("device_id", "112233aabbcc"))
    }

    @Test(expected = AppError::class) fun rejectsInvalidOctets() {
        connectionFromStatus(JSONObject().put("ip", "192.168.1.999").put("device_id", "112233aabbcc"))
    }
}
