package org.lineageos.pcterminal

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import org.lineageos.pcterminal.core.Antigravity
import org.lineageos.pcterminal.core.AntigravityBridge
import org.lineageos.pcterminal.core.DaemonResult
import org.lineageos.pcterminal.core.VmStatus
import org.lineageos.pcterminal.core.valueOrNull

/**
 * AVF terminal provider (`com.android.virtualization.terminal.provider`) exposed to Google Antigravity,
 * backed by the container chosen in Settings.
 */
class AntigravityProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val app = requireAuthorized()
        return when (method) {
            Antigravity.METHOD_GET_VM_STATUS -> queryStatus().toBundle()
            // pc-containerd containers share the host network namespace, so container ports are already reachable on loopback.
            Antigravity.METHOD_SET_AUTO_PORT_FORWARD -> resultBundle(true)
            Antigravity.METHOD_START_VM -> handleStartVm(app, extras)
            Antigravity.METHOD_PREPARE_DIRECTORY_SHARE -> {
                val ready = prepareShare(app)
                if (ready) notifyChange(app)
                resultBundle(ready)
            }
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

    private fun requireAuthorized(): Context {
        val app = context ?: throw SecurityException("Provider context unavailable")
        val uid = Binder.getCallingUid()
        val caller = callingPackage
        if (!isAuthorizedCaller(app, uid, caller)) {
            throw SecurityException("Caller $caller (uid=$uid) is not authorized to access ${Antigravity.PROVIDER_AUTHORITY}")
        }
        return app
    }

    private fun handleStartVm(app: Context, extras: Bundle?): Bundle {
        val sshKey = if (extras?.containsKey(Antigravity.KEY_SSH_KEY) == true) {
            val raw = extras.getString(Antigravity.KEY_SSH_KEY) ?: return resultBundle(false)
            Antigravity.validateSshPublicKey(raw) ?: return resultBundle(false)
        } else {
            null
        }
        val sshPort = if (extras?.containsKey(Antigravity.KEY_SSH_PORT) == true) {
            val port = extras.getInt(Antigravity.KEY_SSH_PORT)
            if (!Antigravity.isValidSshPort(port)) return resultBundle(false)
            port
        } else {
            null
        }
        val ready = startVm(app, sshKey, sshPort)
        if (ready) notifyChange(app)
        return resultBundle(ready)
    }

    private fun queryStatus(): VmStatus =
        DaemonConnection.withClient { client ->
            DaemonResult.Ok(AntigravityBridge.queryVmStatus(client))
        }.valueOrNull() ?: VmStatus.ABSENT

    private fun startVm(app: Context, sshKey: String?, sshPort: Int?): Boolean {
        val dns = findDnsServers(app.applicationContext)
        val vpn = findVpnNetwork(app.applicationContext)
        return DaemonConnection.withClient { client ->
            DaemonResult.Ok(AntigravityBridge.startVm(client, dns, vpn, sshKey, sshPort))
        }.valueOrNull() == true
    }

    private fun prepareShare(app: Context): Boolean {
        val dns = findDnsServers(app.applicationContext)
        val vpn = findVpnNetwork(app.applicationContext)
        return DaemonConnection.withClient { client ->
            DaemonResult.Ok(AntigravityBridge.prepareDirectoryShare(client, dns, vpn))
        }.valueOrNull() == true
    }

    companion object {
        val VM_STATUS_URI: Uri = Uri.parse(Antigravity.URI_VM_STATUS)

        fun notifyChange(context: Context) {
            context.contentResolver.notifyChange(VM_STATUS_URI, null)
        }

        fun isAuthorizedCaller(context: Context, callingUid: Int, callingPackage: String?): Boolean {
            if (callingUid == Process.myUid()) return true
            if (callingPackage == null) return false
            val pm = context.packageManager
            val uidMatches = runCatching { pm.getPackageUid(callingPackage, 0) == callingUid }.getOrDefault(false)
            val hasCert = runCatching {
                pm.hasSigningCertificate(
                    callingPackage,
                    Antigravity.GOOGLE_ANTIGRAVITY_CERT_SHA256_BYTES,
                    PackageManager.CERT_INPUT_SHA256,
                )
            }.getOrDefault(false)
            return uidMatches && Antigravity.isAuthorizedCaller(callingPackage, hasCert)
        }
    }
}

private fun resultBundle(result: Boolean): Bundle = Bundle().apply {
    putBoolean(Antigravity.KEY_RESULT, result)
}

private fun VmStatus.toBundle(): Bundle = Bundle().apply {
    putBoolean(Antigravity.KEY_IS_INSTALLED, isInstalled)
    putBoolean(Antigravity.KEY_IS_RUNNING, isRunning)
    putBoolean(Antigravity.KEY_IS_INSTALLING, isInstalling)
    putBoolean(Antigravity.KEY_IS_FOREGROUND, isForeground)
}
