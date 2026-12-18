package io.nekohasekai.sagernet.group

import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.ui.ThemedActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

class GroupInterfaceAdapter(val context: ThemedActivity) : GroupManager.Interface {

    private val prompts = Mutex()

    override suspend fun confirm(message: String, preview: Boolean) = prompts.withLock {
        onMainDispatcher {
            if (context.isFinishing || context.isDestroyed) return@onMainDispatcher false
            suspendCancellableCoroutine<Boolean> { continuation ->
                val dialog = MaterialAlertDialogBuilder(context)
                    .setTitle(if (preview) R.string.dashboard_preview else R.string.confirm)
                    .setMessage(message)
                    .setPositiveButton(if (preview) R.string.apply else R.string.yes) { _, _ ->
                        if (continuation.isActive) continuation.resume(true)
                    }
                    .setNegativeButton(if (preview) R.string.dashboard_keep else android.R.string.cancel, null)
                    .create()
                val observer = object : DefaultLifecycleObserver {
                    override fun onDestroy(owner: LifecycleOwner) = dialog.dismiss()
                }
                context.lifecycle.addObserver(observer)
                dialog.setOnDismissListener {
                    context.lifecycle.removeObserver(observer)
                    if (continuation.isActive) continuation.resume(false)
                }
                continuation.invokeOnCancellation { runOnMainDispatcher { dialog.dismiss() } }
                dialog.show()
            }
        }
    }

    override suspend fun onUpdateSuccess(group: ProxyGroup, changed: Int) {
        onMainDispatcher {
            if (context.isFinishing || context.isDestroyed) return@onMainDispatcher
            val text = if (changed == 0) context.getString(R.string.group_no_difference, group.displayName())
                else context.getString(R.string.group_updated, group.displayName(), changed)
            context.snackbar(text).show()
        }
    }

    override suspend fun onUpdateFailure(group: ProxyGroup, message: String) {
        onMainDispatcher {
            if (context.isFinishing || context.isDestroyed) return@onMainDispatcher
            context.snackbar(message).show()
        }
    }

    override suspend fun alert(message: String) {
        return suspendCoroutine {
            runOnMainDispatcher {
                MaterialAlertDialogBuilder(context).setTitle(R.string.ooc_warning)
                    .setMessage(message)
                    .setPositiveButton(android.R.string.ok) { _, _ -> it.resume(Unit) }
                    .setOnCancelListener { _ -> it.resume(Unit) }
                    .show()
            }
        }
    }

}
