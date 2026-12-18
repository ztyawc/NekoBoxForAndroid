package io.nekohasekai.sagernet.utils

internal enum class ConnectionIssue {
    DNS, CERTIFICATE, TLS, TIMEOUT, REFUSED, OFFLINE, AUTHENTICATION, OTHER;

    companion object {
        fun classify(raw: String): ConnectionIssue {
            val line = raw.lowercase()
            fun has(vararg patterns: String) = patterns.any { it in line }
            return when {
                has("x509", "certificate", "certpath") -> CERTIFICATE
                has("no such host", "unknownhost", "no address associated", "lookup ", "dns:", "dns query") -> DNS
                has("timeout", "timed out", "deadline exceeded") -> TIMEOUT
                has("tls handshake", "sslhandshake", "tls:", "handshake failure") -> TLS
                has("refused", "closed pipe", "econnrefused") -> REFUSED
                has("network is unreachable", "no route to host", "network unreachable", "enetunreach") -> OFFLINE
                has("authentication failed", "unauthorized", "invalid password", "bad credentials") -> AUTHENTICATION
                else -> OTHER
            }
        }

        // Only fixed labels and numbers cross the share boundary. No raw line is interpolated.
        fun report(api: Int, versionCode: Int, crash: Boolean, log: String): String {
            val counts = log.lineSequence().map { classify(it) }
                .filter { it != OTHER }.groupingBy { it }.eachCount()
            return buildString {
                appendLine("NekoBox for Android • $versionCode")
                appendLine("Android API $api")
                appendLine(if (crash) "Crash" else "Diagnostics")
                for (issue in entries) {
                    if (issue != OTHER) appendLine("${issue.name} = ${counts[issue] ?: 0}")
                }
            }.trim()
        }
    }
}
