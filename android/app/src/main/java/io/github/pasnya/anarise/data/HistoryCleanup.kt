package io.github.pasnya.anarise.data

import io.github.vyomtunnel.sdk.models.TrafficProbeStatus

class HistoryCleanup {
    private val failures = mutableMapOf<String, Pair<Long, Long>>()

    fun checked(link: String, status: TrafficProbeStatus, now: Long = System.currentTimeMillis()) {
        if (status == TrafficProbeStatus.TIMEOUT || status == TrafficProbeStatus.NETWORK_ERROR)
            failures[link] = now to (failures[link]?.first ?: 0L)
        else failures.remove(link)
    }

    fun candidates(history: List<String>, selected: String, favorites: Collection<String>,
                   duplicates: Boolean, now: Long = System.currentTimeMillis()): List<String> {
        val protected = (favorites + selected).intersect(history.toSet())
        val seen = protected.map { it.substringBefore('#') }.toMutableSet()
        return history.filter { link ->
            link !in protected && if (duplicates) !seen.add(link.substringBefore('#'))
            else failures[link]?.second?.let { it > 0 && it > now - 900_000L } == true
        }
    }
}
