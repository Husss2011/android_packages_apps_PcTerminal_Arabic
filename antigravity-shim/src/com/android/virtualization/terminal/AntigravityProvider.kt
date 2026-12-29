package com.android.virtualization.terminal

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ApplicationInfo
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import org.lineageos.pcterminal.core.Antigravity

/**
 * Public AVF terminal provider (`com.android.virtualization.terminal.provider`) that delegates to
 * `org.lineageos.pcterminal.antigravity.internal` and relays observer notifications from PcTerminal.
 */
class AntigravityProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val caller = callingPackage
        if (method == Antigravity.METHOD_NOTIFY_CHANGE) {
            if (!Antigravity.isAuthorizedNotifyCaller(caller, isSystemApp(caller))) {
                throw SecurityException("Caller $caller is not authorized to notify ${Antigravity.PROVIDER_AUTHORITY}")
            }
            context?.contentResolver?.notifyChange(PUBLIC_URI, null)
            return Bundle()
        }
        requireAuthorized(caller)
        return context?.contentResolver?.call(INTERNAL_URI, method, arg, extras) ?: fallbackBundle(method)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        requireAuthorized(callingPackage)
        return null
    }

    override fun getType(uri: Uri): String? {
        requireAuthorized(callingPackage)
        return null
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        requireAuthorized(callingPackage)
        return null
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        requireAuthorized(callingPackage)
        return 0
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
        requireAuthorized(callingPackage)
        return 0
    }

    private fun requireAuthorized(caller: String?) {
        if (!Antigravity.isAuthorizedCaller(caller)) {
            throw SecurityException("Caller $caller is not authorized to access ${Antigravity.PROVIDER_AUTHORITY}")
        }
    }

    private fun isSystemApp(pkg: String?): Boolean {
        if (pkg == null) return false
        val pm = context?.packageManager ?: return false
        return runCatching {
            (pm.getApplicationInfo(pkg, 0).flags and ApplicationInfo.FLAG_SYSTEM) != 0
        }.getOrDefault(false)
    }

    private fun fallbackBundle(method: String): Bundle = when (method) {
        Antigravity.METHOD_GET_VM_STATUS -> Bundle().apply {
            putBoolean(Antigravity.KEY_IS_INSTALLED, false)
            putBoolean(Antigravity.KEY_IS_RUNNING, false)
            putBoolean(Antigravity.KEY_IS_INSTALLING, false)
            putBoolean(Antigravity.KEY_IS_FOREGROUND, false)
        }
        Antigravity.METHOD_SET_AUTO_PORT_FORWARD -> Bundle().apply {
            putBoolean(Antigravity.KEY_RESULT, false)
        }
        else -> Bundle()
    }

    companion object {
        private val PUBLIC_URI: Uri = Uri.parse("content://${Antigravity.PROVIDER_AUTHORITY}")
        private val INTERNAL_URI: Uri = Uri.parse("content://${Antigravity.INTERNAL_PROVIDER_AUTHORITY}")
    }
}
