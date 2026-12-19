package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.SpannableStringBuilder
import android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
import android.text.style.ForegroundColorSpan
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.core.net.toUri
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceDataStore
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import io.nekohasekai.sagernet.GroupOrder
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.TrafficData
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProfileIndex
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProfileMarks
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.database.preference.OnPreferenceDataStoreChangeListener
import io.nekohasekai.sagernet.databinding.LayoutConnectionPanelBinding
import io.nekohasekai.sagernet.databinding.LayoutProfileBinding
import io.nekohasekai.sagernet.databinding.LayoutProfileListBinding
import io.nekohasekai.sagernet.databinding.LayoutProgressListBinding
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.toUniversalLink
import io.nekohasekai.sagernet.group.GroupUpdater
import io.nekohasekai.sagernet.group.RawUpdater
import io.nekohasekai.sagernet.ktx.FixedLinearLayoutManager
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.SubscriptionFoundException
import io.nekohasekai.sagernet.ktx.alert
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.getColour
import io.nekohasekai.sagernet.ktx.onIoDispatcher
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.readableMessage
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ktx.runOnLifecycleDispatcher
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.ktx.scrollTo
import io.nekohasekai.sagernet.ktx.showAllowingStateLoss
import io.nekohasekai.sagernet.ktx.snackbar
import io.nekohasekai.sagernet.ktx.startFilesForResult
import io.nekohasekai.sagernet.ktx.tryToShow
import io.nekohasekai.sagernet.ui.profile.ChainSettingsActivity
import io.nekohasekai.sagernet.ui.profile.HttpSettingsActivity
import io.nekohasekai.sagernet.ui.profile.HysteriaSettingsActivity
import io.nekohasekai.sagernet.ui.profile.MieruSettingsActivity
import io.nekohasekai.sagernet.ui.profile.NaiveSettingsActivity
import io.nekohasekai.sagernet.ui.profile.SSHSettingsActivity
import io.nekohasekai.sagernet.ui.profile.ShadowsocksSettingsActivity
import io.nekohasekai.sagernet.ui.profile.SocksSettingsActivity
import io.nekohasekai.sagernet.ui.profile.TrojanGoSettingsActivity
import io.nekohasekai.sagernet.ui.profile.TrojanSettingsActivity
import io.nekohasekai.sagernet.ui.profile.TuicSettingsActivity
import io.nekohasekai.sagernet.ui.profile.VMessSettingsActivity
import io.nekohasekai.sagernet.ui.profile.WireGuardSettingsActivity
import io.nekohasekai.sagernet.widget.QRCodeDialog
import io.nekohasekai.sagernet.widget.UndoSnackbarManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import moe.matsuri.nb4a.Protocols
import moe.matsuri.nb4a.Protocols.getProtocolColor
import moe.matsuri.nb4a.proxy.anytls.AnyTLSSettingsActivity
import moe.matsuri.nb4a.proxy.config.ConfigSettingActivity
import moe.matsuri.nb4a.proxy.config.CustomNodeActivity
import moe.matsuri.nb4a.proxy.config.CustomNodes.Kind
import moe.matsuri.nb4a.proxy.shadowtls.ShadowTLSSettingsActivity
import moe.matsuri.nb4a.ui.ConnectionTestNotification
import okhttp3.internal.closeQuietly
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream

class ConfigurationFragment() : ToolbarFragment(R.layout.layout_group_list),
    PopupMenu.OnMenuItemClickListener,
    Toolbar.OnMenuItemClickListener,
    SearchView.OnQueryTextListener,
    OnPreferenceDataStoreChangeListener {

    constructor(select: Boolean, selectedItem: ProxyEntity?, titleRes: Int) : this() {
        arguments = Bundle().apply {
            putBoolean("select", select)
            putParcelable("selectedItem", selectedItem)
            putInt("titleRes", titleRes)
        }
    }

    private val select get() = arguments?.getBoolean("select") == true
    private val selectedItem get() = arguments?.getParcelable<ProxyEntity>("selectedItem")
    private val titleRes get() = requireArguments().getInt("titleRes")

    interface SelectCallback {
        fun returnProfile(profileId: Long)
    }

    lateinit var adapter: GroupPagerAdapter
    lateinit var tabLayout: TabLayout
    lateinit var groupPager: ViewPager2

    private enum class Filter(val title: Int, val pageId: Long) {
        GROUP(R.string.dashboard_all, 0L),
        FAVORITES(R.string.dashboard_favorites, -2L),
        RECENT(R.string.dashboard_recent, -3L)
    }

    private var filter = Filter.GROUP
    private var query = ""
    private var favorites: Set<Long> = emptySet()
    private var selectedId = 0L
    private lateinit var filters: TabLayout
    private var mediator: TabLayoutMediator? = null
    private val alwaysShowAddress by lazy { DataStore.alwaysShowAddress }
    private val compact by lazy { !select && DataStore.configurationStore.getBoolean("compactNodes", false) }

    private fun pages() = childFragmentManager.fragments.filterIsInstance<GroupFragment>()
        .filter { it.view != null }

    fun getCurrentGroupFragment(): GroupFragment? {
        if (groupPager.currentItem !in 0 until adapter.itemCount) return null
        val id = adapter.getItemId(groupPager.currentItem)
        return childFragmentManager.findFragmentByTag("f$id") as? GroupFragment
    }

    private val updateSelectedCallback = object : ViewPager2.OnPageChangeCallback() {
        override fun onPageSelected(position: Int) {
            if (!select && filter == Filter.GROUP) adapter.groupList.getOrNull(position)?.let {
                if (DataStore.selectedGroup != it.id) DataStore.selectedGroup = it.id
            }
        }
    }

    private fun updateMenu() {
        if (select) return
        val groupActions = filter == Filter.GROUP && query.isBlank()
        for (id in listOf(R.id.action_update_subscription, R.id.action_clear_traffic_statistics,
            R.id.action_connection_test_clear_results, R.id.action_connection_test_delete_unavailable,
            R.id.action_remove_duplicate, R.id.action_order)) {
            toolbar.menu.findItem(id)?.isVisible = groupActions
        }
    }

    override fun onQueryTextChange(query: String): Boolean {
        this.query = query.trim()
        pages().forEach { it.adapter?.filterRows() }
        updateMenu()
        return true
    }

    override fun onQueryTextSubmit(query: String) = true

    fun showConnectionPanel() {
        view?.findViewById<AppBarLayout>(R.id.node_header)?.setExpanded(true, true)
    }

    internal fun showTraffic(data: TrafficData) {
        if (view == null || compact || data.id <= 0) return
        val page = getCurrentGroupFragment() ?: return
        if (page.view == null) return
        val row = page.configurationListView.findViewHolderForItemId(data.id)
        (row as? GroupFragment.ConfigurationHolder)?.updateTraffic(data)
    }

    override fun onBackPressed(): Boolean {
        val search = toolbar.menu.findItem(R.id.action_search)?.actionView as? SearchView
        if (search != null && !search.isIconified) {
            search.setQuery("", false)
            search.isIconified = true
            return true
        }
        if (filter == Filter.GROUP) return false
        filters.getTabAt(0)?.select()
        return true
    }

    private fun changeFilter(next: Filter) {
        if (filter == next) return
        filter = next
        updateMenu()
        adapter.showPages()
    }

    private fun toggleFavorite(id: Long) {
        viewLifecycleOwner.lifecycleScope.launch {
            favorites = onIoDispatcher { ProfileMarks.toggle(id) }
            pages().forEach { page ->
                if (page.proxyGroup.id == Filter.FAVORITES.pageId) page.adapter?.reloadProfiles()
                else page.adapter?.refreshRow(id)
            }
        }
    }

    internal fun selectionChanged() {
        if (select || view == null) return
        val previous = selectedId
        selectedId = DataStore.selectedProxy
        pages().forEach { page ->
            page.adapter?.refreshRow(previous)
            page.adapter?.refreshRow(selectedId)
            if (page.proxyGroup.id == Filter.RECENT.pageId && DataStore.serviceState.connected) {
                page.adapter?.reloadProfiles()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("filter", filter.ordinal)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        if (!select) {
            toolbar.inflateMenu(R.menu.add_profile_menu)
            toolbar.setOnMenuItemClickListener(this)
        } else {
            toolbar.setTitle(titleRes)
            toolbar.setNavigationIcon(R.drawable.ic_navigation_close)
            toolbar.setNavigationOnClickListener {
                requireActivity().finish()
            }
        }

        val searchView = toolbar.menu.findItem(R.id.action_search)?.actionView as? SearchView
        searchView?.setOnQueryTextListener(this)
        searchView?.maxWidth = Int.MAX_VALUE
        searchView?.setOnQueryTextFocusChangeListener { _, focused ->
            if (focused) view.findViewById<AppBarLayout>(R.id.node_header).setExpanded(false, true)
        }
        selectedId = selectedItem?.id ?: DataStore.selectedProxy
        favorites = if (select) emptySet() else ProfileMarks.favorites()
        val panel = view.findViewById<View>(R.id.connection_panel)
        panel.isGone = select
        view.findViewById<View>(R.id.node_filters).isGone = select
        filters = view.findViewById(R.id.filter_tab)
        if (!select) {
            filter = Filter.entries.getOrNull(savedInstanceState?.getInt("filter") ?: 0) ?: Filter.GROUP
            val dashboard = (requireActivity() as MainActivity).dashboard
            dashboard.refresh()
            dashboard.bind(viewLifecycleOwner, LayoutConnectionPanelBinding.bind(panel))
            Filter.entries.forEach { filters.addTab(filters.newTab().setText(it.title), it == filter) }
            filters.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab) = changeFilter(Filter.entries[tab.position])
                override fun onTabUnselected(tab: TabLayout.Tab) = Unit
                override fun onTabReselected(tab: TabLayout.Tab) = Unit
            })
            view.findViewById<View>(R.id.quick_test).setOnClickListener { anchor ->
                val popup = PopupMenu(requireContext(), anchor)
                popup.menu.add(0, R.id.action_connection_tcp_ping, 0, R.string.connection_test_tcp_ping)
                popup.menu.add(0, R.id.action_connection_url_test, 1, R.string.connection_test_url_test)
                popup.setOnMenuItemClickListener(this)
                popup.show()
            }
            updateMenu()
        }

        groupPager = view.findViewById(R.id.group_pager)
        tabLayout = view.findViewById(R.id.group_tab)
        adapter = GroupPagerAdapter()
        ProfileManager.addListener(adapter)
        GroupManager.addListener(adapter)

        groupPager.adapter = adapter
        groupPager.offscreenPageLimit = 2

        mediator = TabLayoutMediator(tabLayout, groupPager) { tab, position ->
            if (filter == Filter.GROUP && adapter.groupList.size > position) {
                tab.text = adapter.groupList[position].displayName()
            }
            tab.view.setOnLongClickListener { // clear toast
                true
            }
        }.also { it.attach() }
        adapter.reload()

        toolbar.setOnClickListener {
            showConnectionPanel()
            val fragment = getCurrentGroupFragment()

            if (fragment?.adapter != null) {
                val selectedProxy = selectedItem?.id ?: DataStore.selectedProxy
                val selectedProfileIndex =
                    fragment.adapter!!.configurationIdList.indexOf(selectedProxy)
                if (selectedProfileIndex != -1) {
                    val layoutManager = fragment.layoutManager
                    val first = layoutManager.findFirstVisibleItemPosition()
                    val last = layoutManager.findLastVisibleItemPosition()

                    if (selectedProfileIndex !in first..last) {
                        fragment.configurationListView.scrollTo(selectedProfileIndex, true)
                        return@setOnClickListener
                    }

                }

                fragment.configurationListView.scrollTo(0)
            }

        }

        DataStore.profileCacheStore.registerChangeListener(this)
    }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        runOnMainDispatcher {
            // editingGroup
            if (key == Key.PROFILE_GROUP) {
                val targetId = DataStore.editingGroup
                if (view == null) return@runOnMainDispatcher
                if (targetId > 0 && (targetId != DataStore.selectedGroup || filter != Filter.GROUP)) {
                    filters.getTabAt(0)?.select()
                    DataStore.selectedGroup = targetId
                    val targetIndex = adapter.groupList.indexOfFirst { it.id == targetId }
                    if (targetIndex >= 0) {
                        groupPager.setCurrentItem(targetIndex, false)
                    } else {
                        adapter.reload()
                    }
                }
            }
        }
    }

    override fun onDestroyView() {
        mediator?.detach()
        mediator = null
        groupPager.unregisterOnPageChangeCallback(updateSelectedCallback)
        groupPager.adapter = null
        DataStore.profileCacheStore.unregisterChangeListener(this)

        if (::adapter.isInitialized) {
            GroupManager.removeListener(adapter)
            ProfileManager.removeListener(adapter)
        }

        super.onDestroyView()
    }

    override fun onKeyDown(ketCode: Int, event: KeyEvent): Boolean {
        val fragment = getCurrentGroupFragment()
        fragment?.configurationListView?.apply {
            if (!hasFocus()) requestFocus()
        }
        return super.onKeyDown(ketCode, event)
    }

    private val importFile =
        registerForActivityResult(ActivityResultContracts.GetContent()) { file ->
            if (file != null) runOnDefaultDispatcher {
                try {
                    val fileName =
                        requireContext().contentResolver.query(file, null, null, null, null)
                            ?.use { cursor ->
                                cursor.moveToFirst()
                                cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)
                                    .let(cursor::getString)
                            }
                    val proxies = mutableListOf<AbstractBean>()
                    if (fileName != null && fileName.endsWith(".zip")) {
                        // try parse wireguard zip
                        val zip =
                            ZipInputStream(requireContext().contentResolver.openInputStream(file)!!)
                        while (true) {
                            val entry = zip.nextEntry ?: break
                            if (entry.isDirectory) continue
                            val fileText = zip.bufferedReader().readText()
                            RawUpdater.parseRaw(fileText, entry.name)
                                ?.let { pl -> proxies.addAll(pl) }
                            zip.closeEntry()
                        }
                        zip.closeQuietly()
                    } else {
                        val fileText =
                            requireContext().contentResolver.openInputStream(file)!!.use {
                                it.bufferedReader().readText()
                            }
                        RawUpdater.parseRaw(fileText, fileName ?: "")
                            ?.let { pl -> proxies.addAll(pl) }
                    }
                    if (proxies.isEmpty()) onMainDispatcher {
                        snackbar(getString(R.string.no_proxies_found_in_file)).show()
                    } else import(proxies)
                } catch (e: SubscriptionFoundException) {
                    (requireActivity() as MainActivity).importSubscription(e.link.toUri())
                } catch (e: Exception) {
                    Logs.w(e)
                    onMainDispatcher {
                        snackbar(e.readableMessage).show()
                    }
                }
            }
        }

    suspend fun import(proxies: List<AbstractBean>) {
        val targetId = DataStore.selectedGroupForImport()
        for (proxy in proxies) {
            ProfileManager.createProfile(targetId, proxy)
        }
        onMainDispatcher {
            DataStore.editingGroup = targetId
            snackbar(
                requireContext().resources.getQuantityString(
                    R.plurals.added, proxies.size, proxies.size
                )
            ).show()
        }

    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_scan_qr_code -> {
                startActivity(Intent(context, ScannerActivity::class.java))
            }

            R.id.action_import_clipboard -> {
                val text = SagerNet.getClipboardText()
                if (text.isBlank()) {
                    snackbar(getString(R.string.clipboard_empty)).show()
                } else runOnDefaultDispatcher {
                    try {
                        val proxies = RawUpdater.parseRaw(text)
                        if (proxies.isNullOrEmpty()) onMainDispatcher {
                            snackbar(getString(R.string.no_proxies_found_in_clipboard)).show()
                        } else import(proxies)
                    } catch (e: SubscriptionFoundException) {
                        (requireActivity() as MainActivity).importSubscription(e.link.toUri())
                    } catch (e: Exception) {
                        Logs.w(e)

                        onMainDispatcher {
                            snackbar(e.readableMessage).show()
                        }
                    }
                }
            }

            R.id.action_import_file -> {
                startFilesForResult(importFile, "*/*")
            }

            R.id.action_new_socks -> {
                startActivity(Intent(requireActivity(), SocksSettingsActivity::class.java))
            }

            R.id.action_new_http -> {
                startActivity(Intent(requireActivity(), HttpSettingsActivity::class.java))
            }

            R.id.action_new_ss -> {
                startActivity(Intent(requireActivity(), ShadowsocksSettingsActivity::class.java))
            }

            R.id.action_new_vmess -> {
                startActivity(Intent(requireActivity(), VMessSettingsActivity::class.java))
            }

            R.id.action_new_vless -> {
                startActivity(Intent(requireActivity(), VMessSettingsActivity::class.java).apply {
                    putExtra("vless", true)
                })
            }

            R.id.action_new_trojan -> {
                startActivity(Intent(requireActivity(), TrojanSettingsActivity::class.java))
            }

            R.id.action_new_trojan_go -> {
                startActivity(Intent(requireActivity(), TrojanGoSettingsActivity::class.java))
            }

            R.id.action_new_mieru -> {
                startActivity(Intent(requireActivity(), MieruSettingsActivity::class.java))
            }

            R.id.action_new_naive -> {
                startActivity(Intent(requireActivity(), NaiveSettingsActivity::class.java))
            }

            R.id.action_new_hysteria -> {
                startActivity(Intent(requireActivity(), HysteriaSettingsActivity::class.java))
            }

            R.id.action_new_tuic -> {
                startActivity(Intent(requireActivity(), TuicSettingsActivity::class.java))
            }

            R.id.action_new_ssh -> {
                startActivity(Intent(requireActivity(), SSHSettingsActivity::class.java))
            }

            R.id.action_new_wg -> {
                startActivity(Intent(requireActivity(), WireGuardSettingsActivity::class.java))
            }

            R.id.action_new_shadowtls -> {
                startActivity(Intent(requireActivity(), ShadowTLSSettingsActivity::class.java))
            }

            R.id.action_new_anytls -> {
                startActivity(Intent(requireActivity(), AnyTLSSettingsActivity::class.java))
            }

            R.id.action_new_qy, R.id.action_new_cmcc, R.id.action_new_uu, R.id.action_new_vk -> {
                val kind = when (item.itemId) {
                    R.id.action_new_qy -> Kind.QY
                    R.id.action_new_cmcc -> Kind.CMCC
                    R.id.action_new_uu -> Kind.UU
                    else -> Kind.VK
                }
                startActivity(Intent(requireActivity(), CustomNodeActivity::class.java)
                    .putExtra(CustomNodeActivity.EXTRA_KIND, kind.name))
            }

            R.id.action_new_config -> {
                startActivity(Intent(requireActivity(), ConfigSettingActivity::class.java))
            }

            R.id.action_new_chain -> {
                startActivity(Intent(requireActivity(), ChainSettingsActivity::class.java))
            }

            R.id.action_update_subscription -> {
                val group = DataStore.currentGroup()
                if (group.type != GroupType.SUBSCRIPTION) {
                    snackbar(R.string.group_not_subscription).show()
                    Logs.e("onMenuItemClick: Group(${group.displayName()}) is not subscription")
                } else {
                    runOnLifecycleDispatcher {
                        GroupUpdater.startUpdate(group, true)
                    }
                }
            }

            R.id.action_clear_traffic_statistics, R.id.action_connection_test_clear_results -> {
                val id = DataStore.currentGroupId()
                val clearTraffic = item.itemId == R.id.action_clear_traffic_statistics
                runOnDefaultDispatcher {
                    if (clearTraffic) SagerDatabase.proxyDao.clearTraffic(id)
                    else SagerDatabase.proxyDao.clearTestResults(id)
                    GroupManager.postReload(id)
                }
            }

            R.id.action_connection_test_delete_unavailable -> {
                val groupId = DataStore.currentGroupId()
                runOnLifecycleDispatcher {
                    val profiles = SagerDatabase.proxyDao.getByGroup(groupId)
                    val toClear = mutableListOf<ProxyEntity>()
                    if (profiles.isNotEmpty()) for (profile in profiles) {
                        if (profile.status != 0 && profile.status != 1) {
                            toClear.add(profile)
                        }
                    }
                    if (toClear.isNotEmpty()) {
                        onMainDispatcher {
                            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm)
                                .setMessage(R.string.delete_confirm_prompt)
                                .setPositiveButton(R.string.yes) { _, _ ->
                                    runOnDefaultDispatcher {
                                        for (profile in toClear) {
                                            ProfileManager.deleteProfile2(
                                                profile.groupId, profile.id
                                            )
                                        }
                                    }
                                }
                                .setNegativeButton(R.string.no, null)
                                .show()
                        }
                    }
                }
            }

            R.id.action_remove_duplicate -> {
                val groupId = DataStore.currentGroupId()
                runOnLifecycleDispatcher {
                    val profiles = SagerDatabase.proxyDao.getByGroup(groupId)
                    val toClear = mutableListOf<ProxyEntity>()
                    val uniqueProxies = LinkedHashSet<Protocols.Deduplication>()
                    for (pf in profiles) {
                        val proxy = Protocols.Deduplication(pf.requireBean(), pf.displayType())
                        if (!uniqueProxies.add(proxy)) {
                            toClear += pf
                        }
                    }
                    if (toClear.isNotEmpty()) {
                        onMainDispatcher {
                            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm)
                                .setMessage(
                                    getString(R.string.delete_confirm_prompt) + "\n" +
                                            toClear.mapIndexedNotNull { index, proxyEntity ->
                                                if (index < 20) {
                                                    proxyEntity.displayName()
                                                } else if (index == 20) {
                                                    "......"
                                                } else {
                                                    null
                                                }
                                            }.joinToString("\n")
                                )
                                .setPositiveButton(R.string.yes) { _, _ ->
                                    runOnDefaultDispatcher {
                                        for (profile in toClear) {
                                            ProfileManager.deleteProfile2(
                                                profile.groupId, profile.id
                                            )
                                        }
                                    }
                                }
                                .setNegativeButton(R.string.no, null)
                                .show()
                        }
                    }
                }
            }

            R.id.action_connection_tcp_ping -> {
                runTest(tcp = true)
            }

            R.id.action_connection_url_test -> {
                runTest(tcp = false)
            }
        }
        return true
    }

    inner class TestDialog {
        val binding = LayoutProgressListBinding.inflate(layoutInflater)
        val builder = MaterialAlertDialogBuilder(requireContext()).setView(binding.root)
            .setPositiveButton(R.string.minimize) { _, _ ->
                minimize()
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                cancel()
            }
            .setCancelable(false)

        lateinit var cancel: () -> Unit
        lateinit var minimize: () -> Unit

        val dialogStatus = AtomicInteger(0) // 1: hidden 2: cancelled
        var notification: ConnectionTestNotification? = null

        var proxyN = 0
        val finishedN = AtomicInteger(0)

        fun update(profile: ProxyEntity) {
            runOnMainDispatcher {
                val context = context ?: return@runOnMainDispatcher
                val progress = finishedN.addAndGet(1)
                val status = dialogStatus.get()
                notification?.updateNotification(
                    progress,
                    proxyN,
                    progress >= proxyN || status == 2
                )
                if (status >= 1) return@runOnMainDispatcher
                if (!isAdded) return@runOnMainDispatcher

                // refresh dialog

                var profileStatusText: String? = null
                var profileStatusColor = 0

                when (profile.status) {
                    -1 -> {
                        profileStatusText = profile.error
                        profileStatusColor = context.getColorAttr(android.R.attr.textColorSecondary)
                    }

                    0 -> {
                        profileStatusText = getString(R.string.connection_test_testing)
                        profileStatusColor = context.getColorAttr(android.R.attr.textColorSecondary)
                    }

                    1 -> {
                        profileStatusText = getString(R.string.available, profile.ping)
                        profileStatusColor = context.getColour(R.color.dashboard_success)
                    }

                    2 -> {
                        profileStatusText = profile.error
                        profileStatusColor = context.getColour(R.color.dashboard_warning)
                    }

                    3 -> {
                        val err = profile.error ?: ""
                        val msg = Protocols.genFriendlyMsg(err)
                        profileStatusText = if (msg != err) msg else getString(R.string.unavailable)
                        profileStatusColor = context.getColour(R.color.dashboard_warning)
                    }
                }

                val text = SpannableStringBuilder().apply {
                    append("\n" + profile.displayName())
                    append("\n")
                    append(
                        profile.displayType(),
                        ForegroundColorSpan(context.getProtocolColor(profile.type)),
                        SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    append(" ")
                    append(
                        profileStatusText,
                        ForegroundColorSpan(profileStatusColor),
                        SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    append("\n")
                }

                binding.nowTesting.text = text
                binding.progress.text = "$progress / $proxyN"
            }
        }

    }

    private fun runTest(tcp: Boolean, ids: List<Long> = getCurrentGroupFragment()?.adapter
        ?.configurationIdList?.toList().orEmpty()) {
        if (DataStore.runningTest) {
            snackbar(R.string.connection_test_testing).show()
            return
        }
        if (ids.isEmpty()) {
            snackbar(R.string.no_proxies_found).show()
            return
        }
        DataStore.runningTest = true
        val test = TestDialog()
        val dialog = test.builder.show()
        val title = getString(R.string.connection_test)
        val job = runOnDefaultDispatcher {
            try {
                ProfileTests.run(ids, tcp, { test.proxyN = it }, test::update)
                if (test.proxyN == 0) onMainDispatcher {
                    if (isAdded) snackbar(R.string.connection_test_tcp_ping_unavailable).show()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
                runOnMainDispatcher { if (isAdded) snackbar(e.readableMessage).show() }
            } finally {
                runOnMainDispatcher {
                    test.dialogStatus.set(2)
                    test.notification?.updateNotification(0, 0, true)
                    if (dialog.isShowing) dialog.dismiss()
                    DataStore.runningTest = false
                }
            }
        }
        test.cancel = { job.cancel() }
        test.minimize = {
            test.dialogStatus.set(1)
            test.notification = ConnectionTestNotification(app, title)
        }
    }

    inner class GroupPagerAdapter : FragmentStateAdapter(this),
        ProfileManager.Listener,
        GroupManager.Listener {

        var groupList: List<ProxyGroup> = emptyList()
        private var loading: Job? = null

        fun reload() {
            if (view == null) return
            loading?.cancel()
            loading = viewLifecycleOwner.lifecycleScope.launch {
                val groups = onIoDispatcher {
                    val all = SagerDatabase.groupDao.allGroups().toMutableList()
                    if (all.isEmpty()) {
                        DataStore.currentGroup()
                        all.addAll(SagerDatabase.groupDao.allGroups())
                    }
                    if (all.size > 1) all.removeAll {
                        it.ungrouped && SagerDatabase.proxyDao.countByGroup(it.id) == 0L
                    }
                    all
                }
                groupList = groups
                showPages()
            }
        }

        fun showPages() {
            groupPager.unregisterOnPageChangeCallback(updateSelectedCallback)
            val wanted = selectedItem?.groupId ?: DataStore.currentGroupId()
            val groupMode = filter == Filter.GROUP
            val position = if (groupMode) groupList.indexOfFirst { it.id == wanted }.coerceAtLeast(0) else 0
            notifyDataSetChanged()
            groupPager.setCurrentItem(position, false)
            tabLayout.isVisible = groupMode && groupList.size > 1
            if (!select && groupMode) {
                updateSelectedCallback.onPageSelected(position)
                groupPager.registerOnPageChangeCallback(updateSelectedCallback)
            }
        }

        override fun getItemCount() = if (filter == Filter.GROUP) groupList.size else 1

        override fun createFragment(position: Int): Fragment {
            // Virtual pages never enter the group database or become import destinations.
            val group = if (filter == Filter.GROUP) groupList[position] else ProxyGroup(id = filter.pageId)
            return GroupFragment().apply {
                arguments = Bundle().apply { putParcelable("group", group) }
            }
        }

        override fun getItemId(position: Int): Long =
            if (filter == Filter.GROUP) groupList[position].id else filter.pageId

        override fun containsItem(itemId: Long) = if (filter == Filter.GROUP)
            groupList.any { it.id == itemId } else itemId == filter.pageId

        override suspend fun groupAdd(group: ProxyGroup) = onMainDispatcher {
            if (!select) DataStore.selectedGroup = group.id
            reload()
        }

        override suspend fun groupRemoved(groupId: Long) = onMainDispatcher {
            reload()
            (activity as? MainActivity)?.dashboard?.refresh()
            Unit
        }

        override suspend fun groupUpdated(group: ProxyGroup) = onMainDispatcher {
            if (view == null) return@onMainDispatcher
            groupList = groupList.map { if (it.id == group.id) group else it }
            if (filter == Filter.GROUP) {
                val index = groupList.indexOfFirst { it.id == group.id }
                if (index >= 0) tabLayout.getTabAt(index)?.text = group.displayName()
            }
            (activity as? MainActivity)?.dashboard?.refresh()
            Unit
        }

        override suspend fun groupUpdated(groupId: Long) = Unit

        override suspend fun onAdd(profile: ProxyEntity) = onMainDispatcher {
            if (groupList.none { it.id == profile.groupId }) {
                if (!select) DataStore.selectedGroup = profile.groupId
                reload()
            }
        }

        override suspend fun onUpdated(profile: ProxyEntity, noTraffic: Boolean) = onMainDispatcher {
            if (profile.id == selectedId) (activity as? MainActivity)?.dashboard?.refresh()
            Unit
        }

        override suspend fun onRemoved(groupId: Long, profileId: Long) {
            if (SagerDatabase.proxyDao.countByGroup(groupId) == 0L) onMainDispatcher {
                if (groupList.any { it.id == groupId && it.ungrouped }) reload()
            }
        }
    }

    class GroupFragment : Fragment(R.layout.layout_profile_list) {
        private val host get() = requireParentFragment() as ConfigurationFragment
        private val select get() = host.select
        private val aggregate get() = proxyGroup.id < 0L
        lateinit var proxyGroup: ProxyGroup
        lateinit var undoManager: UndoSnackbarManager<ProxyEntity>
        var adapter: ConfigurationAdapter? = null
        lateinit var layoutManager: LinearLayoutManager
        lateinit var configurationListView: RecyclerView
        private var listBinding: LayoutProfileListBinding? = null

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            proxyGroup = requireNotNull(requireArguments().getParcelable<ProxyGroup>("group"))
        }

        override fun onResume() {
            super.onResume()
            checkOrderMenu()
            if (SagerNet.isTv) configurationListView.requestFocus()
        }

        private val isEnabled: Boolean
            get() = !aggregate && host.query.isBlank() && proxyGroup.order == GroupOrder.ORIGIN &&
                (DataStore.serviceState.canStop || DataStore.serviceState == BaseService.State.Stopped)

        fun checkOrderMenu() {
            if (select || aggregate) return

            val pf = requireParentFragment() as? ToolbarFragment ?: return
            val menu = pf.toolbar.menu
            val origin = menu.findItem(R.id.action_order_origin)
            val byName = menu.findItem(R.id.action_order_by_name)
            val byDelay = menu.findItem(R.id.action_order_by_delay)
            when (proxyGroup.order) {
                GroupOrder.ORIGIN -> {
                    origin.isChecked = true
                }

                GroupOrder.BY_NAME -> {
                    byName.isChecked = true
                }

                GroupOrder.BY_DELAY -> {
                    byDelay.isChecked = true
                }
            }

            fun updateTo(order: Int) {
                if (proxyGroup.order == order) return
                runOnDefaultDispatcher {
                    SagerDatabase.groupDao.updateSortMode(proxyGroup.id, order)
                    GroupManager.postUpdate(proxyGroup.id)
                }
            }

            origin.setOnMenuItemClickListener {
                it.isChecked = true
                updateTo(GroupOrder.ORIGIN)
                true
            }
            byName.setOnMenuItemClickListener {
                it.isChecked = true
                updateTo(GroupOrder.BY_NAME)
                true
            }
            byDelay.setOnMenuItemClickListener {
                it.isChecked = true
                updateTo(GroupOrder.BY_DELAY)
                true
            }
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)
            listBinding = LayoutProfileListBinding.bind(view)

            configurationListView = view.findViewById(R.id.configuration_list)
            layoutManager = FixedLinearLayoutManager(configurationListView)
            configurationListView.layoutManager = layoutManager
            adapter = ConfigurationAdapter()
            ProfileManager.addListener(adapter!!)
            GroupManager.addListener(adapter!!)
            configurationListView.adapter = adapter
            configurationListView.setItemViewCacheSize(20)
            adapter?.reloadProfiles()

            if (!select) {

                undoManager = UndoSnackbarManager(activity as MainActivity, adapter!!)

                ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
                    ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.START
                ) {
                    override fun getSwipeDirs(
                        recyclerView: RecyclerView,
                        viewHolder: RecyclerView.ViewHolder,
                    ): Int {
                        return 0
                    }

                    override fun getDragDirs(
                        recyclerView: RecyclerView,
                        viewHolder: RecyclerView.ViewHolder,
                    ) = if (isEnabled) super.getDragDirs(recyclerView, viewHolder) else 0

                    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                    }

                    override fun onMove(
                        recyclerView: RecyclerView,
                        viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder,
                    ): Boolean {
                        adapter?.move(
                            viewHolder.bindingAdapterPosition, target.bindingAdapterPosition
                        )
                        return true
                    }

                    override fun clearView(
                        recyclerView: RecyclerView,
                        viewHolder: RecyclerView.ViewHolder,
                    ) {
                        super.clearView(recyclerView, viewHolder)
                        adapter?.commitMove()
                    }
                }).attachToRecyclerView(configurationListView)

            }

        }

        override fun onDestroyView() {
            adapter?.let {
                ProfileManager.removeListener(it)
                GroupManager.removeListener(it)
            }
            if (::undoManager.isInitialized) undoManager.flush()
            configurationListView.adapter = null
            adapter = null
            listBinding = null
            super.onDestroyView()
        }

        inner class ConfigurationAdapter : RecyclerView.Adapter<ConfigurationHolder>(),
            ProfileManager.Listener,
            GroupManager.Listener,
            UndoSnackbarManager.Interface<ProxyEntity> {

            init {
                setHasStableIds(true)
            }

            val configurationIdList = mutableListOf<Long>()
            private val configurationList = linkedMapOf<Long, ProxyEntity>()
            private var sources = emptyMap<Long, ProxyGroup>()
            private val pendingRemoval = mutableSetOf<Long>()
            private val updated = mutableSetOf<Long>()
            private var loading: Job? = null
            private var initial = true

            private fun getItemAt(index: Int) = configurationList.getValue(configurationIdList[index])

            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                ConfigurationHolder(LayoutProfileBinding.inflate(LayoutInflater.from(parent.context), parent, false))

            override fun getItemId(position: Int) = configurationIdList[position]
            override fun getItemCount() = configurationIdList.size

            override fun onBindViewHolder(holder: ConfigurationHolder, position: Int) {
                val profile = getItemAt(position)
                holder.bind(profile, sources[profile.groupId] ?: proxyGroup)
            }

            fun refreshRow(id: Long) {
                val index = configurationIdList.indexOf(id)
                if (index >= 0) notifyItemChanged(index)
            }

            private fun updateEmptyState() {
                val binding = listBinding ?: return
                binding.emptyPanel.isVisible = itemCount == 0
                if (itemCount > 0) return
                val emptyGroup = host.query.isBlank() && !aggregate
                binding.emptyText.setText(when {
                    host.query.isNotBlank() -> R.string.dashboard_no_results
                    proxyGroup.id == Filter.FAVORITES.pageId -> R.string.dashboard_no_favorites
                    proxyGroup.id == Filter.RECENT.pageId -> R.string.dashboard_no_recent
                    select -> R.string.group_status_empty
                    proxyGroup.type == GroupType.SUBSCRIPTION -> R.string.dashboard_empty_subscription
                    else -> R.string.dashboard_empty_group
                })
                binding.emptyAction.isVisible = emptyGroup && !select
                val subscription = proxyGroup.type == GroupType.SUBSCRIPTION
                binding.emptyAction.setText(if (subscription) R.string.group_update else R.string.dashboard_restore)
                binding.emptyAction.setOnClickListener {
                    if (subscription) GroupUpdater.startUpdate(proxyGroup, true)
                    else (activity as MainActivity).displayFragmentWithId(R.id.nav_tools, backup = true)
                }
            }

            fun filterRows() {
                if (listBinding == null) return
                val query = host.query
                configurationIdList.clear()
                for ((id, node) in configurationList) {
                    if (id in pendingRemoval) continue
                    if (query.isEmpty() || ProfileIndex.matches(query, node.displayName(),
                            node.displayType(), node.displayAddress(), sources[node.groupId]?.displayName().orEmpty())) {
                        configurationIdList.add(id)
                    }
                }
                notifyDataSetChanged()
                updateEmptyState()
            }

            fun move(from: Int, to: Int) {
                if (from !in configurationIdList.indices || to !in configurationIdList.indices) return
                val first = getItemAt(from)
                var order = first.userOrder
                val step = if (from < to) 1 else -1
                var i = from
                while (i != to) {
                    val next = getItemAt(i + step)
                    val old = next.userOrder
                    next.userOrder = order
                    order = old
                    configurationIdList[i] = next.id
                    updated.add(next.id)
                    i += step
                }
                first.userOrder = order
                configurationIdList[to] = first.id
                updated.add(first.id)
                notifyItemMoved(from, to)
            }

            fun commitMove() {
                if (updated.isEmpty()) return
                val changes = updated.mapNotNull { configurationList[it] }.map { it.id to it.userOrder }
                updated.clear()
                val ordered = configurationList.values.sortedBy { it.userOrder }
                configurationList.clear()
                ordered.associateByTo(configurationList) { it.id }
                runOnDefaultDispatcher {
                    SagerDatabase.instance.runInTransaction {
                        for ((id, order) in changes) SagerDatabase.proxyDao.updateOrder(id, order)
                    }
                }
            }

            fun remove(node: ProxyEntity) {
                val pos = configurationIdList.indexOf(node.id)
                if (pos < 0) return
                pendingRemoval.add(node.id)
                configurationIdList.removeAt(pos)
                notifyItemRemoved(pos)
                updateEmptyState()
                undoManager.remove(pos to node)
            }

            override fun undo(actions: List<Pair<Int, ProxyEntity>>) {
                actions.forEach { pendingRemoval.remove(it.second.id) }
                if (listBinding != null) filterRows()
            }

            override fun commit(actions: List<Pair<Int, ProxyEntity>>) {
                val profiles = actions.map { it.second }
                runOnDefaultDispatcher {
                    for (entity in profiles) {
                        ProfileManager.deleteProfile(entity.groupId, entity.id)
                    }
                }
            }

            override suspend fun onAdd(profile: ProxyEntity) = onMainDispatcher {
                if (profile.groupId == proxyGroup.id && listBinding != null) {
                    if (host.query.isNotEmpty() || proxyGroup.order != GroupOrder.ORIGIN) {
                        reloadProfiles()
                    } else if (!configurationList.containsKey(profile.id)) {
                        configurationList[profile.id] = profile
                        configurationIdList.add(profile.id)
                        notifyItemInserted(itemCount - 1)
                        updateEmptyState()
                    }
                }
            }

            override suspend fun onUpdated(profile: ProxyEntity, noTraffic: Boolean) = onMainDispatcher {
                if (!configurationList.containsKey(profile.id) || listBinding == null) return@onMainDispatcher
                configurationList[profile.id] = profile
                if (host.query.isNotEmpty() || (!aggregate && proxyGroup.order != GroupOrder.ORIGIN)) {
                    reloadProfiles()
                } else refreshRow(profile.id)
            }

            override suspend fun onRemoved(groupId: Long, profileId: Long) = onMainDispatcher {
                if (listBinding == null) return@onMainDispatcher
                pendingRemoval.remove(profileId)
                configurationList.remove(profileId)
                val index = configurationIdList.indexOf(profileId)
                if (index >= 0) {
                    configurationIdList.removeAt(index)
                    notifyItemRemoved(index)
                    updateEmptyState()
                }
            }

            override suspend fun groupAdd(group: ProxyGroup) = Unit
            override suspend fun groupRemoved(groupId: Long) = onMainDispatcher {
                if (aggregate) reloadProfiles()
            }

            override suspend fun groupUpdated(group: ProxyGroup) = onMainDispatcher {
                if (proxyGroup.id == group.id) proxyGroup = group
                if (aggregate || proxyGroup.id == group.id) reloadProfiles()
            }

            override suspend fun groupUpdated(groupId: Long) = onMainDispatcher {
                if ((aggregate || groupId == proxyGroup.id) && groupId !in GroupUpdater.updating) reloadProfiles()
            }

            fun reloadProfiles() {
                if (listBinding == null) return
                loading?.cancel()
                val group = proxyGroup
                val marks = host.favorites
                loading = viewLifecycleOwner.lifecycleScope.launch {
                    val (groups, nodes) = onIoDispatcher {
                        val groups = SagerDatabase.groupDao.allGroups().associateBy { it.id }
                        val active = groups[group.id]
                        val nodes = if (active == null) {
                            val ids = when (group.id) {
                                Filter.FAVORITES.pageId -> marks.toList()
                                Filter.RECENT.pageId -> ProfileMarks.recent()
                                else -> emptyList()
                            }
                            ProfileIndex.ordered(ids, ProfileManager.getProfiles(ids)) { it.id }
                                .filter { it.groupId in groups }
                        } else {
                            val items = SagerDatabase.proxyDao.getByGroup(group.id)
                            when (active.order) {
                                GroupOrder.BY_NAME -> items.sortedBy { it.displayName() }
                                GroupOrder.BY_DELAY -> items.sortedBy { if (it.status == 1) it.ping else Int.MAX_VALUE }
                                else -> items
                            }
                        }
                        groups to nodes
                    }
                    sources = groups
                    groups[group.id]?.let { proxyGroup = it }
                    configurationList.clear()
                    nodes.associateByTo(configurationList) { it.id }
                    filterRows()
                    if (initial && !aggregate) {
                        val index = configurationIdList.indexOf(host.selectedId)
                        if (index >= 0) configurationListView.scrollTo(index, true)
                    }
                    initial = false
                }
            }
        }

        inner class ConfigurationHolder(private val binding: LayoutProfileBinding) :
            RecyclerView.ViewHolder(binding.root) {

            private val row = ProfileRow(binding)

            fun updateTraffic(data: TrafficData) {
                if (itemId == data.id) row.bindTraffic(data.tx, data.rx, host.compact)
            }

            fun bind(node: ProxyEntity, source: ProxyGroup) {
                row.bind(node, if (aggregate) source.displayName() else null,
                    node.id == host.selectedId, node.id in host.favorites,
                    select, host.compact, host.alwaysShowAddress)
                binding.root.setOnClickListener {
                    if (select) {
                        (requireActivity() as SelectCallback).returnProfile(node.id)
                    } else if (DataStore.selectedProxy != node.id) {
                        DataStore.selectedProxy = node.id
                        if (DataStore.serviceState.canStop) SagerNet.reloadService()
                    } else if (SagerNet.isTv) {
                        (requireActivity() as MainActivity).toggleService()
                    }
                }
                binding.favorite.setOnClickListener { host.toggleFavorite(node.id) }
                binding.profileStatus.setOnClickListener(null)
                binding.profileStatus.isClickable = false
                binding.profileStatus.isFocusable = false
                if (node.status > 1 && !node.error.isNullOrEmpty()) {
                    binding.profileStatus.isFocusable = true
                    binding.profileStatus.setOnClickListener { alert(node.error!!).tryToShow() }
                }
                binding.edit.setOnClickListener { showActions(it, node, source) }
            }

            private fun showActions(anchor: View, node: ProxyEntity, source: ProxyGroup) {
                val popup = PopupMenu(requireContext(), anchor)
                popup.inflate(R.menu.profile_actions)
                fun inUse() = DataStore.serviceState.started && DataStore.currentProfile == node.id
                val active = inUse()
                popup.menu.findItem(R.id.node_edit).isEnabled = !active
                popup.menu.findItem(R.id.node_remove).isEnabled = !active
                popup.menu.findItem(R.id.node_share).isVisible = node.haveLink() && node.nekoBean == null
                popup.setOnMenuItemClickListener { item ->
                    when (item.itemId) {
                        R.id.node_test -> host.runTest(false, listOf(node.id))
                        R.id.node_edit -> if (!inUse()) startActivity(
                            node.settingIntent(requireContext(), source.type == GroupType.SUBSCRIPTION)
                        )
                        R.id.node_share -> showShare(anchor, node)
                        R.id.node_remove -> if (!inUse()) adapter?.remove(node)
                    }
                    true
                }
                popup.show()
            }

            private fun showShare(anchor: View, node: ProxyEntity) {
                val popup = PopupMenu(requireContext(), anchor)
                popup.inflate(R.menu.profile_share_menu)
                if (!node.haveStandardLink()) {
                    popup.menu.findItem(R.id.action_group_qr).subMenu?.removeItem(R.id.action_standard_qr)
                    popup.menu.findItem(R.id.action_group_clipboard).subMenu?.removeItem(R.id.action_standard_clipboard)
                }
                popup.setOnMenuItemClickListener { exportItem(it, node) }
                popup.show()
            }

            var currentName = ""
            fun showCode(link: String) {
                QRCodeDialog(link, currentName).showAllowingStateLoss(parentFragmentManager)
            }

            fun export(link: String) {
                val success = SagerNet.trySetPrimaryClip(link)
                (activity as MainActivity).snackbar(if (success) R.string.action_export_msg else R.string.action_export_err)
                    .show()
            }

            private fun exportItem(item: MenuItem, entity: ProxyEntity): Boolean {
                try {
                    currentName = entity.displayName()
                    when (item.itemId) {
                        R.id.action_standard_qr -> showCode(entity.toStdLink())
                        R.id.action_standard_clipboard -> export(entity.toStdLink())
                        R.id.action_universal_qr -> showCode(entity.requireBean().toUniversalLink())
                        R.id.action_universal_clipboard -> export(
                            entity.requireBean().toUniversalLink()
                        )

                        R.id.action_config_export_clipboard -> export(entity.exportConfig().first)
                        R.id.action_config_export_file -> {
                            val cfg = entity.exportConfig()
                            DataStore.serverConfig = cfg.first
                            startFilesForResult(
                                (parentFragment as ConfigurationFragment).exportConfig, cfg.second
                            )
                        }
                    }
                } catch (e: Exception) {
                    Logs.w(e)
                    (activity as MainActivity).snackbar(e.readableMessage).show()
                    return true
                }
                return true
            }
        }

    }

    private val exportConfig =
        // Native configurations are JSON, multi-process exports use profiles.txt.
        registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { data ->
            if (data != null) {
                runOnDefaultDispatcher {
                    try {
                        (requireActivity() as MainActivity).contentResolver.openOutputStream(data)!!
                            .bufferedWriter()
                            .use {
                                it.write(DataStore.serverConfig)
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


}
