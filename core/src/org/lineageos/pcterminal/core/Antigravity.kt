package org.lineageos.pcterminal.core

/**
 * Contract between Google Antigravity (`com.google.android.apps.antigravity`) and Android's AVF terminal
 * provider (`com.android.virtualization.terminal.*`), backed by a PcTerminal Linux container.
 */
object Antigravity {
    const val PACKAGE = "com.google.android.apps.antigravity"
    const val TERMINAL_PACKAGE = "com.android.virtualization.terminal"
    const val PCTERMINAL_PACKAGE = "org.lineageos.pcterminal"
    const val PROVIDER_AUTHORITY = "com.android.virtualization.terminal.provider"
    const val INTERNAL_PROVIDER_AUTHORITY = "org.lineageos.pcterminal.antigravity.internal"
    const val ACTION_SHARE_DIRECTORY = "com.android.virtualization.terminal.action.SHARE_DIRECTORY"
    const val ACTION_VM_TERMINAL = "android.virtualization.VM_TERMINAL"

    const val METHOD_GET_VM_STATUS = "getVmStatus"
    const val METHOD_SET_AUTO_PORT_FORWARD = "setAutoPortForwardEnabled"
    const val METHOD_PREPARE_DIRECTORY_SHARE = "prepareDirectoryShare"
    const val METHOD_NOTIFY_CHANGE = "notifyChange"

    const val KEY_IS_INSTALLED = "is_installed"
    const val KEY_IS_RUNNING = "is_running"
    const val KEY_IS_INSTALLING = "is_installing"
    const val KEY_IS_FOREGROUND = "is_foreground"
    const val KEY_RESULT = "result"

    fun isAuthorizedCaller(callingPackage: String?): Boolean = callingPackage == PACKAGE

    fun isAuthorizedInternalCaller(callingPackage: String?, isSystemApp: Boolean): Boolean =
        (callingPackage == TERMINAL_PACKAGE && isSystemApp) || callingPackage == PACKAGE

    fun isAuthorizedNotifyCaller(callingPackage: String?, isSystemApp: Boolean): Boolean =
        callingPackage == PCTERMINAL_PACKAGE && isSystemApp
}

/** Status bundle returned to Antigravity for [Antigravity.METHOD_GET_VM_STATUS]. */
data class VmStatus(
    val isInstalled: Boolean,
    val isRunning: Boolean,
    val isInstalling: Boolean = false,
    val isForeground: Boolean = false,
) {
    companion object {
        val ABSENT = VmStatus(isInstalled = false, isRunning = false)
    }
}

/**
 * Pure-Kotlin coordinator behind `AntigravityProvider` and `AntigravityShareActivity`.
 * Starts the configured container on demand so pc-containerd syncs Antigravity's SSH public key and
 * ensures loopback sshd is listening on `127.0.0.1:2222`.
 */
object AntigravityBridge {
    fun <F> queryVmStatus(
        client: ContainerClient<F>,
        dns: List<String>,
        vpn: VpnNetwork?,
        autoStart: Boolean = true,
    ): VmStatus {
        val target = client.features().valueOrNull()?.antigravity ?: return VmStatus.ABSENT
        val containers = client.list().valueOrNull() ?: return VmStatus.ABSENT
        val container = containers.firstOrNull { it.name == target } ?: return VmStatus.ABSENT
        if (!autoStart) {
            return VmStatus(isInstalled = true, isRunning = container.state == ContainerState.RUNNING)
        }
        val started = client.start(container.name, dns, vpn) is DaemonResult.Ok
        return VmStatus(isInstalled = true, isRunning = started || container.state == ContainerState.RUNNING)
    }

    fun <F> prepareDirectoryShare(
        client: ContainerClient<F>,
        dns: List<String>,
        vpn: VpnNetwork?,
    ): Boolean {
        val status = queryVmStatus(client, dns, vpn, autoStart = true)
        return status.isInstalled && status.isRunning
    }
}
