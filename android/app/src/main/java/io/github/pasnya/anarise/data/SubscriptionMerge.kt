package io.github.pasnya.anarise.data

internal data class SubscriptionMerge(val history: List<String>, val owned: Set<String>, val added: Int)

internal fun mergeSubscription(current: List<String>, previous: Set<String>, all: Set<String>,
    incoming: List<String>): SubscriptionMerge {
    require(incoming.isNotEmpty())
    val kept = current.filter { it !in previous || it in all }
    val added = incoming.distinct() - kept.toSet()
    return SubscriptionMerge(kept + added, previous.intersect(all) + added, added.size)
}
