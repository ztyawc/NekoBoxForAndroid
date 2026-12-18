package io.nekohasekai.sagernet.group

import org.junit.Assert.*
import org.junit.Test

class SubscriptionUsageTest {
    @Test fun parsesMixedCaseAndUnits() {
        val usage = SubscriptionUsage.parse("Upload=8; download = 30; total=100; EXPIRE=1700000000")
        assertEquals(38L, usage.used)
        assertEquals(62L, usage.remaining)
        assertEquals(38, usage.percent)
        assertEquals(1700000000000L, usage.expires)
    }

    @Test fun distinguishesMissingFromExplicitZero() {
        assertNull(SubscriptionUsage.parse(null).used)
        assertNull(SubscriptionUsage.parse("total=20").percent)
        assertEquals(0, SubscriptionUsage.parse("total=20; download=0").percent)
        assertNull(SubscriptionUsage.parse("total=0;expire=0").expires)
        assertEquals(25, SubscriptionUsage.parse(null, 10, 30).percent)
    }

    @Test fun exhaustedAndMalformedQuotasDoNotWrap() {
        val usage = SubscriptionUsage.parse("download=25;total=10")
        assertEquals(100, usage.percent)
        assertEquals(0L, usage.remaining)
        assertNull(SubscriptionUsage.parse("upload=-1; download=30; total=40").used)
        val invalid = SubscriptionUsage.parse("upload=${Long.MAX_VALUE};download=1;expire=${Long.MAX_VALUE}")
        assertNull(invalid.used)
        assertNull(invalid.expires)
    }
}
