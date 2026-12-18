package io.nekohasekai.sagernet.ui

import android.os.SystemClock
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.proto.UrlTest
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.isIpAddress
import io.nekohasekai.sagernet.ktx.readableMessage
import io.nekohasekai.sagernet.plugin.PluginManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentLinkedQueue

/** Snapshot the visible IDs when the user starts a test. Navigating cannot change its scope. */
internal object ProfileTests {
    suspend fun run(ids: List<Long>, tcp: Boolean, onStart: (Int) -> Unit, onResult: (ProxyEntity) -> Unit) {
        val completed = ConcurrentLinkedQueue<ProxyEntity>()
        try {
            val nodes = ProfileManager.getProfiles(ids).filter { !tcp || it.requireBean().canTCPing() }
            onStart(nodes.size)
            val queue = ConcurrentLinkedQueue(nodes)
            coroutineScope {
                repeat(DataStore.connectionTestConcurrent.coerceIn(1, 64).coerceAtMost(nodes.size)) {
                    launch(Dispatchers.IO) {
                        val test = if (tcp) null else UrlTest()
                        while (isActive) {
                            val profile = queue.poll() ?: break
                            profile.error = null
                            profile.ping = 0
                            try {
                                profile.ping = test?.doTest(profile) ?: tcpPing(profile)
                                profile.status = 1
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (e: Exception) {
                                profile.status = when (e) {
                                    is PluginManager.PluginNotFoundException,
                                    is SocketTimeoutException, is UnknownHostException -> 2
                                    else -> 3
                                }
                                profile.error = when (e) {
                                    is SocketTimeoutException -> app.getString(R.string.connection_test_timeout)
                                    is UnknownHostException -> app.getString(R.string.connection_test_domain_not_found)
                                    else -> e.readableMessage
                                }
                            }
                            if (!isActive) break
                            completed.add(profile)
                            onResult(profile)
                        }
                    }
                }
            }
        } finally {
            // Preserve concurrent edits, traffic and subscription updates, even on cancellation.
            withContext(NonCancellable + Dispatchers.IO) {
                if (completed.isNotEmpty()) {
                    SagerDatabase.instance.runInTransaction {
                        for (node in completed) {
                            SagerDatabase.proxyDao.updateTestResult(node.id, node.status, node.ping, node.error)
                        }
                    }
                    completed.map { it.groupId }.distinct().forEach { GroupManager.postReload(it) }
                }
            }
        }
    }

    private fun tcpPing(profile: ProxyEntity): Int {
        val bean = profile.requireBean()
        val network = SagerNet.underlyingNetwork
        val address = bean.serverAddress
        val target = if (address.isIpAddress()) InetSocketAddress(address, bean.serverPort)
            else InetSocketAddress(network?.getAllByName(address)?.firstOrNull() ?: throw UnknownHostException(),
                bean.serverPort)
        return (network?.socketFactory?.createSocket() ?: Socket()).use { socket ->
            socket.bind(InetSocketAddress(0))
            val start = SystemClock.elapsedRealtime()
            socket.connect(target, 3000)
            (SystemClock.elapsedRealtime() - start).toInt()
        }
    }
}
