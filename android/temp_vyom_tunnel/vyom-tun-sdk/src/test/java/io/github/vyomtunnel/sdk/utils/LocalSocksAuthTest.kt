package io.github.vyomtunnel.sdk.utils

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalSocksAuthTest {

    @Test
    fun generateProducesRandomAlphanumericCredentials() {
        val first = LocalSocksAuth.generate()
        val second = LocalSocksAuth.generate()
        assertEquals(16, first.username.length)
        assertEquals(32, first.password.length)
        assertNotEquals(first.username, second.username)
        assertNotEquals(first.password, second.password)
        assertTrue(first.username.all { it.isLetterOrDigit() })
        assertTrue(first.password.all { it.isLetterOrDigit() })
    }

    @Test
    fun applyToXrayConfigInjectsPasswordAuthOnSocksInbound() {
        val creds = LocalSocksAuth.Credentials("user1234567890ab", "pass1234567890abcdef1234567890ab")
        val raw = JSONObject()
            .put(
                "inbounds",
                JSONArray().put(
                    JSONObject()
                        .put("listen", "127.0.0.1")
                        .put("port", 20808)
                        .put("protocol", "socks")
                        .put("settings", JSONObject().put("udp", true))
                )
            )
            .toString()

        val updated = JSONObject(LocalSocksAuth.applyToXrayConfig(raw, creds))
        val settings = updated.getJSONArray("inbounds").getJSONObject(0).getJSONObject("settings")
        assertTrue(settings.getBoolean("udp"))
        assertEquals("password", settings.getString("auth"))
        val account = settings.getJSONArray("accounts").getJSONObject(0)
        assertEquals(creds.username, account.getString("user"))
        assertEquals(creds.password, account.getString("pass"))
    }

    @Test
    fun tunYamlIncludesCredentials() {
        val creds = LocalSocksAuth.Credentials("uTest1234", "pTest5678")
        val yaml = LocalSocksAuth.tunYaml(creds)
        assertTrue(yaml.contains("address: 127.0.0.1"))
        assertTrue(yaml.contains("port: 20808"))
        assertTrue(yaml.contains("username: uTest1234"))
        assertTrue(yaml.contains("password: pTest5678"))
        assertTrue(yaml.contains("udp: udp"))
    }

    @Test
    fun hysteriaConfigIncludesSocksAuthWhenProvided() {
        val yaml = HysteriaEngine.buildConfig(
            server = "example.com:443",
            auth = "server-secret",
            sni = "example.com",
            insecure = false,
            obfsType = "",
            obfsPassword = "",
            socksUsername = "uHy",
            socksPassword = "pHy"
        )
        assertTrue(yaml.contains("listen: 127.0.0.1:20808"))
        assertTrue(yaml.contains("username: \"uHy\""))
        assertTrue(yaml.contains("password: \"pHy\""))
    }

    @Test
    fun mieruConfigIncludesSocksAuthWhenProvided() {
        val json = JSONObject(
            MieruEngine.buildConfig(
                server = "1.2.3.4:443",
                username = "server-user",
                password = "server-pass",
                multiplexing = "MULTIPLEXING_LOW",
                transport = "TCP",
                socksUsername = "uMieru",
                socksPassword = "pMieru"
            )
        )
        val authArr = json.getJSONArray("socks5Authentication")
        assertEquals(1, authArr.length())
        assertEquals("uMieru", authArr.getJSONObject(0).getString("user"))
        assertEquals("pMieru", authArr.getJSONObject(0).getString("password"))
    }
}
