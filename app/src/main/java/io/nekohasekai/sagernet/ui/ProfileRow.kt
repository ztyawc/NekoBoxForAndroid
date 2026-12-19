package io.nekohasekai.sagernet.ui

import android.content.res.ColorStateList
import android.text.format.Formatter
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.core.widget.ImageViewCompat
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.databinding.LayoutProfileBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.getColour
import moe.matsuri.nb4a.Protocols
import moe.matsuri.nb4a.proxy.config.CustomNodes
import moe.matsuri.nb4a.proxy.config.icon

internal class ProfileRow(private val binding: LayoutProfileBinding) {
    private val context = binding.root.context
    private val accent = context.getColorAttr(R.attr.dashboardAccent)
    private val muted = context.getColour(R.color.dashboard_muted)
    private val surface = context.getColour(R.color.dashboard_surface)
    private val selectedSurface = ColorUtils.blendARGB(surface, accent, 0.09f)
    private val warning = context.getColour(R.color.dashboard_warning)

    fun bind(profile: ProxyEntity, group: String?, selected: Boolean, starred: Boolean,
             picker: Boolean, compact: Boolean, showAddress: Boolean) = with(binding) {
        val name = profile.displayName()
        row.minimumHeight = dp2px(if (compact) 52 else 68)
        root.isSelected = selected
        root.setCardBackgroundColor(if (selected) selectedSurface else surface)
        selectedView.isVisible = true
        selectedView.isSelected = selected
        selectedView.setImageResource(if (selected) R.drawable.ic_dashboard_checked else 0)
        profileName.text = name
        profileName.setTextColor(if (selected) accent else context.getColour(R.color.dashboard_text))
        val protocol = CustomNodes.kind(profile.configBean)
        profileType.isVisible = !compact
        profileType.compoundDrawablePadding = dp2px(4)
        profileType.setCompoundDrawablesRelativeWithIntrinsicBounds(protocol?.icon() ?: 0, 0, 0, 0)
        profileType.text = listOfNotNull(group, profile.displayType()).joinToString(" · ")
        profileAddress.isVisible = showAddress && profile.requireBean().name.isNotBlank()
        profileAddress.text = if (profileAddress.isVisible) profile.displayAddress() else null
        bindTraffic(profile.tx, profile.rx, compact)

        profileStatus.isVisible = profile.status > 0
        profileStatus.text = when (profile.status) {
            1 -> context.getString(R.string.available, profile.ping)
            2 -> profile.error ?: context.getString(R.string.unavailable)
            3 -> {
                val raw = profile.error.orEmpty()
                Protocols.genFriendlyMsg(raw).takeIf { it != raw } ?: context.getString(R.string.unavailable)
            }
            else -> null
        }
        profileStatus.setTextColor(when {
            profile.status != 1 -> warning
            profile.ping >= 300 -> warning
            else -> context.getColour(R.color.dashboard_success)
        })
        profileStatus.setCompoundDrawablesRelativeWithIntrinsicBounds(
            if (profile.status > 1) R.drawable.ic_dashboard_warning else 0, 0, 0, 0
        )
        favorite.isVisible = !picker
        favorite.setImageResource(if (starred) R.drawable.ic_dashboard_starred else R.drawable.ic_dashboard_star)
        ImageViewCompat.setImageTintList(favorite, ColorStateList.valueOf(if (starred) accent else muted))
        favorite.contentDescription = context.getString(
            if (starred) R.string.dashboard_unstar else R.string.dashboard_star, name
        )
        edit.isVisible = !picker
        edit.setImageResource(R.drawable.ic_baseline_more_vert_24)
        edit.contentDescription = context.getString(R.string.dashboard_node_options, name)
    }

    fun bindTraffic(tx: Long, rx: Long, compact: Boolean) = with(binding.trafficText) {
        isVisible = !compact && (tx > 0 || rx > 0)
        if (isVisible) text = context.getString(
            R.string.traffic, Formatter.formatShortFileSize(context, tx), Formatter.formatShortFileSize(context, rx)
        )
    }
}
