package moe.matsuri.nb4a.proxy.config

import android.os.Bundle
import android.text.InputType
import android.widget.Toast
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ui.profile.ProfileSettingsActivity
import moe.matsuri.nb4a.proxy.config.CustomNodes.Kind

class CustomNodeActivity : ProfileSettingsActivity<ConfigBean>() {
    companion object {
        const val EXTRA_KIND = "custom_node_kind"
    }

    private val kind by lazy { Kind.valueOf(requireNotNull(intent.getStringExtra(EXTRA_KIND))) }
    private val keys by lazy { CustomNodes.fields(kind) }
    private val store get() = DataStore.profileCacheStore
    private fun prefKey(key: String) = "custom.${kind.name}.$key"
    private var validated: String? = null

    override fun createEntity() = ConfigBean()

    override fun ConfigBean.init() {
        DataStore.profileName = name.orEmpty()
        val config = CustomNodes.read(this)
        CustomNodes.values(kind, config).forEach { (key, value) ->
            store.putString(prefKey(key), value)
        }
    }

    override suspend fun saveAndExit() {
        val values = keys.associateWith { store.getString(prefKey(it)).orEmpty() }
        val previous = if (DataStore.editingId == 0L) null else CustomNodes.read(proxyEntity?.configBean)
        try {
            validated = CustomNodes.build(kind, values, previous).toString()
        } catch (e: CustomNodes.Invalid) {
            onMainDispatcher {
                Toast.makeText(this@CustomNodeActivity, getString(R.string.node_invalid, titleOf(e.field)), Toast.LENGTH_LONG).show()
            }
            return
        }
        super.saveAndExit()
    }

    override fun ConfigBean.serialize() {
        type = 1
        config = requireNotNull(validated)
        name = DataStore.profileName
        initializeDefaultValues()
        if (name.isBlank()) name = displayType()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) keys.forEach { store.remove(prefKey(it)) }
    }

    private fun titleOf(key: String) = when (key) {
        "server" -> getString(R.string.server_address)
        "server_port" -> getString(R.string.server_port)
        "username" -> getString(R.string.username)
        "password" -> getString(R.string.password)
        "role" -> getString(R.string.node_role)
        "cmcc_auth_method" -> getString(R.string.node_method)
        "port_end" -> getString(R.string.node_port_end)
        "game_id" -> getString(R.string.node_game)
        "server_id" -> getString(R.string.node_server_id)
        "game_area" -> getString(R.string.node_area)
        "client_type" -> getString(R.string.node_client)
        "version" -> getString(R.string.node_version)
        "product" -> getString(R.string.node_product)
        "zone" -> getString(R.string.node_zone)
        "obfs_key" -> getString(R.string.node_obfs)
        "sni_crypt" -> getString(R.string.node_sni)
        "udp" -> "UDP"
        "sn" -> "SN"
        else -> key
    }

    override fun PreferenceFragmentCompat.createPreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        val screen = preferenceManager.createPreferenceScreen(ctx)
        preferenceScreen = screen
        val info = when (kind) {
            Kind.QY -> R.string.node_qy_hint
            Kind.CMCC -> R.string.node_cmcc_hint
            Kind.UU -> R.string.node_uu_hint
            Kind.VK -> R.string.node_vk_hint
        }
        screen.addPreference(Preference(ctx).apply {
            title = kind.title
            setSummary(info)
            setIcon(kind.icon())
            isSelectable = false
        })
        screen.addPreference(EditTextPreference(ctx).apply {
            key = Key.PROFILE_NAME
            setTitle(R.string.profile_name)
            summaryProvider = EditTextPreference.SimpleSummaryProvider.getInstance()
        })
        var group: PreferenceGroup = screen
        for (field in keys) {
            if (field == "client_type") {
                val extra = PreferenceCategory(ctx).apply { setTitle(R.string.node_optional) }
                screen.addPreference(extra)
                group = extra
            }
            val choices = when (field) {
                "role" -> linkedMapOf("primary" to getString(R.string.node_primary), "cn2" to "CN2",
                    "cn2_download" to getString(R.string.node_cn2_download))
                "cmcc_auth_method" -> linkedMapOf("0x80" to "0x80", "0x82" to "0x82")
                "udp", "sni_crypt" -> linkedMapOf("true" to getString(R.string.yes), "false" to getString(R.string.no))
                else -> null
            }
            val item = if (choices != null) {
                ListPreference(ctx).apply {
                    entries = choices.values.toTypedArray<CharSequence>()
                    entryValues = choices.keys.toTypedArray<CharSequence>()
                    summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
                }
            } else {
                val secret = field in setOf("password", "sn", "obfs_key")
                val numeric = field in setOf("server_port", "port_end", "game_id", "server_id", "client_type", "obfs_key")
                EditTextPreference(ctx).apply {
                    if (secret) summaryProvider = PasswordSummaryProvider
                    else summaryProvider = EditTextPreference.SimpleSummaryProvider.getInstance()
                    setOnBindEditTextListener { input ->
                        input.setSingleLine()
                        input.inputType = when {
                            numeric && secret -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                            numeric -> InputType.TYPE_CLASS_NUMBER
                            secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                            else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        }
                        input.setSelection(input.text.length)
                    }
                }
            }
            item.key = prefKey(field)
            item.title = titleOf(field)
            group.addPreference(item)
        }
    }
}

internal fun Kind.icon(): Int = when (this) {
    Kind.QY -> R.drawable.ic_node_qy
    Kind.CMCC -> R.drawable.ic_node_cmcc
    Kind.UU -> R.drawable.ic_node_uu
    Kind.VK -> R.drawable.ic_node_vk
}
