package org.lineageos.pcterminal.core

enum class ContainerState(val code: String) {
    RUNNING("running"),
    STOPPED("stopped");

    companion object {
        fun fromCode(code: Any?) = entries.firstOrNull { it.code == code } ?: STOPPED
    }
}

data class Container(
    val name: String,
    val distro: String,
    val release: String,
    val created: Long,
    val user: String,
    val state: ContainerState,
    /** /home/<user> is the container's own folder; Android's files are in /mnt/android (README, "Own home"). */
    val isOwnHome: Boolean = false,
    /** Whether its apps get the microphone (README, "Microphone"). */
    val microphone: MicrophoneChoice = MicrophoneChoice.ALLOW,
    /** systemd is its init, from the next start (README, "systemd"). */
    val isSystemd: Boolean = false,
    /** The device classes it gets (README, "Devices"), by the protocol's name; a class missing here is on. */
    val devices: Map<String, Boolean> = emptyMap(),
) {
    fun hasDeviceClass(name: String): Boolean = devices[name] ?: (name != DeviceClasses.ALSA)
}

/** The container_options values of the microphone: always allowed (the default), asked the first time, or never. */
enum class MicrophoneChoice(val code: String) {
    ASK("ask"),
    ALLOW("allow"),
    DENY("deny");

    companion object {
        fun fromCode(code: Any?): MicrophoneChoice = values().firstOrNull { it.code == code } ?: ALLOW
    }
}

/** A launch exec followed ("track"): running, or how it ended with the end of its stderr (README, "Launches"). */
data class LaunchStatus(val isRunning: Boolean, val status: Int = 0, val signal: Int = 0, val elapsedMs: Long = 0, val stderr: String = "")

/** What the last update check of a container found (README, "Updates"); a count is null when it is not known. */
data class UpdateStatus(
    val state: String,
    val packages: Long?,
    val systemFlatpaks: Long?,
    val flatpaks: Long?,
    val checked: Long?,
    val isFailed: Boolean,
) {
    /** A check or an upgrade runs now. */
    val isBusy: Boolean get() = state == STATE_CHECKING || state == STATE_UPGRADING

    /** Flatpak apps of both installations, null when no check counted them. */
    val flatpakCount: Long? get() = if (systemFlatpaks == null && flatpaks == null) null else (systemFlatpaks ?: 0) + (flatpaks ?: 0)

    /** The distro's packages, null when unknown (no check yet, or a distro that cannot count them: -1). */
    val packageCount: Long? get() = packages?.takeIf { it >= 0 }

    /** Everything a check found to update; 0 when nothing or nothing known. */
    val pendingCount: Long get() = (packageCount ?: 0) + (flatpakCount ?: 0)

    companion object {
        const val STATE_STOPPED = "stopped"
        const val STATE_IDLE = "idle"
        const val STATE_CHECKING = "checking"
        const val STATE_UPGRADING = "upgrading"
    }
}

/** The container_devices classes (PROTOCOL.md), in the order the manage page lists them. */
object DeviceClasses {
    const val ALSA = "alsa"
    val ALL = listOf("gpu", "kfd", "kvm", "usb", "serial", "hidraw", "input", "uinput", "tun", "camera", ALSA)
}

data class ContainerStats(
    val state: ContainerState,
    val memoryBytes: Long?,
    val cpuUsec: Long?,
    val pids: Long?,
    val diskBytes: Long?,
)

/** A USB device of the machine; [container] is the one that holds it (README, "USB devices and drives"). */
data class UsbDevice(
    val bus: Int,
    val dev: Int,
    val vendor: String,
    val product: String,
    val name: String,
    val isStorage: Boolean,
    val isAndroidMounted: Boolean,
    val container: String?,
    /** Not storage: every running container with the USB class on has it already (README, "Devices"). */
    val isAutomatic: Boolean = false,
) {
    /** The id as lsusb writes it. */
    val id: String get() = "$vendor:$product"
}

/** A disk on USB (`sda`) with its partitions; [isAndroidMounted] when Android has a file system of it mounted. */
data class UsbDisk(
    val name: String,
    val bytes: Long,
    val model: String,
    val partitions: List<String>,
    val isAndroidMounted: Boolean,
    val container: String?,
)

/** The active VPN's network id (netd's, 0 when there is none) and its name servers (README, "Network and VPN"). */
data class VpnNetwork(val netId: Int, val dns: List<String>) {
    companion object {
        val NONE = VpnNetwork(0, emptyList())
    }
}

/** The switches of the containers (README, "Gamepads, KVM and the VPN") and what the host has for them. */
data class Features(
    val isGamepads: Boolean,
    val isKvm: Boolean,
    val isVpnFollowed: Boolean,
    val isScreenReader: Boolean,
    val isKvmAvailable: Boolean,
    val gamepadNodes: Int,
    /** /dev/kfd for ROCm, /dev/uinput and /dev/net/tun: off until the person turns them on. */
    val isKfd: Boolean = false,
    val isUinput: Boolean = false,
    val isTun: Boolean = false,
    val isKfdAvailable: Boolean = false,
    /** Container serving Google Antigravity on 127.0.0.1:2222, or null when off. */
    val antigravity: String? = null,
)

/** A change of the switches: only the members that are not null are sent; empty [antigravity] turns it off. */
data class FeaturesUpdate(
    val isGamepads: Boolean? = null,
    val isKvm: Boolean? = null,
    val isVpnFollowed: Boolean? = null,
    val isScreenReader: Boolean? = null,
    val isKfd: Boolean? = null,
    val isUinput: Boolean? = null,
    val isTun: Boolean? = null,
    val antigravity: String? = null,
)

/** A shell on a pty: its pid inside the container and the pty master. */
data class Shell<F>(val pid: Long, val pty: F)

/** The daemon's error codes (PROTOCOL.md), plus UNREACHABLE when it cannot be talked to. */
enum class ContainerError(val code: String) {
    BAD_REQUEST("bad_request"),
    BAD_NAME("bad_name"),
    BAD_USER("bad_user"),
    NOT_FOUND("not_found"),
    EXISTS("exists"),
    RUNNING("running"),
    NO_FD("no_fd"),
    BAD_ARCHIVE("bad_archive"),
    NO_SPACE("no_space"),
    START_FAILED("start_failed"),
    EXEC_FAILED("exec_failed"),
    NO_ICON("no_icon"),
    NOT_RUNNING("not_running"),
    NO_DEVICE("no_device"),
    BUSY("busy"),
    SHARE_FAILED("share_failed"),
    DISABLED("disabled"),
    UNSUPPORTED("unsupported"),
    PROVISION_FAILED("provision_failed"),
    PROVISION_OFFLINE("provision_offline"),
    PROVISION_KEYS("provision_keys"),
    PROVISION_REFUSED("provision_refused"),
    IO("io"),
    CANCELLED("cancelled"),
    UNREACHABLE("unreachable"),

    /** Not a daemon code: vold did not let go of a drive, so the app did not ask for it to be shared. */
    UNMOUNT_FAILED("unmount_failed");

    companion object {
        fun fromCode(code: Any?) = entries.firstOrNull { it.code == code } ?: IO
    }
}

private val PROVISION_REASONS = setOf(ContainerError.PROVISION_OFFLINE, ContainerError.PROVISION_KEYS, ContainerError.PROVISION_REFUSED)

/** What a failed provision tells the person: the reason the daemon found, else only that it failed. */
fun ContainerError.toProvisionError(): ContainerError = takeIf { it in PROVISION_REASONS } ?: ContainerError.PROVISION_FAILED

sealed interface DaemonResult<T> {
    data class Ok<T>(val value: T) : DaemonResult<T>
    data class Failed<T>(val error: ContainerError) : DaemonResult<T>
}

fun <T> DaemonResult<T>.valueOrNull(): T? = (this as? DaemonResult.Ok)?.value
