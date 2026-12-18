package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.ktx.app
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** Capture the old version before downloading and never keep a transaction open for a prompt. */
internal class SubscriptionUpdate(private val group: ProxyGroup) {
    private val exists = SagerDatabase.proxyDao.getByGroup(group.id)
    private val original = SubscriptionHistory.fingerprint(group, exists)
    private val lastUpdated = group.subscription?.lastUpdated

    suspend fun apply(
        proxies: List<AbstractBean>, duplicate: List<String>,
        userInterface: GroupManager.Interface?, byUser: Boolean
    ): Boolean {
        require(proxies.isNotEmpty()) { app.getString(R.string.no_proxies_found_in_subscription) }
        val match = SubscriptionPlan.match(
            exists.map { SubscriptionHistory.identify(it.requireBean()) },
            proxies.map { SubscriptionHistory.identify(it) }
        )
        val deleted = match.removed.map { exists[it] }
        val removed = deleted.mapTo(hashSetOf()) { it.id }
        val added = mutableListOf<ProxyEntity>()
        val updated = mutableListOf<ProxyEntity>()
        val changes = mutableListOf<String>()
        for ((index, bean) in proxies.withIndex()) {
            val old = match.previous[index]?.let { exists[it] }
            val order = index + 1L
            if (old == null) {
                added += ProxyEntity(groupId = group.id, userOrder = order).putBean(bean)
                continue
            }
            val existing = old.requireBean()
            bean.customOutboundJson = existing.customOutboundJson
            bean.customConfigJson = existing.customConfigJson
            val name = bean.displayName()
            if (existing != bean || existing.displayName() != name || old.userOrder != order) {
                updated += old.copy(userOrder = order).putBean(bean)
                changes += if (existing.displayName() == name) name else "${existing.displayName()} → $name"
            }
        }

        val count = added.size + updated.size + deleted.size
        val selected = DataStore.selectedProxy
        val touchesSelection = updated.any { it.id == selected }
        SubscriptionHistory.checkRemovals(removed)
        if (!byUser && match.needsReview(exists.size, touchesSelection)) {
            error(app.getString(R.string.subscription_review))
        }
        if (byUser && (count > 0 || duplicate.isNotEmpty())) {
            val preview = buildString {
                append(app.getString(R.string.subscription_preview, group.displayName(),
                    added.size, updated.size, deleted.size))
                if (match.conflict) append("\n\n").append(app.getString(R.string.subscription_overlap))
                if (touchesSelection) append("\n\n").append(app.getString(R.string.subscription_reconnect))
                fun section(title: Int, names: List<String>) {
                    if (names.isEmpty()) return
                    val sample = names.joinToString("\n", limit = 12, truncated = "…") {
                        it.replace('\n', ' ').take(100)
                    }
                    append("\n\n").append(app.getString(title, sample))
                }
                section(R.string.group_deleted, deleted.map { it.displayName() })
                section(R.string.group_changed, changes)
                section(R.string.group_added, added.map { it.displayName() })
                section(R.string.group_duplicate, duplicate)
            }
            if (userInterface?.confirm(preview, preview = true) != true) return false
        }

        coroutineContext.ensureActive()
        val db = SagerDatabase.instance
        db.runInTransaction {
            val before = requireNotNull(db.groupDao().getById(group.id))
            val current = db.proxyDao().getByGroup(group.id)
            check(original.contentEquals(SubscriptionHistory.fingerprint(before, current)) &&
                before.subscription?.lastUpdated == lastUpdated) {
                app.getString(R.string.subscription_changed_retry)
            }
            SubscriptionHistory.checkRemovals(removed)
            val selection = DataStore.selectedProxy
            if (!byUser && updated.any { it.id == selection }) {
                error(app.getString(R.string.subscription_review))
            }
            val byId = current.associateBy { it.id }
            updated.forEach { SubscriptionHistory.preserveStats(it, byId[it.id]) }
            if (added.isNotEmpty()) db.proxyDao().insert(added)
            if (updated.isNotEmpty()) check(db.proxyDao().updateProxy(updated) == updated.size)
            if (deleted.isNotEmpty()) check(db.proxyDao().deleteProxy(deleted) == deleted.size)
            val after = db.proxyDao().getByGroup(group.id)
            check(after.size == proxies.size)
            group.subscription!!.lastUpdated = (System.currentTimeMillis() / 1000).toInt()
            db.groupDao().updateGroup(group)
            if (count > 0) {
                SubscriptionHistory.save(before, current, SubscriptionHistory.fingerprint(group, after))
            }
        }
        userInterface?.onUpdateSuccess(group, count)
        return true
    }
}
