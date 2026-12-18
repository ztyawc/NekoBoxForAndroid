package io.nekohasekai.sagernet.backup

import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SubscriptionBean
import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.group.SubscriptionHistory
import org.junit.Assert.*
import org.junit.Test

class BackupPayloadTest {
    private fun proxy() = ProxyEntity(id = 9, groupId = 1, userOrder = 1).putBean(SOCKSBean().apply {
        initializeDefaultValues()
        serverAddress = "example.test"
        name = "测试"
        customOutboundJson = "{}"
    })

    private fun group() = ProxyGroup(id = 1, type = GroupType.SUBSCRIPTION,
        subscription = SubscriptionBean().apply {
            initializeDefaultValues()
            link = "https://example.test/sub"
        })

    @Test fun roundTripsGroupAndNodePayloads() {
        val bytes = KryoConverters.serialize(group())
        val group = KryoConverters.readBackup(ProxyGroup(), bytes)
        assertEquals("https://example.test/sub", group.subscription!!.link)
        val fixtures = listOf(proxy(), proxy().putBean(VMessBean().apply { initializeDefaultValues() }),
            proxy().putBean(ChainBean().apply {
                initializeDefaultValues()
                proxies = listOf(1L, 2L)
            }))
        for (node in fixtures) {
            val encoded = KryoConverters.serialize(node)
            val restored = KryoConverters.readBackup(ProxyEntity(), encoded)
            assertEquals(node.id, restored.id)
            assertArrayEquals(encoded, KryoConverters.serialize(restored))
        }
    }

    @Test fun rejectsTruncatedOrTrailingData() {
        val bytes = KryoConverters.serialize(proxy())
        for (data in listOf(bytes.copyOf(bytes.size - 1), bytes + byteArrayOf(0), byteArrayOf())) {
            assertThrows(RuntimeException::class.java) { KryoConverters.readBackup(ProxyEntity(), data) }
        }
    }

    @Test fun identityIsStableAcrossRenameAndDoesNotMutateOverrides() {
        val bean = proxy().requireBean()
        val initial = SubscriptionHistory.identify(bean)
        assertEquals("{}", bean.customOutboundJson)
        bean.name = "A"
        bean.customOutboundJson = ""
        assertEquals(initial.identity, SubscriptionHistory.identify(bean).identity)
        bean.serverAddress = "new.example.test"
        assertNotEquals(initial.identity, SubscriptionHistory.identify(bean).identity)
    }

    @Test fun concurrentEditsBlockUndoButTrafficDoesNot() {
        val group = group()
        val node = proxy()
        fun fingerprint() = SubscriptionHistory.fingerprint(group, listOf(node))
        val before = fingerprint()
        node.tx = 123
        node.ping = 37
        group.subscription!!.lastUpdated = 100
        assertArrayEquals(before, fingerprint())
        node.requireBean().customOutboundJson = "edited"
        assertFalse(before.contentEquals(fingerprint()))
    }
}
