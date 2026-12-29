package com.android.virtualization.terminal

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import org.lineageos.pcterminal.core.Antigravity

/**
 * Handles `com.android.virtualization.terminal.action.SHARE_DIRECTORY` for Google Antigravity.
 * Delegates container startup and SSH key synchronization to `org.lineageos.pcterminal` before
 * returning RESULT_OK with a clean intent carrying data and extras (without grant flags).
 */
class AntigravityShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val caller = callingPackage ?: callingActivity?.packageName
        if (!Antigravity.isAuthorizedCaller(caller)) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        val replyIntent = Intent().apply {
            data = intent?.data
            intent?.extras?.let { putExtras(it) }
        }
        Thread {
            val ready = runCatching {
                contentResolver.call(INTERNAL_URI, Antigravity.METHOD_PREPARE_DIRECTORY_SHARE, null, null)
                    ?.getBoolean(Antigravity.KEY_RESULT, false) == true
            }.getOrDefault(false)
            runOnUiThread {
                setResult(if (ready) RESULT_OK else RESULT_CANCELED, replyIntent)
                finish()
            }
        }.start()
    }

    companion object {
        private val INTERNAL_URI: Uri = Uri.parse("content://${Antigravity.INTERNAL_PROVIDER_AUTHORITY}")
    }
}
