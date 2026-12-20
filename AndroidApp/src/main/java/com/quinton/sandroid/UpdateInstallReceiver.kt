package com.quinton.sandroid

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.widget.Toast

/** Receives the result of the package installer session started by [Updater.install]. */
class UpdateInstallReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_INSTALL_RESULT) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(confirm) }
            }
            return
        }
        val message = if (status == PackageInstaller.STATUS_SUCCESS) {
            context.getString(R.string.update_installed)
        } else {
            val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
            context.getString(R.string.update_install_failed) + if (detail.isNullOrBlank()) "" else ": $detail"
        }
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        const val ACTION_INSTALL_RESULT = "com.quinton.sandroid.action.INSTALL_RESULT"
    }
}
