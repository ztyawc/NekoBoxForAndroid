package io.nekohasekai.sagernet.group

/** No network or database writes. Only unambiguous matches may keep an existing ID. */
internal object SubscriptionPlan {
    data class Node(val name: String, val endpoint: String, val identity: String)

    data class Match(val previous: List<Int?>, val removed: Set<Int>, val conflict: Boolean) {
        fun needsReview(oldSize: Int, touchesSelection: Boolean): Boolean =
            conflict || touchesSelection || (removed.isNotEmpty() && removed.size * 2 >= oldSize)
    }

    fun match(old: List<Node>, incoming: List<Node>): Match {
        require(incoming.isNotEmpty())
        val remaining = old.indices.toMutableSet()
        val unmatched = incoming.indices.toMutableSet()
        val previous = MutableList<Int?>(incoming.size) { null }

        fun <T> pairBy(key: (Node) -> T) {
            val from = remaining.groupBy { key(old[it]) }
            val to = unmatched.groupBy { key(incoming[it]) }
            for ((k, indices) in to) {
                val i = indices.singleOrNull() ?: continue
                val j = from[k]?.singleOrNull() ?: continue
                previous[i] = j
                remaining.remove(j)
                unmatched.remove(i)
            }
        }
        pairBy { it.name to it.identity }
        pairBy { it.identity }
        pairBy { it.name to it.endpoint }
        val oldNames = old.mapTo(hashSetOf()) { it.name }
        val oldKeys = old.mapTo(hashSetOf()) { it.identity }
        val conflict = unmatched.any { incoming[it].name in oldNames || incoming[it].identity in oldKeys }
        return Match(previous, remaining, conflict)
    }
}
