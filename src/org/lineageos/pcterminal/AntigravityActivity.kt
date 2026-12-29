package org.lineageos.pcterminal

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import org.lineageos.pcterminal.core.Antigravity

/**
 * Handles `com.android.virtualization.terminal.action.SHARE_DIRECTORY` and
 * `android-terminal://start` handoffs from Google Antigravity, delegating container startup
 * and SSH configuration through `AntigravityProvider`.
 */
class AntigravityActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val callerPkg = launchedFromPackage ?: callingPackage ?: callingActivity?.packageName
        val callerUid = when {
            launchedFromUid != -1 -> launchedFromUid
            callerPkg != null -> runCatching { packageManager.getPackageUid(callerPkg, 0) }.getOrDefault(-1)
            else -> -1
        }
        if (!AntigravityProvider.isAuthorizedCaller(this, callerUid, callerPkg)) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        val action = intent?.action
        val data = intent?.data
        when {
            action == Intent.ACTION_VIEW &&
                data?.scheme == Antigravity.SCHEME_ANDROID_TERMINAL &&
                data.host == Antigravity.HOST_START -> handleStart(intent)
            action == Antigravity.ACTION_SHARE_DIRECTORY -> handleShareDirectory(intent)
            else -> {
                setResult(RESULT_CANCELED)
                finish()
            }
        }
    }

    private fun handleStart(launchIntent: Intent) {
        val scriptUri = launchIntent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
        if (scriptUri == null) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        Thread {
            val config = readSetupScript(scriptUri)?.let(Antigravity::parseSetupScript)
            if (config == null) {
                runOnUiThread {
                    setResult(RESULT_CANCELED)
                    finish()
                }
                return@Thread
            }
            val extras = Bundle().apply {
                putString(Antigravity.KEY_SSH_KEY, config.sshKey)
                putInt(Antigravity.KEY_SSH_PORT, config.sshPort)
            }
            val ready = runCatching {
                contentResolver.call(PROVIDER_URI, Antigravity.METHOD_START_VM, null, extras)
                    ?.getBoolean(Antigravity.KEY_RESULT, false) == true
            }.getOrDefault(false)
            runOnUiThread {
                setResult(if (ready) RESULT_OK else RESULT_CANCELED)
                finish()
            }
        }.start()
    }

    private fun handleShareDirectory(launchIntent: Intent) {
        // Return a clean reply without FLAG_GRANT_* flags.
        val replyIntent = Intent().apply {
            data = launchIntent.data
            launchIntent.extras?.let { putExtras(it) }
        }
        Thread {
            val ready = runCatching {
                contentResolver.call(PROVIDER_URI, Antigravity.METHOD_PREPARE_DIRECTORY_SHARE, null, null)
                    ?.getBoolean(Antigravity.KEY_RESULT, false) == true
            }.getOrDefault(false)
            runOnUiThread {
                setResult(if (ready) RESULT_OK else RESULT_CANCELED, replyIntent)
                finish()
            }
        }.start()
    }

    private fun readSetupScript(uri: Uri): String? = runCatching {
        contentResolver.openInputStream(uri)?.use { stream ->
            val buffer = ByteArray(MAX_SETUP_SCRIPT_BYTES)
            var total = 0
            while (total < buffer.size) {
                val read = stream.read(buffer, total, buffer.size - total)
                if (read <= 0) break
                total += read
            }
            String(buffer, 0, total, Charsets.UTF_8)
        }
    }.getOrNull()

    companion object {
        private val PROVIDER_URI: Uri = Uri.parse("content://${Antigravity.PROVIDER_AUTHORITY}")
        private const val MAX_SETUP_SCRIPT_BYTES = 16 * 1024
    }
}
