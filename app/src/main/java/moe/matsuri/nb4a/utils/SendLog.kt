package moe.matsuri.nb4a.utils

import android.content.Intent
import android.os.Build
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.onIoDispatcher
import io.nekohasekai.sagernet.utils.ConnectionIssue
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

object SendLog {
    fun preview(activity: AppCompatActivity, crash: Boolean = false) {
        activity.lifecycleScope.launch {
            val summary = onIoDispatcher {
                ConnectionIssue.report(Build.VERSION.SDK_INT, BuildConfig.VERSION_CODE, crash,
                    String(getNekoLog(50 * 1024)))
            }
            if (activity.isFinishing || activity.isDestroyed) return@launch
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.diagnostic_preview)
                .setMessage(activity.getString(R.string.diagnostic_note) + "\n\n" + summary)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.share) { _, _ ->
                    val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, summary)
                    activity.startActivity(Intent.createChooser(intent, activity.getString(R.string.share)))
                }
                .setOnDismissListener { if (crash) activity.finish() }
                .show()
        }
    }

    fun getNekoLog(max: Long): ByteArray {
        return try {
            RandomAccessFile(File(app.cacheDir, "neko.log"), "r").use { log ->
                val length = log.length()
                val count = minOf(max, length).toInt()
                log.seek(length - count)
                ByteArray(count).also { log.readFully(it) }
            }
        } catch (_: IOException) {
            byteArrayOf()
        }
    }
}
