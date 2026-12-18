package io.nekohasekai.sagernet.backup

import java.nio.ByteBuffer
import java.util.ArrayDeque

internal object RestoreChecks {
    fun uniqueIds(ids: List<Long>): Set<Long> {
        require(ids.all { it > 0 })
        return ids.toSet().also { require(it.size == ids.size) }
    }

    // Reject dangling links and cycles without recursing on untrusted input.
    fun checkGraph(nodes: Set<Long>, chains: Map<Long, List<Long>>, routes: Collection<Long>) {
        require(routes.all { it in -2L..0L || it in nodes })
        val pending = chains.keys.associateWith { 0 }.toMutableMap()
        for ((id, links) in chains) {
            require(id in nodes && links.isNotEmpty())
            for (link in links) {
                require(link in nodes)
                if (link in pending) pending[link] = pending.getValue(link) + 1
            }
        }
        val ready = ArrayDeque(pending.filterValues { it == 0 }.keys)
        var visited = 0
        while (ready.isNotEmpty()) {
            visited++
            for (link in chains.getValue(ready.removeFirst())) {
                val count = pending[link] ?: continue
                pending[link] = count - 1
                if (count == 1) ready.add(link)
            }
        }
        require(visited == chains.size)
    }

    fun checkSetting(type: Int, bytes: ByteArray) {
        when (type) {
            1 -> require(bytes.size == 1 && bytes[0].toInt() in 0..1)
            2, 3 -> require(bytes.size == 4)
            4 -> require(bytes.size == 8)
            5 -> Unit
            6 -> {
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) {
                    require(buffer.remaining() >= 4)
                    val length = buffer.int
                    require(length in 0..buffer.remaining())
                    buffer.position(buffer.position() + length)
                }
            }
            else -> throw IllegalArgumentException()
        }
    }
}
