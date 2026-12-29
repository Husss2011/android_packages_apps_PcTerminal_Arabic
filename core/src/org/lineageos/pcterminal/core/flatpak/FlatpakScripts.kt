package org.lineageos.pcterminal.core.flatpak

/**
 * Flatpak's two installations in a container (README, "Session", Flatpak): the person's own (`--user`, at
 * `FLATPAK_USER_DIR=/var/lib/flatpak-user`, where the store installs) and the system one (`--system`, changed as
 * the container's root, so no polkit prompt is involved).
 */
enum class Installation(val code: String, val flag: String, val isRoot: Boolean) {
    USER("user", "--user", false),
    SYSTEM("system", "--system", true);

    companion object {
        fun fromCode(code: String): Installation? = entries.firstOrNull { it.code == code }
    }
}

data class InstalledApp(
    val appId: String,
    val name: String,
    val version: String,
    val branch: String,
    val installation: Installation,
    val origin: String,
)

data class AppUpdate(val appId: String, val version: String, val installation: Installation)

/** A shell script for the container, run on a pty as its root or as its user. */
data class FlatpakTask(val script: String, val isRoot: Boolean)

/**
 * The flatpak commands of the store, as scripts for pc-containerd's `exec` with a pty (PROTOCOL.md). `exec` reports
 * no exit status, so [argvOf] prints a mark with it at the end of the output and [findExitStatus] reads it back,
 * the same way as PcPrint's printer drivers. Only ids [Flathub.isAppId] accepts reach a script.
 */
object FlatpakScripts {
    const val FLATHUB_REPO = "https://dl.flathub.org/repo/flathub.flatpakrepo"
    private const val EXIT_MARK = "__PCSTORE_EXIT="

    /** Exit status of [detect] when flatpak is missing. */
    const val MISSING = 3

    private const val ADD_FLATHUB = "flatpak --user remote-add --if-not-exists flathub $FLATHUB_REPO"
    private const val LIST_COLUMNS = "application,name,version,branch,installation,origin"

    /**
     * Installing flatpak itself, as root, by the distribution's package manager (the distributions of
     * containerd/src/basepkgs.c). Arch updates the whole system with it: a partial upgrade is not supported there.
     */
    private val PACKAGE_MANAGERS: Map<String, String> = buildMap {
        val apt = "export DEBIAN_FRONTEND=noninteractive; apt-get update && apt-get install -y flatpak"
        val dnf = "dnf -y install flatpak"
        val pacman = "pacman -Syu --needed --noconfirm flatpak"
        listOf("debian", "ubuntu", "mint", "kali", "devuan").forEach { put(it, apt) }
        listOf("fedora", "centos", "almalinux", "rockylinux", "oracle", "openeuler", "amazonlinux").forEach { put(it, dnf) }
        listOf("archlinux", "cachyos").forEach { put(it, pacman) }
        put("alpine", "apk update && apk add flatpak")
        put("opensuse", "zypper -n --gpg-auto-import-keys install --no-recommends flatpak")
        put("voidlinux", "xbps-install -Sy flatpak")
    }

    fun argvOf(script: String): List<String> = listOf("/bin/sh", "-c", "( $script ); echo $EXIT_MARK$?")

    /** The status the mark reports, or null when the output stopped before it. */
    fun findExitStatus(output: String): Int? = output.lineSequence().map { it.trim('\r', ' ') }
        .lastOrNull { it.startsWith(EXIT_MARK) }?.removePrefix(EXIT_MARK)?.toIntOrNull()

    /** The output without the mark line. */
    fun stripMark(output: String): String = output.lineSequence().filterNot { it.trim('\r', ' ').startsWith(EXIT_MARK) }.joinToString("\n")

    fun detect(): FlatpakTask = FlatpakTask("command -v flatpak >/dev/null 2>&1 || exit $MISSING", isRoot = false)

    fun canInstallFlatpak(distro: String): Boolean = distro in PACKAGE_MANAGERS

    fun installFlatpak(distro: String): FlatpakTask? = PACKAGE_MANAGERS[distro]?.let { FlatpakTask(it, isRoot = true) }

    /** Flathub for the person's installation; pc-containerd adds it at start too, but only once the network is there. */
    fun addFlathub(): FlatpakTask = FlatpakTask(ADD_FLATHUB, isRoot = false)

    fun install(appId: String): FlatpakTask = FlatpakTask("$ADD_FLATHUB && flatpak --user install -y flathub ${checked(appId)}", isRoot = false)

    fun update(appId: String, installation: Installation): FlatpakTask =
        FlatpakTask("flatpak ${installation.flag} update -y ${checked(appId)}", installation.isRoot)

    /** Everything of one installation, the runtimes too. */
    fun updateAll(installation: Installation): FlatpakTask = FlatpakTask("flatpak ${installation.flag} update -y", installation.isRoot)

    /** Removes the app, then the runtimes nothing uses any more. Its data in the home stays. */
    fun uninstall(appId: String, installation: Installation): FlatpakTask = FlatpakTask(
        "flatpak ${installation.flag} uninstall -y ${checked(appId)} && flatpak ${installation.flag} uninstall -y --unused",
        installation.isRoot,
    )

    /**
     * Starts the app in a session of its own, so it outlives the pty this script runs on (closing the pty hangs it
     * up); the window comes back through the compositor like any Linux app's.
     */
    fun open(appId: String): FlatpakTask = FlatpakTask(
        "S=\$(command -v setsid); nohup \$S flatpak run ${checked(appId)} >/dev/null 2>&1 </dev/null &",
        isRoot = false,
    )

    /** Both installations' apps, tab separated (no terminal behind the command substitution, so no table). */
    fun list(): FlatpakTask = FlatpakTask(
        "command -v flatpak >/dev/null 2>&1 || exit $MISSING; " +
            "out=\$(flatpak list --app --columns=$LIST_COLUMNS 2>/dev/null) || exit 1; printf '%s\\n' \"\$out\"",
        isRoot = false,
    )

    /**
     * The apps with an update, under a `@@user` and a `@@system` line. Fails only when neither installation could
     * be checked (offline, most of the time).
     */
    fun updates(): FlatpakTask {
        val check = { installation: Installation ->
            "echo $SECTION${installation.code}; out=\$(flatpak ${installation.flag} remote-ls --updates --app " +
                "--columns=application,version 2>/dev/null) && printf '%s\\n' \"\$out\" && ok=0"
        }
        return FlatpakTask(
            "command -v flatpak >/dev/null 2>&1 || exit $MISSING; ok=1; ${check(Installation.USER)}; ${check(Installation.SYSTEM)}; exit \$ok",
            isRoot = false,
        )
    }

    fun parseInstalled(output: String): List<InstalledApp> = rowsOf(output).mapNotNull { columns ->
        val installation = Installation.fromCode(columns.getOrElse(INSTALLATION_COLUMN) { "" }) ?: return@mapNotNull null
        val appId = columns[0].takeIf(Flathub::isAppId) ?: return@mapNotNull null
        InstalledApp(appId, columns.getOrElse(1) { appId }.ifBlank { appId }, columns.getOrElse(2) { "" }, columns.getOrElse(3) { "" },
            installation, columns.getOrElse(5) { "" })
    }.distinctBy { it.appId to it.installation }

    fun parseUpdates(output: String): List<AppUpdate> {
        var installation: Installation? = null
        val updates = mutableListOf<AppUpdate>()
        for (line in stripMark(output).lineSequence().map { it.trim('\r', ' ') }) {
            if (line.startsWith(SECTION)) {
                installation = Installation.fromCode(line.removePrefix(SECTION))
                continue
            }
            val columns = line.split('\t').map { it.trim() }
            val appId = columns[0].takeIf(Flathub::isAppId) ?: continue
            installation?.let { updates.add(AppUpdate(appId, columns.getOrElse(1) { "" }, it)) }
        }
        return updates.distinctBy { it.appId to it.installation }
    }

    private fun rowsOf(output: String): List<List<String>> = stripMark(output).lineSequence()
        .map { it.trim('\r') }.filter { '\t' in it }.map { line -> line.split('\t').map { it.trim() } }.toList()

    private fun checked(appId: String): String = appId.also { require(Flathub.isAppId(it)) { "not an app id" } }

    private const val SECTION = "@@"
    private const val INSTALLATION_COLUMN = 4
}

/**
 * How far a flatpak install or update is, read from what it prints on its terminal: "Installing 2/3… 45%" lines
 * drawn over each other with carriage returns and color codes. Best effort: null when nothing says it yet.
 */
object FlatpakProgress {
    private val ESCAPES = Regex("\u001B\\[[0-9;?]*[A-Za-z]|\u001B\\][^\u0007]*\u0007")
    private val STEP_AND_PERCENT = Regex("(\\d+)/(\\d+)\\D[^%\\n]*?(\\d{1,3})%")
    private val PERCENT = Regex("(\\d{1,3})%")

    fun parse(output: String): Float? {
        val last = ESCAPES.replace(output, "").split('\r', '\n').map { it.trim() }.lastOrNull { PERCENT.containsMatchIn(it) } ?: return null
        val step = STEP_AND_PERCENT.findAll(last).lastOrNull()
        val percent = (step?.groupValues?.get(3) ?: PERCENT.findAll(last).last().groupValues[1]).toFloat().coerceIn(0f, 100f) / 100f
        val (done, total) = step?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() } ?: (1 to 1)
        if (total <= 0 || done !in 1..total) return percent
        return ((done - 1) + percent) / total
    }
}
