package io.nekohasekai.sagernet.bg

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpstreamChangesTest {
    @Test fun ignoresStartupAndDuplicateCallbacks() {
        val state = UpstreamChanges<Int>()
        assertFalse(state.onNetwork(null))
        assertFalse(state.onNetwork(10))
        assertFalse(state.onNetwork(10))
    }

    @Test fun handlesSwitchAndRecoveryWithSameInterface() {
        val state = UpstreamChanges<Int>()
        state.onNetwork(10)
        assertTrue(state.onNetwork(11))
        assertFalse(state.onNetwork(null))
        assertFalse(state.onNetwork(null))
        assertTrue(state.onNetwork(11))
        assertFalse(state.onNetwork(11))
    }
}
