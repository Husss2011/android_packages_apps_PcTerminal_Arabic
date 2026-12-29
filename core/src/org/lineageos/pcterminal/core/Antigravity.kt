package org.lineageos.pcterminal.core

/**
 * Contract between Google Antigravity (`com.google.android.apps.antigravity`) and Android's AVF terminal
 * interface (`com.android.virtualization.terminal.*`), backed by a PcTerminal Linux container.
 */
object Antigravity {
    const val PACKAGE = "com.google.android.apps.antigravity"
    const val GOOGLE_ANTIGRAVITY_CERT_SHA256 = "618fbe3ba053b7bc58d8b0e9899af7074af6f8a4005b4980d91d8ea842813215"
    val GOOGLE_ANTIGRAVITY_CERT_SHA256_BYTES: ByteArray = decodeHex(GOOGLE_ANTIGRAVITY_CERT_SHA256)

    const val PROVIDER_AUTHORITY = "com.android.virtualization.terminal.provider"
    const val URI_VM_STATUS = "content://com.android.virtualization.terminal.provider/vm_status"
    const val ACTION_SHARE_DIRECTORY = "com.android.virtualization.terminal.action.SHARE_DIRECTORY"
    const val SCHEME_ANDROID_TERMINAL = "android-terminal"
    const val HOST_START = "start"

    const val METHOD_GET_VM_STATUS = "getVmStatus"
    const val METHOD_SET_AUTO_PORT_FORWARD = "setAutoPortForwardEnabled"
    const val METHOD_START_VM = "startVm"
    const val METHOD_PREPARE_DIRECTORY_SHARE = "prepareDirectoryShare"

    const val KEY_IS_INSTALLED = "is_installed"
    const val KEY_IS_RUNNING = "is_running"
    const val KEY_IS_INSTALLING = "is_installing"
    const val KEY_IS_FOREGROUND = "is_foreground"
    const val KEY_RESULT = "result"
    const val KEY_SSH_KEY = "ssh_key"
    const val KEY_SSH_PORT = "ssh_port"

    const val DEFAULT_SSH_PORT = 2222
    const val MIN_SSH_PORT = 1024
    const val MAX_SSH_PORT = 65535

    private val SSH_KEY_PREFIXES = listOf("ssh-", "ecdsa-", "sk-")

    fun isAuthorizedCaller(callingPackage: String?, hasTrustedCertificate: Boolean): Boolean =
        callingPackage == PACKAGE && hasTrustedCertificate

    /** Validates an OpenSSH public key line, returning the trimmed key or null if malformed. */
    fun validateSshPublicKey(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (SSH_KEY_PREFIXES.none { trimmed.startsWith(it) }) return null
        if (trimmed.any { it.code !in 0x20..0x7e }) return null
        return trimmed
    }

    fun isValidSshPort(port: Int): Boolean = port in MIN_SSH_PORT..MAX_SSH_PORT

    /** Parses `SSH_PUB_KEY` and optional `SSH_PORT` from Antigravity's `setup_terminal.sh`. */
    fun parseSetupScript(script: String): SetupScriptConfig? {
        val rawKey = findAssignment(script, "SSH_PUB_KEY")?.let(::parseBashQuotedString) ?: return null
        val sshKey = validateSshPublicKey(rawKey) ?: return null
        val portRaw = findAssignment(script, "SSH_PORT")
        val sshPort = if (portRaw == null) {
            DEFAULT_SSH_PORT
        } else {
            parsePortValue(portRaw) ?: return null
        }
        return SetupScriptConfig(sshKey, sshPort)
    }

    private fun decodeHex(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "Odd hex length" }
        return ByteArray(hex.length / 2) { index ->
            hex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }

    private fun findAssignment(script: String, varName: String): String? {
        val prefix = "$varName="
        for (rawLine in script.lineSequence()) {
            val trimmed = rawLine.trimStart()
            val line = if (trimmed.startsWith("export ")) trimmed.substring(7).trimStart() else trimmed
            if (line.startsWith(prefix)) {
                return line.substring(prefix.length)
            }
        }
        return null
    }

    private fun parseBashQuotedString(rhs: String): String? {
        val trimmed = rhs.trimStart()
        if (trimmed.isEmpty()) return null
        val quote = trimmed[0]
        if (quote != '\'' && quote != '"') {
            return trimmed.takeWhile { !it.isWhitespace() && it != '#' && it != ';' }
        }
        val out = StringBuilder()
        var i = 1
        while (i < trimmed.length) {
            val ch = trimmed[i]
            if (quote == '\'') {
                if (ch == '\'' && trimmed.startsWith("'\\''", i)) {
                    out.append('\'')
                    i += 4
                    continue
                }
                if (ch == '\'') {
                    val tail = trimmed.substring(i + 1).trim()
                    if (tail.isNotEmpty() && !tail.startsWith("#")) return null
                    return out.toString()
                }
                out.append(ch)
                i++
            } else {
                if (ch == '\\' && i + 1 < trimmed.length) {
                    out.append(trimmed[i + 1])
                    i += 2
                    continue
                }
                if (ch == '"') {
                    val tail = trimmed.substring(i + 1).trim()
                    if (tail.isNotEmpty() && !tail.startsWith("#")) return null
                    return out.toString()
                }
                out.append(ch)
                i++
            }
        }
        return null
    }

    private fun parsePortValue(rhs: String): Int? {
        val trimmed = rhs.trim()
        val token = when {
            trimmed.startsWith("\"") -> parseSimpleQuoted(trimmed, '"') ?: return null
            trimmed.startsWith("'") -> parseSimpleQuoted(trimmed, '\'') ?: return null
            else -> trimmed.takeWhile { !it.isWhitespace() && it != '#' && it != ';' }
        }
        val port = token.toIntOrNull() ?: return null
        return port.takeIf(::isValidSshPort)
    }

    private fun parseSimpleQuoted(s: String, quote: Char): String? {
        val end = s.indexOf(quote, startIndex = 1)
        if (end < 0) return null
        val tail = s.substring(end + 1).trim()
        if (tail.isNotEmpty() && !tail.startsWith("#")) return null
        return s.substring(1, end)
    }
}

/** Parsed SSH configuration from Antigravity's `setup_terminal.sh`. */
data class SetupScriptConfig(val sshKey: String, val sshPort: Int)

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
 * Pure-Kotlin coordinator behind `AntigravityProvider` and `AntigravityActivity`.
 * Reads VM status without side effects and wakes the configured container on demand via `antigravity`.
 */
object AntigravityBridge {
    fun <F> queryVmStatus(client: ContainerClient<F>): VmStatus {
        val target = client.features().valueOrNull()?.antigravity ?: return VmStatus.ABSENT
        val containers = client.list().valueOrNull() ?: return VmStatus.ABSENT
        val container = containers.firstOrNull { it.name == target } ?: return VmStatus.ABSENT
        return VmStatus(isInstalled = true, isRunning = container.state == ContainerState.RUNNING)
    }

    fun <F> startVm(
        client: ContainerClient<F>,
        dns: List<String>,
        vpn: VpnNetwork?,
        sshKey: String? = null,
        sshPort: Int? = null,
    ): Boolean = client.startAntigravity(dns, vpn, sshKey, sshPort) is DaemonResult.Ok

    fun <F> prepareDirectoryShare(
        client: ContainerClient<F>,
        dns: List<String>,
        vpn: VpnNetwork?,
    ): Boolean = client.startAntigravity(dns, vpn) is DaemonResult.Ok
}
