package io.github.pasnya.anarise

import io.github.pasnya.anarise.data.HistoryCleanup
import io.github.vyomtunnel.sdk.models.TrafficProbeStatus.*
import org.junit.Assert.*
import org.junit.Test

class HistoryCleanupTest {
    private val cleanup = HistoryCleanup()
    private val first = "vless://one@example.org:443#A"
    private val alias = first.substringBefore('#') + "#B"
    private val other = "vless://two@example.org:443#B"
    private val history = listOf(first, alias, other)

    @Test fun duplicatesKeepCredentialsAndProtectedServers() {
        assertEquals(listOf(alias), cleanup.candidates(history, "", emptyList(), true))
        assertEquals(listOf(first), cleanup.candidates(history, alias, emptyList(), true))
        assertTrue(cleanup.candidates(history, alias, listOf(first), true).isEmpty())
    }

    @Test fun onlyRecentRepeatedNetworkFailuresCount() {
        val now = 1_000_000L
        fun failed(at: Long) = cleanup.candidates(history, "", emptyList(), false, at)
        cleanup.checked(first, ENGINE_START_FAILED, now)
        cleanup.checked(first, TIMEOUT, now)
        assertTrue(failed(now).isEmpty())
        cleanup.checked(first, NETWORK_ERROR, now + 1)
        assertEquals(listOf(first), failed(now + 1))
        assertTrue(failed(now + 900_000).isEmpty())
        assertTrue(cleanup.candidates(history, first, emptyList(), false, now + 1).isEmpty())
        assertTrue(cleanup.candidates(history, "", listOf(first), false, now + 1).isEmpty())
        cleanup.checked(first, LIMITED, now + 2)
        assertTrue(failed(now + 2).isEmpty())
    }

    @Test fun hintsUseSelectedLanguage() {
        try {
            english.value = true
            assertTrue(probeHint("Таймаут проверки").contains("Retry"))
            english.value = false
            assertTrue(probeHint("Таймаут проверки").contains("Повторите"))
        } finally { english.value = false }
    }
}
