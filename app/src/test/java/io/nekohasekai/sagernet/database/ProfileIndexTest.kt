package io.nekohasekai.sagernet.database

import org.junit.Assert.*
import org.junit.Test

class ProfileIndexTest {
    @Test fun ignoresDuplicateAndInvalidMarks() {
        assertEquals(listOf(6L, 4L), ProfileIndex.decode("6,4,6,0,bad,-2,"))
        assertTrue(ProfileIndex.decode(null).isEmpty())
    }

    @Test fun successfulSwitchMovesToFrontAndCapsHistory() {
        val history = (20L downTo 1L).toList()
        val moved = ProfileIndex.record(history, 5L)
        assertEquals(listOf(5L, 20L, 19L), moved.take(3))
        assertEquals(history.toSet(), moved.toSet())
        assertEquals(20, moved.size)
        assertFalse(1L in ProfileIndex.record(moved, 21L))
        assertEquals(history, ProfileIndex.record(history, 0L))
    }

    @Test fun keepsCrossGroupOrderAndSkipsDeletedIds() {
        val recorded = listOf(7L, 1L, 9L)
        val available = listOf(1L, 3L, 7L)
        assertEquals(listOf(7L, 1L), ProfileIndex.ordered(recorded, available) { it })
    }

    @Test fun searchesEveryVisibleFieldWithoutCaseSensitivity() {
        fun matches(query: String) = ProfileIndex.matches(query, "东京", "VLESS", "a.example", "Mobile")
        assertTrue(matches("京"))
        assertTrue(matches("vless"))
        assertTrue(matches("EXAMPLE"))
        assertTrue(matches("mobile"))
        assertFalse(matches("home"))
    }
}
