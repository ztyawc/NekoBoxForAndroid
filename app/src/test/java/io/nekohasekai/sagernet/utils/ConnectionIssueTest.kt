package io.nekohasekai.sagernet.utils

import org.junit.Assert.*
import org.junit.Test

class ConnectionIssueTest {
    @Test fun mapsErrorsFromNativeAndJavaClients() {
        assertEquals(ConnectionIssue.DNS, ConnectionIssue.classify("lookup example.net: no such host"))
        assertEquals(ConnectionIssue.CERTIFICATE, ConnectionIssue.classify("tls: x509: expired"))
        assertEquals(ConnectionIssue.TLS, ConnectionIssue.classify("SSLHandshakeException"))
        assertEquals(ConnectionIssue.TIMEOUT, ConnectionIssue.classify("context deadline exceeded"))
        assertEquals(ConnectionIssue.REFUSED, ConnectionIssue.classify("ECONNREFUSED"))
        assertEquals(ConnectionIssue.OFFLINE, ConnectionIssue.classify("network is unreachable"))
        assertEquals(ConnectionIssue.AUTHENTICATION, ConnectionIssue.classify("authentication failed"))
        assertEquals(ConnectionIssue.OTHER, ConnectionIssue.classify("unclassified"))
    }

    @Test fun sharedSummaryNeverContainsRawMessages() {
        val report = ConnectionIssue.report(37, 230, true,
            "timeout https://example.test/token=SECRET\nuser:test@192.0.2.1:443\nTLS: certificate failed\n" +
                "Authorization: bearer PRIVATE\n[2001:db8::1] deadline exceeded")
        assertTrue(report.contains("TIMEOUT = 2"))
        assertTrue(report.contains("CERTIFICATE = 1"))
        for (text in listOf("example", "SECRET", "192.0.2", "2001:db8", "PRIVATE", "user", "https")) {
            assertFalse(report.contains(text))
        }
    }
}
