package io.github.pasnya.anarise

import io.github.pasnya.anarise.data.mergeSubscription
import org.junit.Assert.assertEquals
import org.junit.Test

class SubscriptionMergeTest {
    @Test fun rotatesKeysAndKeepsManualAndSharedProfiles() {
        val update = mergeSubscription(listOf("manual", "old", "shared"), setOf("old", "shared"),
            setOf("new", "shared", "manual"), listOf("new", "new", "manual"))
        assertEquals(listOf("manual", "shared", "new"), update.history)
        assertEquals(setOf("shared", "new"), update.owned)
        assertEquals(1, update.added)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsEmptyFeed() {
        mergeSubscription(listOf("old"), setOf("old"), emptySet(), emptyList())
    }
}
