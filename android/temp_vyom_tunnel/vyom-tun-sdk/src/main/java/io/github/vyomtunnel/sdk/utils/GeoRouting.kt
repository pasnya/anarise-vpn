package io.github.vyomtunnel.sdk.utils

import org.json.JSONArray
import org.json.JSONObject

/**
 * Geo routing rules, in the same text format the desktop clients use:
 *
 *     geosite:category-ru=direct
 *     geoip:ru=direct
 *     geosite:category-ads-all=block
 *
 * An empty list keeps the plain behaviour, where everything outside the local
 * network goes through the tunnel. Rules are matched top to bottom.
 */
object GeoRouting {

    const val MAX_RULES = 32

    private val MATCHER = Regex("^(geoip|geosite):[a-zA-Z0-9_-]{1,64}$")
    private val ACTIONS = setOf("proxy", "direct", "block")

    data class Rule(val matcher: String, val outboundTag: String) {
        override fun toString(): String = "$matcher=$outboundTag"
    }

    class InvalidRuleException(message: String) : IllegalArgumentException(message)

    /** @throws InvalidRuleException when a line is malformed, duplicated or over the limit. */
    fun parse(text: String?): List<Rule> {
        val rules = mutableListOf<Rule>()
        if (text.isNullOrBlank()) return rules

        for (rawLine in text.replace("\r", "").split("\n")) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue

            val parts = line.split("=", limit = 2).map { it.trim() }
            if (parts.size != 2 || !MATCHER.matches(parts[0]))
                throw InvalidRuleException("Некорректное geo-правило: «$line». Формат: geosite:category-ru=direct")
            val matcher = parts[0].lowercase()
            val action = parts[1].lowercase()
            if (action !in ACTIONS)
                throw InvalidRuleException("Неизвестное действие «${parts[1]}». Используйте proxy, direct или block.")
            if (rules.any { it.matcher == matcher })
                throw InvalidRuleException("Правило «$matcher» указано повторно.")
            if (rules.size >= MAX_RULES)
                throw InvalidRuleException("Можно задать не более $MAX_RULES geo-правил.")
            rules.add(Rule(matcher, action))
        }
        return rules
    }

    /**
     * Splices the rules into an Xray config built by LinkParser. They go after the
     * DNS and QUIC rules, which must keep matching first, and before everything
     * else, including the catch-all rule that sends the rest through the tunnel.
     *
     * Returns the config untouched when there are no rules or it cannot be parsed.
     */
    fun applyToXrayConfig(configJson: String, rulesText: String?): String {
        val rules = try {
            parse(rulesText)
        } catch (_: InvalidRuleException) {
            // A stored list can only be invalid if it was edited outside the app.
            return configJson
        }
        if (rules.isEmpty()) return configJson

        return try {
            val config = JSONObject(configJson)
            val routing = config.optJSONObject("routing") ?: JSONObject().also { config.put("routing", it) }
            val existing = routing.optJSONArray("rules") ?: JSONArray()

            var insertAt = 0
            while (insertAt < existing.length()) {
                val rule = existing.optJSONObject(insertAt)
                val isDns = rule?.optString("port") == "53"
                val isQuic = rule?.optString("network") == "udp" && rule.optString("port") == "443"
                if (!isDns && !isQuic) break
                insertAt++
            }

            val merged = JSONArray()
            for (i in 0 until insertAt) merged.put(existing.get(i))
            for (rule in rules) merged.put(toXrayRule(rule))
            for (i in insertAt until existing.length()) merged.put(existing.get(i))
            routing.put("rules", merged)

            // Sniffing hands routing a domain name; geoip rules need the address.
            if (rules.any { it.matcher.startsWith("geoip:") }) {
                routing.put("domainStrategy", "IPOnDemand")
            }

            if (rules.any { it.outboundTag == "block" }) {
                val outbounds = config.optJSONArray("outbounds") ?: JSONArray()
                var hasBlock = false
                for (i in 0 until outbounds.length()) {
                    if (outbounds.optJSONObject(i)?.optString("tag") == "block") { hasBlock = true; break }
                }
                if (!hasBlock) outbounds.put(JSONObject().put("tag", "block").put("protocol", "blackhole"))
                config.put("outbounds", outbounds)
            }

            config.toString()
        } catch (_: Exception) {
            configJson
        }
    }

    private fun toXrayRule(rule: Rule): JSONObject {
        val matcherType = if (rule.matcher.startsWith("geoip:")) "ip" else "domain"
        return JSONObject()
            .put("type", "field")
            .put(matcherType, JSONArray().put(rule.matcher))
            .put("network", "tcp,udp")
            .put("outboundTag", rule.outboundTag)
    }
}
