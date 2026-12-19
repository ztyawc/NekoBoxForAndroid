package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.ktx.parseProxies
import kotlinx.coroutines.runBlocking
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.proxy.config.CustomNodes
import moe.matsuri.nb4a.proxy.config.CustomNodes.Kind
import org.junit.Assert.*
import org.junit.Test

class CustomNodesTest {
    private val yaml = """
        proxies:
          - {name: plain, type: socks5, server: plain.invalid, port: 1080}
          - {name: first, type: socks5, server: 192.0.2.1, port: 1080, username: demo, password: synthetic, cmcc-auth-method: 0x80}
          - {name: second, type: socks5, server: 192.0.2.2, port: 1080, username: demo, password: synthetic, cmcc-auth-method: '0x82', udp: false}
          - {name: main, type: qyproxy, server: node.invalid, port: 443, username: demo, password: synthetic, sn: '0012', game-id: 1, server-id: 2}
          - {name: game, type: qyproxy, role: cn2, server: node.invalid, port: 443, username: demo, password: synthetic, sn: test, game-id: 1, server-id: 2}
          - {name: download, type: qyproxy, role: cn2_download, server: node.invalid, port: 443, username: demo, password: synthetic, sn: test, game-id: 1, server-id: 2, client-type: 20, udp: false}
          - {name: uu, type: uusni, server: 192.0.2.3, port: 443, obfs-key: 0, sni-crypt: false}
          - {name: vk, type: vk-s6, server: 192.0.2.4, port: 443, port-end: 449, username: demo, password: synthetic}
    """.trimIndent()

    private fun nodes() = runBlocking { requireNotNull(RawUpdater.parseRaw(yaml)) }

    @Test fun mixedYamlRecognizesPrivateMethodsBeforePlainSocks() {
        val beans = nodes()
        assertEquals(8, beans.size)
        assertTrue(beans.first() is SOCKSBean)
        val privateNodes = beans.filterIsInstance<ConfigBean>()
        assertEquals(listOf(Kind.CMCC, Kind.CMCC, Kind.QY, Kind.QY, Kind.QY, Kind.UU, Kind.VK),
            privateNodes.map { CustomNodes.kind(it) })
        val data = privateNodes.map { requireNotNull(CustomNodes.read(it)) }
        assertEquals("0x80", data[0].get("cmcc_auth_method").asString)
        assertEquals("0x82", data[1].get("cmcc_auth_method").asString)
        assertEquals("0012", data[2].get("sn").asString)
        assertEquals(listOf("primary", "cn2", "cn2_download"), data.slice(2..4).map { it.get("role").asString })
        assertEquals(449, data.last().get("port_end").asInt)
        assertEquals("192.0.2.4:443", privateNodes.last().displayAddress())
        assertEquals(listOf("tcp,udp", "tcp", "tcp,udp", "tcp,udp", "tcp", "tcp", "tcp"),
            privateNodes.map { it.network() })
        assertTrue(privateNodes.all { it.canTCPing() })
        assertNull(CustomNodes.fromJson("""{"type":"socks","server":"plain.invalid","server_port":1080}"""))
    }

    @Test fun editsAndBackupsPreserveTypedFieldsAndExtensions() {
        nodes().filterIsInstance<ConfigBean>().forEach { bean ->
            val kind = requireNotNull(CustomNodes.kind(bean))
            val original = requireNotNull(CustomNodes.read(bean))
            original.addProperty("connect_timeout", "3s")
            original.addProperty("tag", bean.name)
            val imported = requireNotNull(CustomNodes.fromJson(original.toString()))
            assertEquals(bean.name, imported.name)
            val config = requireNotNull(CustomNodes.read(imported))
            val edited = CustomNodes.build(kind, CustomNodes.values(kind, config), config)
            assertEquals(config, edited)
            assertEquals("3s", edited.get("connect_timeout").asString)
            assertFalse(edited.has("tag"))
            val node = ProxyEntity(id = 9, groupId = 1, userOrder = 1).putBean(imported)
            val data = KryoConverters.serialize(node)
            val restored = KryoConverters.readBackup(ProxyEntity(), data)
            assertArrayEquals(data, KryoConverters.serialize(restored))
            assertEquals(imported.config, restored.configBean!!.config)
            assertEquals(kind, CustomNodes.kind(restored.configBean))
        }
    }

    @Test fun rotatedPasswordKeepsIdAndDifferentRoleDoesNot() {
        val old = nodes().first { it.name == "game" } as ConfigBean
        val encoded = old.config.replace("synthetic", "updated")
        fun planned(config: String): SubscriptionPlan.Node {
            val node = requireNotNull(CustomNodes.fromJson(config))
            node.name = old.name
            return SubscriptionHistory.identify(node)
        }
        val before = SubscriptionHistory.identify(old)
        val after = planned(encoded)
        assertNotEquals(before.identity, after.identity)
        assertFalse(after.endpoint.contains("updated"))
        assertEquals(0, SubscriptionPlan.match(listOf(before), listOf(after)).previous.single())
        val other = planned(encoded.replace("cn2", "cn2_download"))
        assertNull(SubscriptionPlan.match(listOf(before), listOf(other)).previous.single())
    }

    private val link = "uusni://192.0.2.3:443?obfs-key=0&sni-crypt=false"

    @Test fun uuLinkPreservesZeroFalseAndEscapedName() {
        val node = CustomNodes.parseUU(link)
        node.name = "测试 + A #1"
        val url = requireNotNull(CustomNodes.uuLink(node))
        assertTrue(url.startsWith("$link#"))
        val restored = CustomNodes.parseUU(url)
        assertEquals(node.name, restored.name)
        assertEquals(node.config, restored.config)
        val decoded = runBlocking { parseProxies("$url $link#second\n$link#third") }
        assertEquals(listOf(node.name, "second", "third"), decoded.map { it.name })
    }

    @Test fun rejectsUnsupportedOrAmbiguousLinks() {
        for (bad in listOf(link.substringBefore("&"), "$link&tls=true", "$link&sni-crypt=true",
            "$link&outer-tls=true", "$link&custom-sni=false", "$link&unknown=1",
            link.replace("=0", "=256"), link.replace(":443", ":0"), link.replace("192.0.2.3", "node.invalid"))) {
            assertThrows(CustomNodes.Invalid::class.java) { CustomNodes.parseUU(bad) }
        }
    }

    @Test fun malformedEntriesAbortTheWholePreviewWithoutEchoingCredentials() {
        for (bad in listOf(yaml.replace("0x80", "0x81"), yaml.replace("0x80", "null"),
            yaml.replace("game-id: 1", "game-id: 4294967296"), yaml.replace("role: cn2,", "role: invalid,"),
            yaml.replace("obfs-key: 0", "obfs-key: 0, tls: true"),
            yaml.replace("port-end: 449", "port-end: 442"),
            yaml.replace("port-end: 449", "port-end: 449, udp: true"),
            yaml.replace("sn: test", "sn: " + "a".repeat(128)).replace("username: demo", "username: " + "b".repeat(128)))) {
            val failure = assertThrows(CustomNodes.Invalid::class.java) { runBlocking { RawUpdater.parseRaw(bad) } }
            assertFalse(failure.message.orEmpty().contains("synthetic"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { RawUpdater.parseRaw(yaml.replace("obfs-key: 0", "obfs-key: 0, obfs-key: 1")) }
        }
        for (bad in listOf("""{"type":"socks","server":"192.0.2.1","server_port":1080,"username":"demo","password":"synthetic","cmcc_auth_method":null}""",
            """{"type":"uusni","server":"192.0.2.3","server_port":443,"obfs_key":0,"sni_crypt":null}""",
            """{"type":"uusni","server":"192.0.2.3","server_port":443,"obfs_key":0,"sni_crypt":false,"network":"udp"}""")) {
            assertThrows(CustomNodes.Invalid::class.java) { CustomNodes.fromJson(bad) }
        }
    }
}
