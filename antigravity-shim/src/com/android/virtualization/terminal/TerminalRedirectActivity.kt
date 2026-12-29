package com.android.virtualization.terminal

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import org.lineageos.pcterminal.core.Antigravity

/**
 * Redirects `android.virtualization.VM_TERMINAL` launches to CapivaOS PcTerminal without adding
 * a duplicate launcher icon to the app drawer.
 */
class TerminalRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        packageManager.getLaunchIntentForPackage(Antigravity.PCTERMINAL_PACKAGE)?.let { launch ->
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { startActivity(launch) }
        }
        finish()
    }
}
