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
import java.util.concurrent.Callable

class BackupFragment : NamedFragment(R.layout.layout_backup) {

    override fun name0() = app.getString(R.string.backup)

    // Persist only the selected sections across the system document picker.
    private var exportSelection: BooleanArray? = null
    private val exportSettings =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            val selection = exportSelection
            exportSelection = null
            if (uri != null && view != null) {
                if (selection != null) export(selection, uri)
                else snackbar(R.string.backup_export_failed).show()
            }
        }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBooleanArray("exportSections", exportSelection)
    }

    private fun export(selection: BooleanArray, uri: Uri? = null) {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val shareUri = onIoDispatcher {
                    val text = doBackup(selection[0], selection[1], selection[2])
                    if (uri != null) {
                        requireNotNull(app.contentResolver.openOutputStream(uri, "wt"))
                            .bufferedWriter().use { it.write(text) }
                        null
                    } else {
                        val file = File.createTempFile("nekobox_backup_", ".json", app.cacheDir)
                        file.writeText(text)
                        FileProvider.getUriForFile(app, BuildConfig.APPLICATION_ID + ".cache", file)
                    }
                }
                if (shareUri == null) {
                    snackbar(R.string.action_export_msg).show()
                } else {
                    val share = Intent(Intent.ACTION_SEND).setType("application/json")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        .putExtra(Intent.EXTRA_STREAM, shareUri)
                    startActivity(Intent.createChooser(share, getString(R.string.share)))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: BackupRestore.TooLarge) {
                snackbar(R.string.backup_over_limit).show()
            } catch (_: Exception) {
                snackbar(R.string.backup_export_failed).show()
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        exportSelection = savedInstanceState?.getBooleanArray("exportSections")
        val binding = LayoutBackupBinding.bind(view)

        binding.resetSettings.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm)
                .setMessage(R.string.reset_settings_message)
                .setNegativeButton(R.string.no, null)
                .setPositiveButton(R.string.yes) { _, _ ->
                    PublicDatabase.kvPairDao.resetSettings(ProfileMarks.FAVORITES, ProfileMarks.RECENT)
                    triggerFullRestart(requireContext())
                }
                .show()
        }

        fun beginExport(share: Boolean) {
            val selection = booleanArrayOf(binding.backupConfigurations.isChecked,
                binding.backupRules.isChecked, binding.backupSettings.isChecked)
            if (selection.none { it }) {
                snackbar(R.string.backup_select_some).show()
            } else if (share) {
                export(selection)
            } else {
                exportSelection = selection
                startFilesForResult(exportSettings, "nekobox_backup_${System.currentTimeMillis()}.json")
            }
        }
        binding.actionExport.setOnClickListener { beginExport(false) }
        binding.actionShare.setOnClickListener { beginExport(true) }

        binding.actionImportFile.setOnClickListener {
            startFilesForResult(importFile, "*/*")
        }
    }

    private fun Parcelable.toBase64Str(): String {
        val parcel = Parcel.obtain()
        try {
            writeToParcel(parcel, 0)
            return Util.b64EncodeUrlSafe(parcel.marshall())
        } finally {
            parcel.recycle()
        }
    }

    private fun doBackup(profile: Boolean, rule: Boolean, setting: Boolean): String {
        // Materialize related rows in a single read to avoid mixing two subscription versions.
        val (nodes, groups, routes) = SagerDatabase.instance.runInTransaction(Callable {
            Triple(
                if (profile) SagerDatabase.proxyDao.getAll() else emptyList(),
                if (profile) SagerDatabase.groupDao.allGroups() else emptyList(),
                if (rule) SagerDatabase.rulesDao.allRules() else emptyList()
            )
        })
        val out = JSONObject().apply {
            put("version", 1)
            if (profile) {
                put("profiles", JSONArray().apply {
                    nodes.forEach {
                        put(it.toBase64Str())
                    }
                })

                put("groups", JSONArray(groups.map { it.toBase64Str() }))
                val favorites = ProfileMarks.favorites()
                put("favorites", JSONArray(nodes.map { it.id }.filter { it in favorites }))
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
                    routes.forEach {
                        put(it.toBase64Str())
                    }
                })
            }
            if (setting) {
                put("settings", JSONArray().apply {
                    PublicDatabase.kvPairDao.all().filterNot {
                        it.key == ProfileMarks.FAVORITES || it.key == ProfileMarks.RECENT
                    }.forEach {
                        put(it.toBase64Str())
                    }
                })
            }
        }
        return BackupRestore.encode(out)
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
            } catch (_: BackupRestore.TooLarge) {
                snackbar(R.string.backup_over_limit).show()
                return@launch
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
            } catch (_: BackupRestore.TooLarge) {
                snackbar(R.string.backup_over_limit).show()
                return@launch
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
