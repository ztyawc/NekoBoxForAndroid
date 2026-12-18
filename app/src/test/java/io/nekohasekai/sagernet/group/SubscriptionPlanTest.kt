package io.nekohasekai.sagernet.group

import org.junit.Assert.*
import org.junit.Test

class SubscriptionPlanTest {
    private fun node(name: String, host: String, key: String = host) =
        SubscriptionPlan.Node(name, host, key)
    private val old = listOf(node("A", "one"), node("B", "two"))

    @Test fun emptyNeverClearsExistingRows() {
        assertThrows(IllegalArgumentException::class.java) { SubscriptionPlan.match(old, emptyList()) }
    }

    @Test fun renamesAndSwappedNamesFollowIdentity() {
        val plan = SubscriptionPlan.match(old, listOf(node("A", "two"), node("B", "one")))
        assertEquals(listOf(1, 0), plan.previous)
        assertTrue(plan.removed.isEmpty())
    }

    @Test fun sameNameDifferentServerCannotInheritAnOverride() {
        val plan = SubscriptionPlan.match(old, listOf(node("A", "other"), old[1]))
        assertEquals(listOf(null, 1), plan.previous)
        assertTrue(plan.conflict)
        assertTrue(plan.needsReview(2, false))
    }

    @Test fun ambiguousRenameCannotStealAnExistingId() {
        val plan = SubscriptionPlan.match(old, listOf(node("X", "one"), node("Y", "one")))
        assertTrue(plan.previous.all { it == null })
        assertTrue(plan.conflict)
    }

    @Test fun riskyChangesRequireReview() {
        val plan = SubscriptionPlan.match(old, listOf(old[0]))
        assertTrue(plan.needsReview(2, false))
        assertFalse(plan.needsReview(3, false))
        assertTrue(plan.needsReview(3, true))
    }
}
