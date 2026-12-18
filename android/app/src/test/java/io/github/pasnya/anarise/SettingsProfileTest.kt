package io.github.pasnya.anarise

import io.github.pasnya.anarise.data.SettingsProfile
import org.junit.Assert.*
import org.junit.Test

class SettingsProfileTest {
    private val profile = SettingsProfile("dark", true, false, true, "geoip:ru=direct", setOf("org.example.app"))

    @Test fun roundTrip() {
        assertEquals(profile, SettingsProfile.decode(profile.encode()))
        assertFalse(profile.copy(geoRoutingRules = "# private comment").encode().contains("private comment"))
    }

    @Test fun desktopProfilePreservesDeviceExclusions() {
        val desktop = """{"format":"anarise-settings","version":1,"theme":"system","killSwitch":false,
            "autostart":true,"autoreconnect":true,"geoRoutingRules":"geosite:category-ads-all=block",
            "desktop":{"mode":"tun","socksPort":20808,"httpPort":20809,"proxyAuthEnabled":true,"bypassLan":false}}"""
        val parsed = SettingsProfile.decode(desktop)
        assertNull(parsed.excludedApps)
        assertTrue(parsed.autostart)
        assertEquals("system", parsed.theme)
        assertFalse(parsed.encode().contains("socksPort"))
    }

    @Test fun rejectsInvalidProfiles() {
        for ((k,v) in listOf("version" to 99, "theme" to "blue", "killSwitch" to "false",
            "geoRoutingRules" to "bad=direct", "excludedApps" to org.json.JSONArray(listOf("bad path")))) {
            val json = org.json.JSONObject(profile.encode()).put(k,v)
            assertTrue(k, runCatching { SettingsProfile.decode(json.toString()) }.isFailure)
        }
    }
}
