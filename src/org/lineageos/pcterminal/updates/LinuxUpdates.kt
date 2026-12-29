package org.lineageos.pcterminal.updates

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import org.lineageos.pcterminal.DaemonConnection
import org.lineageos.pcterminal.MainActivity
import org.lineageos.pcterminal.R
import org.lineageos.pcterminal.core.ContainerError
import org.lineageos.pcterminal.core.ContainerState
import org.lineageos.pcterminal.core.DaemonResult
import org.lineageos.pcterminal.core.UpdateStatus
import org.lineageos.pcterminal.core.valueOrNull
import org.lineageos.pcterminal.findDnsServers
import org.lineageos.pcterminal.findVpnNetwork

/**
 * The person's choice and what is in flight, per Android user: whether the daily check runs (off by default), and the
 * containers whose check or upgrade the follow job still waits for, with when the check was asked.
 */
class LinuxUpdatePrefs(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var isCheckingDaily: Boolean
        get() = prefs.getBoolean(KEY_DAILY, false)
        set(value) = prefs.edit().putBoolean(KEY_DAILY, value).apply()

    var checking: Set<String>
        get() = prefs.getStringSet(KEY_CHECKING, null).orEmpty().toSet()
        set(value) = prefs.edit().putStringSet(KEY_CHECKING, value).apply()

    var upgrading: Set<String>
        get() = prefs.getStringSet(KEY_UPGRADING, null).orEmpty().toSet()
        set(value) = prefs.edit().putStringSet(KEY_UPGRADING, value).apply()

    /** Unix time of the last daily check: a result older than it is an earlier check's. */
    var checkAskedAt: Long
        get() = prefs.getLong(KEY_ASKED_AT, 0)
        set(value) = prefs.edit().putLong(KEY_ASKED_AT, value).apply()

    /** Follow rounds without an end; the follow job gives up after FOLLOW_ROUNDS_MAX. */
    var followRounds: Int
        get() = prefs.getInt(KEY_ROUNDS, 0)
        set(value) = prefs.edit().putInt(KEY_ROUNDS, value).apply()

    private companion object {
        const val PREFS = "linux_updates"
        const val KEY_DAILY = "daily_check"
        const val KEY_CHECKING = "checking"
        const val KEY_UPGRADING = "upgrading"
        const val KEY_ASKED_AT = "check_asked_at"
        const val KEY_ROUNDS = "follow_rounds"
    }
}

/**
 * Updates of the distro's packages in the containers (README, "Linux updates"), through pc-containerd's `updates` and
 * `upgrade`. While the switch on the Settings page is on, a daily job asks every RUNNING container for a check (a check
 * never starts one); the daemon checks in the background, and a follow job reads the results a minute later, again
 * until every check ended. A container with updates gets a notification "Updates for <container>" with an Update
 * action, which starts `upgrade`; its end is told on the same notification.
 *
 * Ids: the app store keeps 52901 to 52909 (store/UpdateCheck.kt); these are 52910 and up, on a channel of their own.
 * One notification per container: the id is always [NOTIFICATION_ID] and the tag is the container's name.
 */
object LinuxUpdates {
    const val CHECK_JOB_ID = 52910
    const val FOLLOW_JOB_ID = 52911
    const val NOTIFICATION_ID = 52910
    const val CHANNEL = "linux_updates"
    private const val DAY_MS = 24L * 60 * 60 * 1000
    private const val FOLLOW_DELAY_MS = 60_000L

    // An upgrade can take long on a slow connection: two hours of minutes, then the job stops asking.
    private const val FOLLOW_ROUNDS_MAX = 120

    fun schedule(context: Context, isOn: Boolean) {
        LinuxUpdatePrefs(context).isCheckingDaily = isOn
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        if (!isOn) return scheduler.cancel(CHECK_JOB_ID)
        if (scheduler.getPendingJob(CHECK_JOB_ID) != null) return
        val job = JobInfo.Builder(CHECK_JOB_ID, ComponentName(context, LinuxUpdatesJob::class.java))
            .setPeriodic(DAY_MS)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .build()
        scheduler.schedule(job)
    }

    /** The daily job: a check in every running container, read back by the follow job. */
    fun checkRunning(context: Context) {
        val running = DaemonConnection.withClient { it.list() }.valueOrNull().orEmpty().filter { it.state == ContainerState.RUNNING }
        val asked = running.filter { DaemonConnection.withClient { client -> client.updates(it.name, check = true) } is DaemonResult.Ok }
        if (asked.isEmpty()) return
        val prefs = LinuxUpdatePrefs(context)
        prefs.checkAskedAt = System.currentTimeMillis() / 1000
        prefs.checking = prefs.checking + asked.map { it.name }
        follow(context)
    }

    /**
     * The Update action and button: the container starts with the current network, then upgrades in the background.
     * [isTellingFailure] posts a failure on the notification (the Manage page shows its own message instead).
     */
    fun startUpgrade(context: Context, name: String, isTellingFailure: Boolean = true): DaemonResult<Unit> {
        val dns = findDnsServers(context)
        val vpn = findVpnNetwork(context)
        val result = DaemonConnection.withClient { client ->
            val started = client.start(name, dns, vpn)
            if (started is DaemonResult.Failed) started else client.upgrade(name)
        }
        if (result is DaemonResult.Failed) {
            if (isTellingFailure) post(context, name, context.getString(R.string.linux_updates_start_failed, name), withAction = true)
            return result
        }
        val prefs = LinuxUpdatePrefs(context)
        prefs.upgrading = prefs.upgrading + name
        prefs.checking = prefs.checking - name
        post(context, name, context.getString(R.string.linux_updates_upgrading, name), isOngoing = true)
        follow(context)
        return result
    }

    /**
     * The follow job a minute from now (FOLLOW_DELAY_MS), in place of a pending one. Called at the end of the follow job
     * itself too: JobScheduler then stops the running one (its work is done) and keeps the new one.
     */
    private fun follow(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        val job = JobInfo.Builder(FOLLOW_JOB_ID, ComponentName(context, LinuxUpdatesJob::class.java))
            .setMinimumLatency(FOLLOW_DELAY_MS)
            .build()
        scheduler.schedule(job)
    }

    /** The follow job: what ended is told, what still runs is asked again later. */
    fun readResults(context: Context) {
        val prefs = LinuxUpdatePrefs(context)
        val checking = prefs.checking.filterNot { readEnded(context, it, this::onCheckEnded) }.toSet()
        val upgrading = prefs.upgrading.filterNot { readEnded(context, it, this::onUpgradeEnded) }.toSet()
        prefs.checking = checking
        prefs.upgrading = upgrading
        val isWaiting = (checking.isNotEmpty() || upgrading.isNotEmpty()) && prefs.followRounds < FOLLOW_ROUNDS_MAX
        prefs.followRounds = if (isWaiting) prefs.followRounds + 1 else 0
        if (isWaiting) follow(context)
        if (!isWaiting) {
            prefs.checking = emptySet()
            prefs.upgrading = emptySet()
        }
    }

    /** True when the container's check or upgrade is over (told through [onEnded]) or the container is gone. */
    private fun readEnded(context: Context, name: String, onEnded: (Context, String, UpdateStatus) -> Unit): Boolean {
        val result = DaemonConnection.withClient { it.updates(name) }
        val status = result.valueOrNull() ?: return (result as? DaemonResult.Failed)?.error != ContainerError.UNREACHABLE
        if (status.isBusy) return false
        onEnded(context, name, status)
        return true
    }

    private fun onCheckEnded(context: Context, name: String, status: UpdateStatus) {
        val isCurrent = status.state == UpdateStatus.STATE_IDLE && (status.checked ?: 0) >= LinuxUpdatePrefs(context).checkAskedAt
        if (!isCurrent || status.isFailed) return
        if (status.pendingCount == 0L) return cancel(context, name)
        post(context, name, context.getString(R.string.linux_updates_found, name), withAction = true, status = status)
    }

    private fun onUpgradeEnded(context: Context, name: String, status: UpdateStatus) {
        val text = if (status.isFailed) R.string.linux_updates_upgrade_failed else R.string.linux_updates_upgrade_done
        post(context, name, context.getString(text, name), withAction = status.isFailed)
    }

    fun cancel(context: Context, name: String) {
        context.getSystemService(NotificationManager::class.java)?.cancel(name, NOTIFICATION_ID)
    }

    private fun post(
        context: Context,
        name: String,
        title: String,
        withAction: Boolean = false,
        isOngoing: Boolean = false,
        status: UpdateStatus? = null,
    ) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.linux_updates_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val open = Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_SHOW_MANAGE, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val builder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setOngoing(isOngoing)
            .setAutoCancel(!isOngoing)
        status?.let { builder.setContentText(describeCounts(context, it)) }
        if (withAction) builder.addAction(buildUpdateAction(context, name))
        manager.notify(name, NOTIFICATION_ID, builder.build())
    }

    /** "12 packages, 3 Flatpak apps": the parts the check could count. */
    fun describeCounts(context: Context, status: UpdateStatus): String = listOfNotNull(
        status.packageCount?.takeIf { it > 0 }?.let { context.resources.getQuantityString(R.plurals.linux_updates_packages, it.toInt(), it.toInt()) },
        status.flatpakCount?.takeIf { it > 0 }?.let { context.resources.getQuantityString(R.plurals.linux_updates_flatpaks, it.toInt(), it.toInt()) },
    ).joinToString(", ")

    // One PendingIntent per container: extras do not tell PendingIntents apart, the request code does.
    private fun buildUpdateAction(context: Context, name: String): Notification.Action {
        val intent = Intent(context, LinuxUpdateReceiver::class.java).putExtra(LinuxUpdateReceiver.EXTRA_CONTAINER, name)
        val pending = PendingIntent.getBroadcast(context, name.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_launcher_foreground), context.getString(R.string.linux_updates_action_update), pending).build()
    }
}

/** The daily check ([LinuxUpdates.CHECK_JOB_ID]) and the follow job ([LinuxUpdates.FOLLOW_JOB_ID]), by job id. */
class LinuxUpdatesJob : JobService() {
    private val work: Map<Int, (Context) -> Unit> = mapOf(
        LinuxUpdates.CHECK_JOB_ID to LinuxUpdates::checkRunning,
        LinuxUpdates.FOLLOW_JOB_ID to LinuxUpdates::readResults,
    )

    override fun onStartJob(params: JobParameters): Boolean {
        val task = work[params.jobId] ?: return false
        Thread {
            runCatching { task(this) }
            jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false
}

/** The notification's Update action: pc-containerd upgrades the container in the background. */
class LinuxUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val name = intent.getStringExtra(EXTRA_CONTAINER) ?: return
        val pending = goAsync()
        Thread {
            runCatching { LinuxUpdates.startUpgrade(context.applicationContext, name) }
            pending.finish()
        }.start()
    }

    companion object {
        const val EXTRA_CONTAINER = "org.lineageos.pcterminal.extra.UPDATE_CONTAINER"
    }
}
