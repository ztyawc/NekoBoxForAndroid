package io.nekohasekai.sagernet.bg

/** Ignore duplicate capability notifications, but recover after a gap even on the same Wi-Fi. */
internal class UpstreamChanges<T : Any> {
    private var previous: T? = null
    private var hadNetwork = false

    fun onNetwork(network: T?): Boolean {
        val recover = network != null && hadNetwork && network != previous
        previous = network
        if (network != null) hadNetwork = true
        return recover
    }
}
