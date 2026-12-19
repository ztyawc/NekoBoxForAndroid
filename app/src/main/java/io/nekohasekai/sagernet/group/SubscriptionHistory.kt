package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.ktx.app
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.proxy.config.CustomNodes
import java.math.BigInteger
import java.security.MessageDigest

internal object SubscriptionHistory {
    fun identify(bean: AbstractBean): SubscriptionPlan.Node {
        val name = bean.displayName()
        val type = bean.javaClass.name
        val label = bean.name
        val outbound = bean.customOutboundJson
        val config = bean.customConfigJson
        // Work only on private beans loaded for planning, never UI-owned instances.
        val identity = try {
            bean.name = ""
            bean.customOutboundJson = ""
            bean.customConfigJson = ""
            BigInteger(1, MessageDigest.getInstance("SHA-256").digest(KryoConverters.serialize(bean)))
        } finally {
            bean.name = label
            bean.customOutboundJson = outbound
            bean.customConfigJson = config
        }
        val endpoint = if (bean is ConfigBean) {
            val node = CustomNodes.read(bean)
            if (node == null) "$type/$identity" else {
                val kind = CustomNodes.kind(node)
                val role = node.get("role")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                "$type/$kind/$role/${bean.serverAddress}/${bean.serverPort}"
            }
        } else "$type/${bean.serverAddress}/${bean.serverPort}"
        return SubscriptionPlan.Node(name, endpoint, "$type/$identity")
    }

    // Counters, test results and subscription usage can change without user edits.
    fun fingerprint(group: ProxyGroup, profiles: List<ProxyEntity>): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        val subscription = group.subscription?.let {
            KryoConverters.readBackup(SubscriptionBean(), KryoConverters.serialize(it)).apply {
                lastUpdated = 0
                subscriptionUserinfo = ""
            }
        }
        md.update(KryoConverters.serialize(group.copy(subscription = subscription)))
        md.update("${group.isSelector}/${group.frontProxy}/${group.landingProxy}".toByteArray())
        for (node in profiles.sortedBy { it.id }) {
            md.update(KryoConverters.serialize(node.copy(tx = 0, rx = 0, status = 0, ping = 0, error = null)))
        }
        return md.digest()
    }

    fun checkRemovals(removed: Set<Long>) {
        if (removed.isEmpty()) return
        val used = DataStore.selectedProxy in removed ||
            (DataStore.serviceState.started && DataStore.currentProfile in removed) ||
            SagerDatabase.rulesDao.allRules().any { it.outbound in removed } ||
            SagerDatabase.groupDao.allGroups().any { it.frontProxy in removed || it.landingProxy in removed } ||
            SagerDatabase.proxyDao.chains().any { chain ->
                chain.id !in removed && chain.chainBean!!.proxies.any { it in removed }
            }
        check(!used) { app.getString(R.string.subscription_in_use) }
    }

    fun preserveStats(node: ProxyEntity, current: ProxyEntity?) {
        if (current == null) return
        node.tx = current.tx
        node.rx = current.rx
        node.status = current.status
        node.ping = current.ping
        node.error = current.error
    }

    // Called in the same Room transaction as the update.
    fun save(group: ProxyGroup, profiles: List<ProxyEntity>, expected: ByteArray) {
        val rows = mutableListOf(
            SubscriptionSnapshot(group.id, 0, KryoConverters.serialize(group), expected)
        )
        profiles.forEach { rows.add(SubscriptionSnapshot(group.id, it.id, KryoConverters.serialize(it))) }
        SagerDatabase.snapshots.clear(group.id)
        SagerDatabase.snapshots.insert(rows)
    }

    suspend fun undo(groupId: Long) {
        val db = SagerDatabase.instance
        db.runInTransaction {
            val group = requireNotNull(db.groupDao().getById(groupId))
            val current = db.proxyDao().getByGroup(groupId)
            val rows = db.snapshots().read(groupId)
            val header = rows.firstOrNull()
            check(header?.profileId == 0L && fingerprint(group, current).contentEquals(header.expected)) {
                app.getString(R.string.subscription_changed_retry)
            }
            val old = KryoConverters.readBackup(ProxyGroup(), header.payload)
            val byId = current.associateBy { it.id }
            val nodes = rows.drop(1).map {
                KryoConverters.readBackup(ProxyEntity(), it.payload).also { node ->
                    check(node.groupId == groupId && node.id == it.profileId)
                    preserveStats(node, byId[node.id])
                }
            }
            checkRemovals(byId.keys - nodes.map { it.id }.toSet())
            db.proxyDao().deleteByGroup(groupId)
            db.proxyDao().insert(nodes)
            db.groupDao().updateGroup(group.copy(name = old.name, subscription = old.subscription))
            db.snapshots().clear(groupId)
        }
        GroupManager.postUpdate(groupId)
    }
}
