package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.os.Bundle
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.Toolbar
import androidx.core.view.*
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.databinding.LayoutGroupItemBinding
import io.nekohasekai.sagernet.fmt.toUniversalLink
import io.nekohasekai.sagernet.group.GroupUpdater
import io.nekohasekai.sagernet.group.SubscriptionHistory
import io.nekohasekai.sagernet.group.SubscriptionUsage
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.widget.ListListener
import io.nekohasekai.sagernet.widget.QRCodeDialog
import io.nekohasekai.sagernet.widget.UndoSnackbarManager
import java.util.Date

class GroupFragment : ToolbarFragment(R.layout.layout_group),
    Toolbar.OnMenuItemClickListener {

    lateinit var activity: MainActivity
    lateinit var groupListView: RecyclerView
    lateinit var layoutManager: LinearLayoutManager
    lateinit var groupAdapter: GroupAdapter
    lateinit var undoManager: UndoSnackbarManager<ProxyGroup>

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        activity = requireActivity() as MainActivity

        ViewCompat.setOnApplyWindowInsetsListener(view, ListListener)
        toolbar.setTitle(R.string.menu_group)
        toolbar.inflateMenu(R.menu.add_group_menu)
        toolbar.setOnMenuItemClickListener(this)

        groupListView = view.findViewById(R.id.group_list)
        layoutManager = FixedLinearLayoutManager(groupListView)
        groupListView.layoutManager = layoutManager
        groupAdapter = GroupAdapter()
        GroupManager.addListener(groupAdapter)
        groupListView.adapter = groupAdapter

        undoManager = UndoSnackbarManager(activity, groupAdapter)

        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.START
        ) {
            override fun getSwipeDirs(
                recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder
            ): Int {
                val proxyGroup = (viewHolder as GroupHolder).proxyGroup
                if (proxyGroup.ungrouped || proxyGroup.id in GroupUpdater.updating) {
                    return 0
                }
                return super.getSwipeDirs(recyclerView, viewHolder)
            }

            override fun getDragDirs(
                recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder
            ): Int {
                val proxyGroup = (viewHolder as GroupHolder).proxyGroup
                if (proxyGroup.ungrouped || proxyGroup.id in GroupUpdater.updating) {
                    return 0
                }
                return super.getDragDirs(recyclerView, viewHolder)
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val index = viewHolder.bindingAdapterPosition
                if (index == RecyclerView.NO_POSITION) return
                groupAdapter.remove(index)
                undoManager.remove(index to (viewHolder as GroupHolder).proxyGroup)
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder,
            ): Boolean {
                groupAdapter.move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
                return true
            }

            override fun clearView(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) {
                super.clearView(recyclerView, viewHolder)
                groupAdapter.commitMove()
            }
        }).attachToRecyclerView(groupListView)

    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_new_group -> {
                startActivity(Intent(context, GroupSettingsActivity::class.java))
            }

            R.id.action_update_all -> {
                MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm)
                    .setMessage(R.string.update_all_subscription)
                    .setPositiveButton(R.string.yes) { _, _ ->
                        SagerDatabase.groupDao.allGroups()
                            .filter { it.type == GroupType.SUBSCRIPTION }
                            .forEach {
                                GroupUpdater.startUpdate(it, true)
                            }
                    }
                    .setNegativeButton(R.string.no, null)
                    .show()
            }
        }
        return true
    }

    private var exportGroupId = 0L

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong("exportGroup", exportGroupId)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        exportGroupId = savedInstanceState?.getLong("exportGroup") ?: 0L
    }

    private val exportProfiles =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { data ->
            val id = exportGroupId
            if (data != null && id > 0L) {
                runOnDefaultDispatcher {
                    val profiles = SagerDatabase.proxyDao.getByGroup(id)
                    val links = profiles.joinToString("\n") { it.toStdLink(compact = true) }
                    try {
                        (requireActivity() as MainActivity).contentResolver.openOutputStream(
                            data
                        )!!.bufferedWriter().use {
                            it.write(links)
                        }
                        onMainDispatcher {
                            snackbar(getString(R.string.action_export_msg)).show()
                        }
                    } catch (e: Exception) {
                        Logs.w(e)
                        onMainDispatcher {
                            snackbar(e.readableMessage).show()
                        }
                    }

                }
            }
        }

    inner class GroupAdapter : RecyclerView.Adapter<GroupHolder>(),
        GroupManager.Listener,
        UndoSnackbarManager.Interface<ProxyGroup> {

        val groupList = ArrayList<ProxyGroup>()

        private var counts = emptyMap<Long, Long>()
        private val removing = mutableSetOf<Long>()

        suspend fun reload() {
            val groups = SagerDatabase.groupDao.allGroups()
            val sizes = SagerDatabase.proxyDao.groupCounts().associate { it.groupId to it.size }
            onMainDispatcher {
                if (view == null) return@onMainDispatcher
                counts = sizes
                groupList.clear()
                groups.filterTo(groupList) {
                    it.id !in removing && (!it.ungrouped || groups.size == 1 || (sizes[it.id] ?: 0) > 0)
                }
                notifyDataSetChanged()
            }
        }

        init {
            setHasStableIds(true)

            runOnDefaultDispatcher {
                reload()
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GroupHolder {
            return GroupHolder(LayoutGroupItemBinding.inflate(layoutInflater, parent, false))
        }

        override fun onBindViewHolder(holder: GroupHolder, position: Int) {
            val group = groupList[position]
            holder.bind(group, counts[group.id] ?: 0L)
        }

        override fun getItemCount(): Int {
            return groupList.size
        }

        override fun getItemId(position: Int): Long {
            return groupList[position].id
        }

        private val updated = mutableMapOf<Long, Long>()

        fun move(from: Int, to: Int) {
            if (from !in groupList.indices || to !in groupList.indices || from == to) return
            val first = groupList[from]
            var previousOrder = first.userOrder
            val step = if (from < to) 1 else -1
            val range = if (from < to) from until to else from downTo (to + 1)
            for (i in range) {
                val next = groupList[i + step]
                val order = next.userOrder
                next.userOrder = previousOrder
                previousOrder = order
                groupList[i] = next
                updated[next.id] = next.userOrder
            }
            first.userOrder = previousOrder
            groupList[to] = first
            updated[first.id] = first.userOrder
            notifyItemMoved(from, to)
        }

        fun commitMove() {
            if (updated.isEmpty()) return
            val moves = updated.toMap()
            updated.clear()
            runOnDefaultDispatcher {
                SagerDatabase.instance.runInTransaction {
                    for ((id, order) in moves) SagerDatabase.groupDao.updatePosition(id, order)
                }
            }
        }

        fun remove(index: Int) {
            removing.add(groupList.removeAt(index).id)
            notifyItemRemoved(index)
        }

        override fun undo(actions: List<Pair<Int, ProxyGroup>>) {
            for ((index, item) in actions) {
                removing.remove(item.id)
                val position = index.coerceAtMost(groupList.size)
                groupList.add(position, item)
                notifyItemInserted(position)
            }
        }

        override fun commit(actions: List<Pair<Int, ProxyGroup>>) {
            val groups = actions.map { it.second }
            runOnDefaultDispatcher {
                GroupManager.deleteGroup(groups)
                reload()
            }
        }

        override suspend fun groupAdd(group: ProxyGroup) {
            reload()
            if (group.type == GroupType.SUBSCRIPTION) GroupUpdater.startUpdate(group, true)
        }

        override suspend fun groupRemoved(groupId: Long) = reload()

        override suspend fun groupUpdated(group: ProxyGroup) = reload()

        override suspend fun groupUpdated(groupId: Long) {
            if (groupId !in GroupUpdater.updating) {
                reload()
                return
            }
            onMainDispatcher {
                val index = groupList.indexOfFirst { it.id == groupId }
                if (index >= 0) notifyItemChanged(index)
            }
        }
    }

    override fun onDestroyView() {
        if (::groupAdapter.isInitialized) {
            GroupManager.removeListener(groupAdapter)
        }

        super.onDestroyView()

        if (!::undoManager.isInitialized) return
        undoManager.flush()
    }

    inner class GroupHolder(private val binding: LayoutGroupItemBinding) :
        RecyclerView.ViewHolder(binding.root) {

        lateinit var proxyGroup: ProxyGroup
        val groupName = binding.groupName
        val groupStatus = binding.groupStatus
        val groupTraffic = binding.groupTraffic
        val groupUser = binding.groupUser
        val editButton = binding.edit
        val optionsButton = binding.options
        val updateButton = binding.groupUpdate
        val subscriptionUpdateProgress = binding.subscriptionUpdateProgress

        private fun onGroupAction(item: MenuItem, group: ProxyGroup): Boolean {

            fun export(link: String) {
                val success = SagerNet.trySetPrimaryClip(link)
                activity.snackbar(if (success) R.string.action_export_msg else R.string.action_export_err)
                    .show()
            }

            when (item.itemId) {
                R.id.action_universal_qr -> {
                    QRCodeDialog(
                        group.toUniversalLink(), group.displayName()
                    ).showAllowingStateLoss(parentFragmentManager)
                }

                R.id.action_universal_clipboard -> {
                    export(group.toUniversalLink())
                }

                R.id.action_export_clipboard -> {
                    runOnDefaultDispatcher {
                        val profiles = SagerDatabase.proxyDao.getByGroup(group.id)
                        val links = profiles.joinToString("\n") { it.toStdLink(compact = true) }
                        onMainDispatcher {
                            SagerNet.trySetPrimaryClip(links)
                            snackbar(getString(R.string.copy_toast_msg)).show()
                        }
                    }
                }

                R.id.action_export_file -> {
                    exportGroupId = group.id
                    startFilesForResult(exportProfiles, "profiles_${group.displayName()}.txt")
                }

                R.id.action_undo_subscription -> {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.subscription_undo)
                        .setMessage(getString(R.string.subscription_undo_prompt, group.displayName()))
                        .setPositiveButton(R.string.undo) { _, _ ->
                            runOnLifecycleDispatcher {
                                val result = runCatching { SubscriptionHistory.undo(group.id) }
                                onMainDispatcher {
                                    if (!isAdded) return@onMainDispatcher
                                    if (result.isSuccess) snackbar(R.string.subscription_undone).show()
                                    else snackbar(result.exceptionOrNull()!!.readableMessage).show()
                                }
                            }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }

                R.id.action_clear -> {
                    MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm)
                        .setMessage(R.string.clear_profiles_message)
                        .setPositiveButton(R.string.yes) { _, _ ->
                            runOnDefaultDispatcher {
                                GroupManager.clearGroup(group.id)
                            }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }

            return true
        }


        fun bind(group: ProxyGroup, count: Long) {
            proxyGroup = group

            itemView.setOnClickListener {
                DataStore.selectedGroup = group.id
                activity.displayFragmentWithId(R.id.nav_configuration)
            }
            groupName.text = proxyGroup.displayName()

            editButton.setOnClickListener {
                startActivity(Intent(it.context, GroupSettingsActivity::class.java).apply {
                    putExtra(GroupSettingsActivity.EXTRA_GROUP_ID, group.id)
                })
            }

            updateButton.setOnClickListener {
                GroupUpdater.startUpdate(proxyGroup, true)
            }

            optionsButton.setOnClickListener {
                val popup = PopupMenu(requireContext(), it)
                popup.menuInflater.inflate(R.menu.group_action_menu, popup.menu)

                if (proxyGroup.type != GroupType.SUBSCRIPTION) {
                    popup.menu.removeItem(R.id.action_share_subscription)
                }
                popup.menu.findItem(R.id.action_clear).isEnabled = group.id !in GroupUpdater.updating
                popup.menu.findItem(R.id.action_undo_subscription).isVisible =
                    proxyGroup.type == GroupType.SUBSCRIPTION && proxyGroup.id !in GroupUpdater.updating &&
                        SagerDatabase.snapshots.exists(proxyGroup.id)
                popup.setOnMenuItemClickListener { item -> onGroupAction(item, group) }
                popup.show()
            }

            val updating = group.id in GroupUpdater.updating
            val failed = !updating && group.id in GroupUpdater.failed
            val progress = GroupUpdater.progress[group.id]
            subscriptionUpdateProgress.isGone = true
            if (updating) {
                subscriptionUpdateProgress.isIndeterminate = progress == null
                if (progress != null) {
                    subscriptionUpdateProgress.max = progress.max
                    subscriptionUpdateProgress.progress = progress.progress
                }
                subscriptionUpdateProgress.isVisible = true
            }
            editButton.isVisible = !updating && !group.ungrouped
            updateButton.isVisible = !updating
            updateButton.setText(if (failed) R.string.dashboard_retry else R.string.group_update)
            val sub = group.subscription
            val now = System.currentTimeMillis()
            val updated = (sub?.lastUpdated ?: 0) * 1000L
            val summary = getString(R.string.dashboard_node_count, count)
            groupStatus.text = when {
                sub == null -> summary
                updated <= 0 -> "$summary · ${getString(R.string.group_status_empty_subscription)}"
                else -> getString(R.string.dashboard_last_update, summary,
                    DateUtils.getRelativeTimeSpanString(updated, now, DateUtils.MINUTE_IN_MILLIS))
            }
            groupUser.text = sub?.username
            groupUser.isVisible = !sub?.username.isNullOrBlank()
            binding.subscriptionDetails.isVisible = sub != null
            binding.groupQuota.isGone = true
            if (sub == null) return

            val usage = SubscriptionUsage.parse(sub.subscriptionUserinfo,
                sub.bytesUsed ?: 0L, sub.bytesRemaining ?: 0L, sub.expiryDate ?: 0)
            val muted = itemView.context.getColour(R.color.dashboard_muted)
            val warning = itemView.context.getColour(R.color.dashboard_warning)
            usage.percent?.let { percent ->
                binding.groupQuota.setIndicatorColor(if (percent >= 90) warning
                    else itemView.context.getColorAttr(R.attr.dashboardAccent))
                binding.groupQuota.progress = percent
                binding.groupQuota.isVisible = true
            }
            fun bytes(value: Long) = Formatter.formatShortFileSize(itemView.context, value)
            groupTraffic.text = when {
                usage.used == null && usage.total != null -> getString(R.string.dashboard_traffic_total, bytes(usage.total))
                usage.used == null -> getString(R.string.dashboard_traffic_unknown)
                usage.remaining == null -> getString(R.string.subscription_used, bytes(usage.used))
                else -> getString(R.string.subscription_traffic, bytes(usage.used), bytes(usage.remaining))
            }
            groupTraffic.setTextColor(if (usage.remaining == 0L) warning else itemView.context.getColour(R.color.dashboard_text))
            val expiry = usage.expires
            binding.groupExpiry.isVisible = expiry != null
            if (expiry != null) {
                val date = DateFormat.getMediumDateFormat(itemView.context).format(Date(expiry))
                binding.groupExpiry.text = getString(
                    if (expiry <= now) R.string.dashboard_expired else R.string.dashboard_expires, date
                )
                binding.groupExpiry.setTextColor(if (expiry <= now) warning else muted)
            }
            binding.groupUpdateState.isVisible = updating || failed
            binding.groupUpdateState.setText(if (failed) R.string.dashboard_update_failed else R.string.dashboard_updating)
            binding.groupUpdateState.setTextColor(if (failed) warning else muted)
        }
    }
}
