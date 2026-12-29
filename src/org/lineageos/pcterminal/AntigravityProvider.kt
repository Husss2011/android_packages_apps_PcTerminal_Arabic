package org.lineageos.pcterminal

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ApplicationInfo
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import org.lineageos.pcterminal.core.Antigravity
import org.lineageos.pcterminal.core.AntigravityBridge
import org.lineageos.pcterminal.core.DaemonResult
import org.lineageos.pcterminal.core.VmStatus
import org.lineageos.pcterminal.core.valueOrNull

/**
 * Internal bridge provider (`org.lineageos.pcterminal.antigravity.internal`) queried by the
 * `com.android.virtualization.terminal` shim APK so Google Antigravity can manage and wake the
 * container chosen in Settings.
 */
class AntigravityProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        requireAuthorized()
        return when (method) {
            Antigravity.METHOD_GET_VM_STATUS -> queryStatus().toBundle()
            // pc-containerd containers share the host network namespace, so container ports are already reachable on loopback.
            Antigravity.METHOD_SET_AUTO_PORT_FORWARD -> Bundle().apply { putBoolean(Antigravity.KEY_RESULT, true) }
            Antigravity.METHOD_PREPARE_DIRECTORY_SHARE -> Bundle().apply { putBoolean(Antigravity.KEY_RESULT, prepareShare()) }
            else -> Bundle()
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        requireAuthorized()
        return null
    }

    override fun getType(uri: Uri): String? {
        requireAuthorized()
        return null
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        requireAuthorized()
        return null
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        requireAuthorized()
        return 0
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
        requireAuthorized()
        return 0
    }

    private fun requireAuthorized() {
        val caller = callingPackage
        val isSystem = caller != null && (context?.packageManager?.let { pm ->
            runCatching { (pm.getApplicationInfo(caller, 0).flags and ApplicationInfo.FLAG_SYSTEM) != 0 }.getOrDefault(false)
        } ?: false)
        if (!Antigravity.isAuthorizedInternalCaller(caller, isSystem)) {
            throw SecurityException("Caller $caller is not authorized to access ${Antigravity.INTERNAL_PROVIDER_AUTHORITY}")
        }
    }

    private fun queryStatus(): VmStatus {
        val app = context?.applicationContext ?: return VmStatus.ABSENT
        val dns = findDnsServers(app)
        val vpn = findVpnNetwork(app)
        return DaemonConnection.withClient { client ->
            DaemonResult.Ok(AntigravityBridge.queryVmStatus(client, dns, vpn, autoStart = true))
        }.valueOrNull() ?: VmStatus.ABSENT
    }

    private fun prepareShare(): Boolean {
        val app = context?.applicationContext ?: return false
        val dns = findDnsServers(app)
        val vpn = findVpnNetwork(app)
        return DaemonConnection.withClient { client ->
            DaemonResult.Ok(AntigravityBridge.prepareDirectoryShare(client, dns, vpn))
        }.valueOrNull() == true
    }

    companion object {
        private val PUBLIC_URI: Uri = Uri.parse("content://${Antigravity.PROVIDER_AUTHORITY}")

        fun notifyChange(context: Context) {
            runCatching {
                context.contentResolver.call(PUBLIC_URI, Antigravity.METHOD_NOTIFY_CHANGE, null, null)
            }
        }
    }
}

private fun VmStatus.toBundle(): Bundle = Bundle().apply {
    putBoolean(Antigravity.KEY_IS_INSTALLED, isInstalled)
    putBoolean(Antigravity.KEY_IS_RUNNING, isRunning)
    putBoolean(Antigravity.KEY_IS_INSTALLING, isInstalling)
    putBoolean(Antigravity.KEY_IS_FOREGROUND, isForeground)
}
