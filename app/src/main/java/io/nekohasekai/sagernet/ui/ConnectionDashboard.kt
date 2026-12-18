package io.nekohasekai.sagernet.ui

import android.content.res.ColorStateList
import android.text.format.Formatter
import android.view.View
import android.widget.ImageButton
import androidx.core.graphics.ColorUtils
import androidx.core.widget.ImageViewCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.lifecycleScope
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.BaseService.State
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutConnectionPanelBinding
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.getColour
import io.nekohasekai.sagernet.ktx.onIoDispatcher
import io.nekohasekai.sagernet.ktx.readableMessage
import io.nekohasekai.sagernet.utils.ConnectionIssue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The service session outlives a tab. Speed samples never invalidate the node list. */
internal class ConnectionDashboard(private val activity: MainActivity) {
    private val status = MutableLiveData<Unit>()
    private val speeds = MutableLiveData<Pair<String, String>>()
    private var lookup: Job? = null
    private var checkJob: Job? = null
    private var testResult: String? = null
    private var failed = false
    private var name: String? = null
    private var description: String? = null
    private var state = State.Idle
    private var profileId = 0L
    private var vpn = true
    private val accent = activity.getColorAttr(R.attr.dashboardAccent)
    private val surface = activity.getColour(R.color.dashboard_surface)
    private val tint = ColorUtils.blendARGB(surface, accent, 0.10f)
    private val muted = activity.getColour(R.color.dashboard_muted)

    private fun stateLabel() = activity.getString(when (state) {
        State.Connecting -> R.string.connecting
        State.Connected -> R.string.dashboard_connected
        State.Stopping -> R.string.stopping
        State.Idle -> R.string.dashboard_loading
        State.Stopped -> R.string.not_connected
    })

    fun refresh(message: String? = null) {
        val next = DataStore.serviceState
        val selected = DataStore.selectedProxy
        val id = if (next.connected) DataStore.currentProfile else selected
        if (next != state || id != profileId || message != null || speeds.value == null) {
            checkJob?.cancel()
            checkJob = null
            testResult = message?.let { errorLabel(it) }
            failed = message != null
            name = null
            description = null
            profileId = id
            state = next
            updateSpeed(null, null)
        }
        vpn = DataStore.serviceMode == Key.MODE_VPN
        status.value = Unit
        lookup?.cancel()
        lookup = activity.lifecycleScope.launch {
            val node = onIoDispatcher {
                val profile = ProfileManager.getProfile(id) ?: return@onIoDispatcher null
                val group = SagerDatabase.groupDao.getById(profile.groupId)?.displayName()
                profile.displayName() to listOfNotNull(group, profile.displayType()).joinToString(" · ")
            }
            name = node?.first
            description = node?.second
            lookup = null
            status.value = Unit
        }
    }

    private fun errorLabel(error: String) = activity.getString(when (ConnectionIssue.classify(error)) {
        ConnectionIssue.DNS -> R.string.diagnostic_dns
        ConnectionIssue.TLS -> R.string.diagnostic_tls
        ConnectionIssue.CERTIFICATE -> R.string.diagnostic_certificate
        ConnectionIssue.AUTHENTICATION -> R.string.diagnostic_auth
        ConnectionIssue.REFUSED -> R.string.connection_test_refused
        ConnectionIssue.TIMEOUT -> R.string.connection_test_timeout
        ConnectionIssue.OFFLINE -> R.string.connection_test_unreachable
        else -> R.string.dashboard_check_failed
    })

    private fun checkConnection() {
        if (!state.connected || checkJob != null) return
        failed = false
        testResult = activity.getString(R.string.connection_test_testing)
        checkJob = activity.lifecycleScope.launch {
            try {
                val elapsed = onIoDispatcher { activity.urlTest() }
                testResult = activity.getString(
                    if (DataStore.connectionTestURL.startsWith("https://")) R.string.connection_test_available
                    else R.string.connection_test_available_http, elapsed
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                failed = true
                testResult = errorLabel(e.readableMessage)
                activity.snackbar(testResult!!).setAction(R.string.menu_log) {
                    activity.displayFragmentWithId(R.id.nav_logcat)
                }.show()
            }
            checkJob = null
            status.value = Unit
        }
        status.value = Unit
    }

    fun updateSpeed(tx: Long?, rx: Long?) {
        fun format(rate: Long?) = if (rate != null && state.connected)
            activity.getString(R.string.speed, Formatter.formatShortFileSize(activity, rate))
        else "—"
        speeds.value = format(rx) to format(tx)
    }

    private fun renderPower(button: ImageButton, compact: Boolean) {
        button.isEnabled = state.canStop || state == State.Stopped
        button.alpha = if (button.isEnabled) 1f else 0.5f
        button.contentDescription = activity.getString(if (state.canStop) R.string.stop else R.string.connect)
        if (!compact) {
            button.backgroundTintList = ColorStateList.valueOf(if (state.canStop) accent else surface)
            ImageViewCompat.setImageTintList(button, ColorStateList.valueOf(
                if (state.canStop) activity.getColour(R.color.dashboard_on_accent) else accent
            ))
        }
    }

    fun bindCompact() = with(activity.binding) {
        compactPower.setOnClickListener { activity.toggleService() }
        compactStatus.setOnClickListener { checkConnection() }
        fun render() {
            renderPower(compactPower, true)
            val sample = speeds.value
            compactStatus.text = testResult ?: if (state.connected && sample != null)
                "↓ ${sample.first}    ↑ ${sample.second}" else stateLabel()
        }
        status.observe(activity) { render() }
        speeds.observe(activity) { if (compactControls.visibility == View.VISIBLE) render() }
    }

    fun bind(owner: LifecycleOwner, panel: LayoutConnectionPanelBinding) = with(panel) {
        power.setOnClickListener { activity.toggleService() }
        check.setOnClickListener {
            if (state.connected) checkConnection() else activity.displayFragmentWithId(R.id.nav_logcat)
        }
        this@ConnectionDashboard.status.observe(owner) {
            renderPower(power, false)
            root.setCardBackgroundColor(if (failed) activity.getColour(R.color.dashboard_warning_tint) else tint)
            val mode = activity.getString(if (vpn) R.string.service_mode_vpn else R.string.service_mode_proxy)
            status.text = "●  ${stateLabel()}  ·  $mode"
            status.setTextColor(when {
                failed -> activity.getColour(R.color.dashboard_warning)
                state.connected -> activity.getColour(R.color.dashboard_success)
                else -> muted
            })
            activeProfile.text = name ?: activity.getString(
                if (profileId > 0 && lookup != null) R.string.dashboard_loading else R.string.profile_empty
            )
            detail.text = testResult ?: description ?: activity.getString(R.string.dashboard_select_hint)
            detail.setTextColor(if (failed) activity.getColour(R.color.dashboard_warning) else muted)
            check.isEnabled = checkJob == null
            check.setText(when {
                !state.connected -> R.string.menu_log
                failed -> R.string.dashboard_retry
                else -> R.string.dashboard_check
            })
        }
        speeds.observe(owner) { (down, up) ->
            download.text = "↓ $down"
            upload.text = "↑ $up"
            download.contentDescription = activity.getString(R.string.dashboard_download, down)
            upload.contentDescription = activity.getString(R.string.dashboard_upload, up)
        }
    }
}
