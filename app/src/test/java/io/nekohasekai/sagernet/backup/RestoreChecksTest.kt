package io.nekohasekai.sagernet.backup

import org.junit.Assert.assertThrows
import org.junit.Test

class RestoreChecksTest {
    private val nodes = setOf(1L, 2L, 3L)

    @Test fun allowsChainsAndBuiltInRoutes() {
        RestoreChecks.checkGraph(nodes, mapOf(3L to listOf(2L), 2L to listOf(1L)), listOf(-2, -1, 0, 1))
    }

    @Test fun rejectsDuplicateAndAutoAssignedIds() {
        for (ids in listOf(listOf(1L, 1L), listOf(0L), listOf(-2L))) {
            assertThrows(IllegalArgumentException::class.java) { RestoreChecks.uniqueIds(ids) }
        }
    }

    @Test fun rejectsCyclesAndDanglingChains() {
        for (graph in listOf(
            mapOf(1L to listOf(2L), 2L to listOf(1L)), mapOf(2L to listOf(2L)),
            mapOf(2L to listOf(9L)), mapOf(2L to emptyList())
        )) {
            assertThrows(IllegalArgumentException::class.java) { RestoreChecks.checkGraph(nodes, graph, emptyList()) }
        }
    }

    @Test fun rejectsMissingOutbound() {
        assertThrows(IllegalArgumentException::class.java) {
            RestoreChecks.checkGraph(nodes, emptyMap(), listOf(4L))
        }
    }

    @Test fun rejectsShortSettingsAndOversizedSetEntries() {
        RestoreChecks.checkSetting(4, ByteArray(8))
        RestoreChecks.checkSetting(6, byteArrayOf(0, 0, 0, 1, 65))
        assertThrows(IllegalArgumentException::class.java) { RestoreChecks.checkSetting(4, ByteArray(3)) }
        assertThrows(IllegalArgumentException::class.java) {
            RestoreChecks.checkSetting(6, byteArrayOf(127, 0, 0, 0))
        }
    }
}
