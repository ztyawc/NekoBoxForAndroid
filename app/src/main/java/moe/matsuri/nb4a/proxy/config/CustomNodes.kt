package moe.matsuri.nb4a.proxy.config

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/** A private node is a normal, versioned ConfigBean outbound. No new Room columns. */
object CustomNodes {
    enum class Kind(val type: String, val title: String) {
        QY("qyproxy", "QyProxy / CN2"),
        CMCC("socks", "CMCC"),
        UU("uusni", "UU SNI"),
        VK("vk-s6", "VK S6")
    }

    class Invalid(val field: String) : IllegalArgumentException("Invalid node field ($field)")

    private fun checkField(condition: Boolean, key: String) {
        if (!condition) throw Invalid(key)
    }

    private fun kind(type: String?, cmcc: Boolean): Kind? = when (type) {
        "qyproxy" -> Kind.QY
        "uusni" -> Kind.UU
        "vk-s6" -> Kind.VK
        "socks", "socks5" -> if (cmcc) Kind.CMCC else null
        else -> null
    }

    private fun JsonObject.scalar(key: String) = get(key)?.takeIf { it.isJsonPrimitive }?.asString

    fun kind(config: JsonObject) = kind(config.scalar("type"), config.has("cmcc_auth_method"))

    fun read(bean: ConfigBean?): JsonObject? {
        if (bean?.type != 1) return null
        return runCatching {
            JsonParser.parseString(bean.config).asJsonObject.takeIf { kind(it) != null }
        }.getOrNull()
    }

    fun network(bean: ConfigBean): String {
        val value = read(bean) ?: return "tcp,udp"
        if (kind(value) in setOf(Kind.UU, Kind.VK)) return "tcp"
        return when (value.scalar("network")) {
            "tcp" -> "tcp"
            "udp" -> "udp"
            else -> "tcp,udp"
        }
    }

    fun kind(bean: ConfigBean?): Kind? = read(bean)?.let { kind(it) }

    @JvmStatic
    fun label(bean: ConfigBean): String? = read(bean)?.let { label(it) }

    private fun label(config: JsonObject): String = when (kind(config)) {
        Kind.QY -> when (config.scalar("role")) {
            "cn2" -> "QyProxy · CN2"
            "cn2_download" -> "CN2 · Download"
            else -> "QyProxy · Primary"
        }
        Kind.CMCC -> "CMCC · SOCKS5"
        Kind.UU -> "UU SNI · IPv4 TCP"
        Kind.VK -> "VK S6 · IPv4 TCP"
        null -> throw Invalid("type")
    }

    /** Only mirror a validated node endpoint. Arbitrary custom JSON stays opaque. */
    @JvmStatic
    fun syncEndpoint(bean: ConfigBean): Boolean {
        val obj = read(bean) ?: return false
        return runCatching {
            val host = obj.get("server").asString
            val port = obj.get("server_port").asString.toInt()
            if (host.isBlank() || port !in 1..65535) return false
            bean.serverAddress = host
            bean.serverPort = port
            true
        }.getOrDefault(false)
    }

    private fun isV4(text: String, vk: Boolean): Boolean {
        val pieces = text.split('.')
        if (pieces.size != 4) return false
        val octets = pieces.map {
            val n = it.toIntOrNull() ?: return false
            if (n !in 0..255 || n.toString() != it) return false
            n
        }
        return octets[0] < 224 && octets.any { it > 0 } &&
            (!vk || (octets[0] != 127 && !text.startsWith("169.254.")))
    }

    private fun bool(value: String?, key: String): Boolean = when (value?.lowercase()) {
        "true", "1", "t" -> true
        "false", "0", "f" -> false
        else -> throw Invalid(key)
    }

    fun fields(kind: Kind): List<String> = listOf("server", "server_port") + when (kind) {
        Kind.QY -> listOf("role", "username", "password", "sn", "game_id", "server_id", "udp", "client_type",
            "game_area", "zone", "product", "version")
        Kind.CMCC -> listOf("cmcc_auth_method", "username", "password", "udp")
        Kind.UU -> listOf("obfs_key", "sni_crypt")
        Kind.VK -> listOf("port_end", "username", "password")
    }

    fun values(kind: Kind, original: JsonObject?): Map<String, String> = fields(kind).associateWith { key ->
        val initial = when (key) {
            "role" -> "primary"
            "cmcc_auth_method" -> "0x80"
            "udp" -> (original?.scalar("network") != "tcp").toString()
            "sni_crypt" -> "false"
            else -> ""
        }
        original?.scalar(key) ?: initial
    }

    fun build(kind: Kind, input: Map<String, String>, original: JsonObject? = null): JsonObject {
        val out = original?.deepCopy() ?: JsonObject()
        out.addProperty("type", kind.type)

        fun required(key: String, limit: Int = 255): String {
            val value = input[key].orEmpty()
            checkField(value.isNotEmpty() && '\u0000' !in value && value.toByteArray().size <= limit, key)
            out.addProperty(key, value)
            return value
        }
        fun number(key: String, range: LongRange): Long {
            val raw = input[key].orEmpty()
            if (raw.any { it !in '0'..'9' }) throw Invalid(key)
            val n = raw.toLongOrNull() ?: throw Invalid(key)
            checkField(n in range, key)
            out.addProperty(key, n)
            return n
        }

        val server = required("server")
        checkField(server.none { it.isWhitespace() || it in "/?#@" }, "server")
        val port = number("server_port", 1L..65535L)
        if (kind == Kind.UU || kind == Kind.VK) {
            checkField(isV4(server, kind == Kind.VK), "server")
            out.addProperty("network", "tcp")
        } else {
            if (bool(input["udp"] ?: "true", "udp")) out.remove("network")
            else out.addProperty("network", "tcp")
        }
        when (kind) {
            Kind.QY -> {
                checkField(':' !in server, "server")
                val role = input["role"] ?: "primary"
                checkField(role in listOf("primary", "cn2", "cn2_download"), "role")
                out.addProperty("role", role)
                val username = required("username", 128)
                required("password", 128)
                val sn = required("sn", 128)
                checkField('&' !in username, "username")
                checkField('&' !in sn, "sn")
                val game = number("game_id", 1L..4294967295L)
                number("server_id", 1L..4294967295L)
                if (input["client_type"].isNullOrBlank()) out.remove("client_type")
                else number("client_type", 0L..4294967295L)
                val client = out.get("client_type")?.asLong?.takeIf { it != 0L } ?: 20L
                checkField("$username&$client&$game&$sn".toByteArray().size <= 254, "username / sn")
                for (key in listOf("game_area", "zone", "product", "version")) {
                    if (input[key].isNullOrBlank()) out.remove(key) else required(key, 128)
                }
            }
            Kind.CMCC -> {
                val method = when (input["cmcc_auth_method"]?.lowercase()) {
                    "0x80", "80", "128" -> "0x80"
                    "0x82", "82", "130" -> "0x82"
                    else -> throw Invalid("cmcc_auth_method")
                }
                out.addProperty("cmcc_auth_method", method)
                out.addProperty("version", "5")
                required("username")
                required("password", 4096)
            }
            Kind.UU -> {
                number("obfs_key", 0L..255L)
                out.addProperty("sni_crypt", bool(input["sni_crypt"], "sni_crypt"))
            }
            Kind.VK -> {
                if (input["port_end"].isNullOrBlank()) out.remove("port_end")
                else number("port_end", port..65535L)
                required("username")
                required("password")
            }
        }
        return out
    }

    private fun node(config: JsonObject, name: String?): ConfigBean = ConfigBean().apply {
        type = 1
        this.config = config.toString()
        this.name = name?.takeIf { it.isNotBlank() } ?: label(config)
        initializeDefaultValues()
    }

    fun fromYaml(proxy: Map<String, Any?>): ConfigBean? {
        val cmcc = proxy.containsKey("cmcc-auth-method") || proxy.containsKey("cmcc_auth_method")
        val kind = kind(proxy["type"]?.toString(), cmcc) ?: return null
        val input = linkedMapOf<String, String>()
        for (key in fields(kind) + setOf("tls", "outer_tls", "custom_sni", "udp", "network", "udp_over_tcp", "ip_version")) {
            val source = if (key == "server_port") "port" else key.replace('_', '-')
            if (source != key && source in proxy && key in proxy) throw Invalid(key)
            if (source !in proxy && key !in proxy) continue
            val value = proxy[source] ?: proxy[key] ?: throw Invalid(key)
            checkField(value is String || value is Number || value is Boolean, key)
            input[key] = value.toString()
        }
        for (key in listOf("tls", "outer_tls", "udp_over_tcp")) {
            input[key]?.let { checkField(!bool(it, key), key) }
        }
        if (kind != Kind.CMCC) checkField(input["ip_version"] != "ipv6", "ip_version")
        checkField(input["network"].isNullOrEmpty() || input["network"] == "tcp", "network")
        if (kind == Kind.UU || kind == Kind.VK) {
            checkField(!bool(input["udp"] ?: "false", "udp"), "udp")
            checkField(bool(input["custom_sni"] ?: "true", "custom_sni"), "custom_sni")
        } else if (input["network"] == "tcp") {
            checkField(!bool(input["udp"] ?: "false", "udp"), "udp")
            input["udp"] = "false"
        }
        return node(build(kind, input), proxy["name"]?.toString())
    }

    fun fromJson(json: String): ConfigBean? {
        val original = runCatching { JsonParser.parseString(json).asJsonObject }.getOrElse { throw Invalid("json") }
        val kind = kind(original) ?: return null
        for (key in fields(kind) + listOf("tag", "version", "network")) {
            if (original.has(key)) checkField(original.get(key).isJsonPrimitive, key)
        }
        checkField(original.scalar("network") in listOf(null, "tcp"), "network")
        for (key in listOf("udp", "tls", "outer_tls", "custom_sni", "udp_over_tcp")) {
            checkField(!original.has(key), key)
        }
        if (kind == Kind.UU) checkField(original.has("sni_crypt"), "sni_crypt")
        if (kind == Kind.CMCC) {
            checkField(original.has("cmcc_auth_method"), "cmcc_auth_method")
            checkField(original.scalar("version") in listOf(null, "5"), "version")
        }
        val name = original.remove("tag")?.asString
        return node(build(kind, values(kind, original), original), name)
    }

    private val uuKeys = setOf("obfs-key", "sni-crypt", "custom-sni", "outer-tls")

    fun parseUU(link: String): ConfigBean {
        val uri = runCatching { URI(link) }.getOrElse { throw Invalid("uusni") }
        checkField(uri.scheme.equals("uusni", true) && uri.userInfo == null && uri.path == "" &&
            uri.host != null && uri.port in 1..65535, "uusni")
        val row = mutableMapOf<String, Any?>("type" to "uusni", "server" to uri.host,
            "port" to uri.port, "name" to (uri.fragment ?: "UU SNI"))
        for (pair in uri.rawQuery.orEmpty().split('&')) {
            val key = URLDecoder.decode(pair.substringBefore('='), "UTF-8")
            checkField(key in uuKeys && key !in row && '=' in pair, "uusni")
            row[key] = URLDecoder.decode(pair.substringAfter('='), "UTF-8")
        }
        return fromYaml(row) ?: throw Invalid("uusni")
    }

    fun uuLink(bean: ConfigBean): String? {
        if (kind(bean) != Kind.UU) return null
        val config = runCatching { read(fromJson(bean.config)) }.getOrNull() ?: return null
        val fragment = URLEncoder.encode(bean.name.orEmpty(), "UTF-8").replace("+", "%20")
        return "uusni://${config.get("server").asString}:${config.get("server_port").asInt}" +
            "?obfs-key=${config.get("obfs_key").asInt}&sni-crypt=${config.get("sni_crypt").asBoolean}#$fragment"
    }
}
