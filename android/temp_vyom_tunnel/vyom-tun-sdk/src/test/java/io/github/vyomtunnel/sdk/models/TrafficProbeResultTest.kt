package io.github.vyomtunnel.sdk.models

import org.junit.Assert.*
import org.junit.Test

class TrafficProbeResultTest {
    @Test fun downloadChecksSizeAndConvertsToMegabits() {
        assertEquals(8.0, TrafficProbeResult.downloadResult(2_000_000, 2_000_000_000L).mbps!!, 0.001)
        assertNull(TrafficProbeResult.downloadResult(10, 1000).mbps)
    }

    @Test fun ratingSeparatesUnknownFromFailedAndRoundsToPercent() {
        val empty = io.github.vyomtunnel.sdk.ConnectionQuality.Sample()
        assertEquals(-1, empty.percent)
        assertEquals(0, empty.add(false).percent)
        val measured = empty.add(true).add(false).add(true)
        assertEquals(3L, measured.checks)
        assertEquals(67, measured.percent)
    }

    @Test fun qualityPenaltyDecaysAndChangesRanking() {
        val bad = io.github.vyomtunnel.sdk.ConnectionQuality.Sample().add(false)
        assertEquals(1L, bad.failure)
        assertEquals(250, bad.penalty)
        assertTrue(bad.add(true).penalty < bad.penalty)
        val candidates = listOf(
            "unstable" to TrafficProbeResult(TrafficProbeStatus.VERIFIED, 20),
            "stable" to TrafficProbeResult(TrafficProbeStatus.VERIFIED, 100)
        )
        assertEquals("stable", TrafficProbeResult.rankUsable(candidates, mapOf("unstable" to bad.penalty)).first())
    }

    @Test fun ranksVerifiedBeforeLimitedAndExcludesFailures() {
        val ranked = TrafficProbeResult.rankUsable(listOf(
            "limited" to TrafficProbeResult(TrafficProbeStatus.LIMITED, 1),
            "unreachable" to TrafficProbeResult(TrafficProbeStatus.TIMEOUT),
            "slow" to TrafficProbeResult(TrafficProbeStatus.VERIFIED, 100),
            "fast" to TrafficProbeResult(TrafficProbeStatus.VERIFIED, 20),
            "fast" to TrafficProbeResult(TrafficProbeStatus.VERIFIED, 20)
        ))
        assertEquals(listOf("fast", "slow", "limited"), ranked)
    }

    @Test fun rejectsRedirectAndCaptivePage() {
        assertFalse(TrafficProbeResult.expectedResponse(204, "", 302, ""))
        assertFalse(TrafficProbeResult.expectedResponse(204, "", 200, "login"))
        assertFalse(TrafficProbeResult.expectedResponse(200, "success", 200, "<html>blocked</html>"))
        assertTrue(TrafficProbeResult.expectedResponse(204, "", 204, ""))
        assertTrue(TrafficProbeResult.expectedResponse(200, "success", 200, "success\n"))
    }
    @Test fun requiresIndependentTargetsOrStablePartialAccess() {
        assertNull(TrafficProbeResult.evaluateSuccess(emptySet(), emptyList(), true))
        assertNull(TrafficProbeResult.evaluateSuccess(setOf("one"), listOf(20L), true))
        assertNull(TrafficProbeResult.evaluateSuccess(setOf("one"), listOf(20L, 30L), false))
        val partial = TrafficProbeResult.evaluateSuccess(setOf("one"), listOf(20L, 30L), true)!!
        assertEquals(TrafficProbeStatus.LIMITED, partial.status)
        assertTrue(partial.isUsable)
        assertEquals(TrafficProbeStatus.VERIFIED, TrafficProbeResult.evaluateSuccess(setOf("one", "two"), listOf(20L, 30L), false)!!.status)
        assertFalse(TrafficProbeResult(TrafficProbeStatus.MISSING_ENGINE).isUsable)
        assertFalse(TrafficProbeResult(TrafficProbeStatus.ENGINE_START_FAILED).isUsable)
    }
}
