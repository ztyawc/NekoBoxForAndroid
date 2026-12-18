package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import io.nekohasekai.sagernet.backup.BackupRestore
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SubscriptionUpdater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.database.preference.PublicDatabase
import io.nekohasekai.sagernet.databinding.LayoutBackupBinding
import io.nekohasekai.sagernet.databinding.LayoutImportBinding
import io.nekohasekai.sagernet.databinding.LayoutProgressBinding
import io.nekohasekai.sagernet.ktx.*
import kotlinx.coroutines.delay
import moe.matsuri.nb4a.utils.Util
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.*

class BackupFragment : NamedFragment(R.layout.layout_backup) {

    override fun name0() = app.getString(R.string.backup)

    var content = ""
    private val exportSettings =
        registerForActivityResult(ActivityResultContracts.CreateDocument()) { data ->
            if (data != null) {
                runOnDefaultDispatcher {
                    try {
                        requireActivity().contentResolver.openOutputStream(
                            data
                        )!!.bufferedWriter().use {
                            it.write(content)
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

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val binding = LayoutBackupBinding.bind(view)

        binding.resetSettings.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm)
                .setMessage(R.string.reset_settings_message)
                .setNegativeButton(R.string.no, null)
                .setPositiveButton(R.string.yes) { _, _ ->
                    DataStore.configurationStore.reset()
                    triggerFullRestart(requireContext())
                }
                .show()
        }

        binding.actionExport.setOnClickListener {
            val profiles = binding.backupConfigurations.isChecked
            val rules = binding.backupRules.isChecked
            val settings = binding.backupSettings.isChecked
            if (!profiles && !rules && !settings) {
                snackbar(R.string.backup_select_some).show()
                return@setOnClickListener
            }
            runOnLifecycleDispatcher {
                content = doBackup(profiles, rules, settings)
                onMainDispatcher {
                    startFilesForResult(
                        exportSettings, "nekobox_backup_${Date().toLocaleString()}.json"
                    )
                }
            }
        }

        binding.actionShare.setOnClickListener {
            val profiles = binding.backupConfigurations.isChecked
            val rules = binding.backupRules.isChecked
            val settings = binding.backupSettings.isChecked
            if (!profiles && !rules && !settings) {
                snackbar(R.string.backup_select_some).show()
                return@setOnClickListener
            }
            runOnLifecycleDispatcher {
                content = doBackup(profiles, rules, settings)
                app.cacheDir.mkdirs()
                val cacheFile = File(
                    app.cacheDir, "nekobox_backup_${Date().toLocaleString()}.json"
                )
                cacheFile.writeText(content)
                onMainDispatcher {
                    startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND).setType("application/json")
                                .setFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                .putExtra(
                                    Intent.EXTRA_STREAM, FileProvider.getUriForFile(
                                        app, BuildConfig.APPLICATION_ID + ".cache", cacheFile
                                    )
                                ), app.getString(R.string.abc_shareactionprovider_share_with)
                        )
                    )
                }

            }
        }

        binding.actionImportFile.setOnClickListener {
            startFilesForResult(importFile, "*/*")
        }
    }

    fun Parcelable.toBase64Str(): String {
        val parcel = Parcel.obtain()
        try {
            writeToParcel(parcel, 0)
            return Util.b64EncodeUrlSafe(parcel.marshall())
        } finally {
            parcel.recycle()
        }
    }

    fun doBackup(profile: Boolean, rule: Boolean, setting: Boolean): String {
        val out = JSONObject().apply {
            put("version", 1)
            if (profile) {
                put("profiles", JSONArray().apply {
                    SagerDatabase.proxyDao.getAll().forEach {
                        put(it.toBase64Str())
                    }
                })

                val groups = SagerDatabase.groupDao.allGroups()
                put("groups", JSONArray(groups.map { it.toBase64Str() }))
                // v1 group parcels omit the selector and pre/post proxy IDs.
                put("groupOptions", JSONObject().apply {
                    groups.forEach { group ->
                        put(group.id.toString(), JSONObject()
                            .put("selector", group.isSelector)
                            .put("front", group.frontProxy)
                            .put("landing", group.landingProxy))
                    }
                })
            }
            if (rule) {
                put("rules", JSONArray().apply {
                    SagerDatabase.rulesDao.allRules().forEach {
                        put(it.toBase64Str())
                    }
                })
            }
            if (setting) {
                put("settings", JSONArray().apply {
                    PublicDatabase.kvPairDao.all().forEach {
                        put(it.toBase64Str())
                    }
                })
            }
        }
        return out.toStringPretty()
    }


    private val importFile = registerForActivityResult(ActivityResultContracts.GetContent()) { file ->
        if (file != null && view != null) readBackup(file)
    }

    private fun readBackup(file: Uri) {
        val resolver = requireContext().contentResolver
        viewLifecycleOwner.lifecycleScope.launch {
            val json = try {
                onIoDispatcher {
                    requireNotNull(resolver.openInputStream(file)).use(BackupRestore::read)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                snackbar(R.string.invalid_backup_file).show()
                return@launch
            }
            val fields = LayoutImportBinding.inflate(layoutInflater)
            fields.backupConfigurations.isVisible = json.has("profiles")
            fields.backupRules.isVisible = json.has("rules")
            fields.backupSettings.isVisible = json.has("settings")
            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.backup_import)
                .setView(fields.root)
                .setPositiveButton(R.string.backup_preview) { _, _ ->
                    val profiles = fields.backupConfigurations.run { isVisible && isChecked }
                    val rules = fields.backupRules.run { isVisible && isChecked }
                    val settings = fields.backupSettings.run { isVisible && isChecked }
                    if (!profiles && !rules && !settings) {
                        snackbar(R.string.backup_select_some).show()
                    } else {
                        preview(json, profiles, rules, settings)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun preview(json: JSONObject, profiles: Boolean, rules: Boolean, settings: Boolean) {
        viewLifecycleOwner.lifecycleScope.launch {
            val plan = try {
                onDefaultDispatcher { BackupRestore.prepare(json, profiles, rules, settings) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                snackbar(R.string.backup_invalid_data).show()
                return@launch
            }
            val counts = listOfNotNull(
                plan.profiles?.let { getString(R.string.backup_count_profiles, plan.groups!!.size, it.size) },
                plan.rules?.let { getString(R.string.backup_count, getString(R.string.backup_rules), it.size) },
                plan.settings?.let { getString(R.string.backup_count, getString(R.string.backup_settings), it.size) }
            )
            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.backup_replace)
                .setMessage(getString(R.string.backup_confirmed) + "\n\n" + counts.joinToString("\n"))
                .setPositiveButton(R.string.backup_replace) { _, _ -> restore(plan) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun restore(plan: BackupRestore) {
        val context = requireActivity()
        val binding = LayoutProgressBinding.inflate(layoutInflater)
        binding.content.text = getString(R.string.backup_importing)
        val dialog = AlertDialog.Builder(context).setView(binding.root).setCancelable(false).show()
        // Once confirmed, finish the transaction even if the view is recreated.
        runOnIoDispatcher {
            val restored = runCatching {
                SagerNet.stopService()
                withTimeout(10_000) {
                    while (DataStore.serviceState.started || DataStore.serviceState == BaseService.State.Stopping) {
                        delay(100)
                    }
                }
                plan.commit()
            }.isSuccess
            if (restored && plan.profiles != null) runCatching { SubscriptionUpdater.reconfigureUpdater() }
            onMainDispatcher {
                if (!context.isDestroyed) dialog.dismiss()
                if (restored) triggerFullRestart(app)
                else if (isAdded && view != null) snackbar(R.string.backup_failed_safe).show()
            }
        }
    }
}
