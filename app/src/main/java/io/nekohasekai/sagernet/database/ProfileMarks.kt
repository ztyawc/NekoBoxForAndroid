package io.nekohasekai.sagernet.database

/** IDs belong to the profile database. Settings-only imports must never remap them. */
internal object ProfileMarks {
    const val FAVORITES = "favoriteProfileIds"
    const val RECENT = "recentProfileIds"

    private val store get() = DataStore.configurationStore

    fun favorites() = ProfileIndex.decode(store.getString(FAVORITES)).toMutableSet()

    fun recent() = ProfileIndex.decode(store.getString(RECENT)).take(ProfileIndex.RECENT_LIMIT)

    @Synchronized
    fun toggle(id: Long): Set<Long> {
        val ids = favorites()
        if (!ids.add(id)) ids.remove(id)
        store.putString(FAVORITES, ids.joinToString(","))
        return ids
    }

    // Only the service process writes usage history, after a successful connection or switch.
    @Synchronized
    fun connected(id: Long) {
        val previous = recent()
        if (id > 0 && previous.firstOrNull() != id) {
            store.putString(RECENT, ProfileIndex.record(previous, id).joinToString(","))
        }
    }
}
