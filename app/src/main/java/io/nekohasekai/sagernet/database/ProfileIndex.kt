package io.nekohasekai.sagernet.database

/** Keep list order independent of hash maps, query results and re-used row views. */
internal object ProfileIndex {
    const val RECENT_LIMIT = 20

    fun decode(value: String?): List<Long> = value.orEmpty().splitToSequence(',')
        .mapNotNull { it.toLongOrNull()?.takeIf { id -> id > 0 } }
        .distinct().toList()

    fun record(previous: List<Long>, id: Long): List<Long> =
        if (id <= 0) previous else (listOf(id) + previous).distinct().take(RECENT_LIMIT)

    fun <T> ordered(ids: List<Long>, items: List<T>, key: (T) -> Long): List<T> {
        val byId = items.associateBy(key)
        return ids.mapNotNull { byId[it] }
    }

    fun matches(query: String, name: String, protocol: String, address: String, group: String) =
        name.contains(query, ignoreCase = true) || protocol.contains(query, ignoreCase = true) ||
            address.contains(query, ignoreCase = true) || group.contains(query, ignoreCase = true)
}
