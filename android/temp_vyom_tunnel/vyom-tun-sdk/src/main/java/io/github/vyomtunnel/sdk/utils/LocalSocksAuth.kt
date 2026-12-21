package io.github.vyomtunnel.sdk.utils

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.Authenticator
import java.net.PasswordAuthentication
import java.security.SecureRandom

/**
 * Generates and manages random per-session credentials for the local SOCKS5
 * bridge (127.0.0.1:20808) so other apps on the device cannot probe or abuse
 * the VPN proxy to bypass split tunneling or leak the server exit IP.
 */
object LocalSocksAuth {

    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    private const val CREDS_FILE = ".local_socks_auth"
    private const val LOCAL_SOCKS_PORT = 20808

    private val random = SecureRandom()

    @Volatile
    private var activeCredentials: Credentials? = null

    @Volatile
    private var probeCredentials: Credentials? = null

    @Volatile
    private var appFilesDir: File? = null

    @Volatile
    private var authenticatorInstalled = false

    data class Credentials(val username: String, val password: String)

    fun generate(usernameLength: Int = 16, passwordLength: Int = 32): Credentials {
        return Credentials(
            username = randomString(usernameLength),
            password = randomString(passwordLength)
        )
    }

    private fun randomString(length: Int): String {
        val sb = StringBuilder(length)
        repeat(length) {
            sb.append(ALPHABET[random.nextInt(ALPHABET.length)])
        }
        return sb.toString()
    }

    fun applyToXrayConfig(configJson: String, credentials: Credentials): String {
        val obj = JSONObject(configJson)
        val inbounds = obj.optJSONArray("inbounds") ?: return configJson
        for (i in 0 until inbounds.length()) {
            val inbound = inbounds.optJSONObject(i) ?: continue
            if (inbound.optString("protocol") != "socks") continue
            val settings = inbound.optJSONObject("settings") ?: JSONObject().also {
                inbound.put("settings", it)
            }
            settings.put("auth", "password")
            settings.put(
                "accounts",
                JSONArray().put(
                    JSONObject()
                        .put("user", credentials.username)
                        .put("pass", credentials.password)
                )
            )
        }
        return obj.toString()
    }

    fun tunYaml(
        credentials: Credentials,
        mtu: Int = 1350,
        ipv4: String = "26.26.26.1",
        address: String = "127.0.0.1",
        port: Int = LOCAL_SOCKS_PORT
    ): String {
        return """
        tunnel:
          mtu: $mtu
          ipv4: $ipv4
        socks5:
          address: $address
          port: $port
          username: ${credentials.username}
          password: ${credentials.password}
          udp: udp
        """.trimIndent()
    }

    fun save(context: Context, credentials: Credentials) {
        activeCredentials = credentials
        appFilesDir = context.filesDir
        ensureAuthenticator()
        try {
            val target = File(context.filesDir, CREDS_FILE)
            val tmp = File(context.filesDir, "$CREDS_FILE.tmp")
            tmp.writeText("${credentials.username}\n${credentials.password}")
            tmp.setReadable(false, false)
            tmp.setReadable(true, true)
            tmp.setWritable(false, false)
            tmp.setWritable(true, true)
            if (!tmp.renameTo(target)) {
                target.writeText("${credentials.username}\n${credentials.password}")
                target.setReadable(false, false)
                target.setReadable(true, true)
                target.setWritable(false, false)
                target.setWritable(true, true)
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }

    fun load(context: Context? = null): Credentials? {
        probeCredentials?.let { return it }
        activeCredentials?.let { return it }
        val dir = context?.filesDir ?: appFilesDir ?: return null
        if (context != null) appFilesDir = dir
        return try {
            val file = File(dir, CREDS_FILE)
            if (!file.exists()) return null
            val lines = file.readLines()
            if (lines.size >= 2 && lines[0].isNotBlank() && lines[1].isNotBlank()) {
                Credentials(lines[0].trim(), lines[1].trim())
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun clear(context: Context) {
        activeCredentials = null
        try {
            File(context.filesDir, CREDS_FILE).delete()
        } catch (_: Exception) {
        }
    }

    fun setProbeCredentials(credentials: Credentials?) {
        probeCredentials = credentials
        if (credentials != null) ensureAuthenticator()
    }

    fun ensureAuthenticator(context: Context? = null) {
        if (context != null) appFilesDir = context.filesDir
        if (authenticatorInstalled) return
        synchronized(this) {
            if (authenticatorInstalled) return
            Authenticator.setDefault(object : Authenticator() {
                override fun getPasswordAuthentication(): PasswordAuthentication? {
                    val isLoopback = requestingSite?.isLoopbackAddress == true ||
                        requestingHost.equals("127.0.0.1", ignoreCase = true) ||
                        requestingHost.equals("localhost", ignoreCase = true)
                    val isSocks = requestingProtocol?.startsWith("SOCKS", ignoreCase = true) == true
                    if (!isLoopback || requestingPort != LOCAL_SOCKS_PORT || !isSocks) {
                        return null
                    }
                    val creds = load() ?: return null
                    return PasswordAuthentication(creds.username, creds.password.toCharArray())
                }
            })
            authenticatorInstalled = true
        }
    }
}
