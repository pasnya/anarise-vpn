package io.github.pasnya.anarise.data

import io.github.pasnya.anarise.tr

import io.github.vyomtunnel.sdk.utils.GeoRouting
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

data class SettingsProfile(
    val theme: String,
    val killSwitch: Boolean,
    val autostart: Boolean,
    val autoreconnect: Boolean,
    val geoRoutingRules: String,
    val excludedApps: Set<String>?
) {
    init {
        require(theme in themes && geoRoutingRules.length <= 16384)
        require(excludedApps == null || (excludedApps.size <= 4096 && excludedApps.all {
            it.length in 1..255 && packagePattern.matches(it)
        }))
        GeoRouting.parse(geoRoutingRules)
    }

    fun encode(): String = JSONObject().apply {
        put("format", "anarise-settings")
        put("version", 1)
        put("theme", theme)
        put("killSwitch", killSwitch)
        put("autostart", autostart)
        put("autoreconnect", autoreconnect)
        put("geoRoutingRules", GeoRouting.parse(geoRoutingRules).joinToString("\n"))
        excludedApps?.let { put("excludedApps", JSONArray(it.sorted())) }
    }.toString(2)

    companion object {
        const val MAX_BYTES = 262144
        val themes get() = linkedMapOf("light" to tr("Светлая", "Light"), "dark" to tr("Тёмная", "Dark"), "system" to tr("Как в системе", "System default"))
        private val packagePattern = Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*")

        fun decode(text: String): SettingsProfile {
            val reader = JSONTokener(text.removePrefix("\uFEFF"))
            val data = reader.nextValue() as JSONObject
            require(reader.nextClean() == 0.toChar())
            require(data.get("format") == "anarise-settings" && data.get("version") == 1)
            val apps = if (data.has("excludedApps")) {
                val array = data.getJSONArray("excludedApps")
                require(array.length() <= 4096)
                List(array.length()) { array.get(it) as String }.toSet()
            } else null
            return SettingsProfile(data.get("theme") as String, data.get("killSwitch") as Boolean,
                data.get("autostart") as Boolean, data.get("autoreconnect") as Boolean,
                data.get("geoRoutingRules") as String, apps)
        }
    }
}
