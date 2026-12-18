package io.nekohasekai.sagernet.utils

import android.content.Intent
import com.jakewharton.processphoenix.ProcessPhoenix
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ui.BlankActivity

object CrashHandler : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        runCatching { Logs.e(throwable) }
        ProcessPhoenix.triggerRebirth(app, Intent(app, BlankActivity::class.java).apply {
            putExtra("sendLog", true)
        })
    }
}
