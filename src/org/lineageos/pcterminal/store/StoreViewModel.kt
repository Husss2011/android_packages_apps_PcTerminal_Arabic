package org.lineageos.pcterminal.store

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.lineageos.pcterminal.DaemonConnection
import org.lineageos.pcterminal.R
import org.lineageos.pcterminal.core.Container
import org.lineageos.pcterminal.core.DaemonResult
import org.lineageos.pcterminal.core.flatpak.AppUpdate
import org.lineageos.pcterminal.core.flatpak.FlatpakProgress
import org.lineageos.pcterminal.core.flatpak.FlatpakScripts
import org.lineageos.pcterminal.core.flatpak.FlatpakTask
import org.lineageos.pcterminal.core.flatpak.InstalledApp
import org.lineageos.pcterminal.core.flatpak.Installation
import org.lineageos.pcterminal.core.flatpak.StoreApp
import org.lineageos.pcterminal.core.flatpak.StoreDetails
import org.lineageos.pcterminal.core.flatpak.StoreList
import org.lineageos.pcterminal.core.flatpak.StoreSize
import org.lineageos.pcterminal.core.valueOrNull

enum class StoreTab { DISCOVER, INSTALLED, UPDATES }

/** Whether the chosen container can take apps from the store yet. */
sealed interface Setup {
    data object Checking : Setup
    data object Ready : Setup
    data object NoDaemon : Setup
    data object NoContainers : Setup
    data class FlatpakMissing(val canInstall: Boolean) : Setup
    data object Failed : Setup
}

sealed interface Feed {
    data object Loading : Feed
    data class Loaded(val apps: List<StoreApp>, val page: Int, val hasMore: Boolean, val isLoadingMore: Boolean = false) : Feed
    data object Failed : Feed
}

data class DetailsState(val appId: String, val details: StoreDetails? = null, val size: StoreSize? = null, val isFailed: Boolean = false)

/** What a running task does, for its button and its messages. */
enum class TaskKind(val doneText: Int, val failedText: Int) {
    SETUP(R.string.store_setup_done, R.string.store_setup_failed),
    INSTALL(R.string.store_install_done, R.string.store_install_failed),
    UPDATE(R.string.store_update_done, R.string.store_update_failed),
    UPDATE_ALL(R.string.store_update_all_done, R.string.store_update_failed),
    REMOVE(R.string.store_remove_done, R.string.store_remove_failed),
    OPEN(R.string.store_open_done, R.string.store_open_failed),
}

/** [appId] is null for tasks of the whole container (setup, update all). */
data class StoreTask(val kind: TaskKind, val appId: String?, val name: String, val progress: Float? = null)

/** A one-time message: a string with the app's name in it. */
data class StoreMessage(val text: Int, val name: String)

data class StoreUi(
    val tab: StoreTab = StoreTab.DISCOVER,
    val containers: List<Container> = emptyList(),
    val container: String? = null,
    val setup: Setup = Setup.Checking,
    val source: FeedSource = FeedSource.Listed(StoreList.POPULAR),
    val feed: Feed = Feed.Loading,
    /** null while it is read. */
    val installed: List<InstalledApp>? = null,
    val updates: List<AppUpdate>? = null,
    val isCheckingUpdates: Boolean = false,
    val details: DetailsState? = null,
    val task: StoreTask? = null,
    val message: StoreMessage? = null,
    val isNotifyingUpdates: Boolean = false,
) {
    val installedIds: Map<String, InstalledApp> get() = installed.orEmpty().associateBy { it.appId }
    val updateIds: Map<String, AppUpdate> get() = updates.orEmpty().associateBy { it.appId }
}

/** The store's window: Flathub's catalog, and flatpak in the chosen container. */
class StoreViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = StorePrefs(application)
    private val runner = FlatpakRunner(application)
    private val state = MutableStateFlow(StoreUi(isNotifyingUpdates = prefs.isNotifyingUpdates))
    val ui: StateFlow<StoreUi> = state
    private var feedJob: Job? = null

    init {
        loadFeed()
        viewModelScope.launch(Dispatchers.IO) { findContainers() }
    }

    // ---- containers --------------------------------------------------------------------------

    // The choice is read after the list came back: the person (or the notification) may have picked one meanwhile.
    private fun findContainers() {
        val containers = DaemonConnection.withClient { it.list() }.valueOrNull() ?: return state.update { it.copy(setup = Setup.NoDaemon) }
        val wanted = prefs.container
        val chosen = containers.firstOrNull { it.name == wanted } ?: containers.firstOrNull()
        state.update { it.copy(containers = containers, container = chosen?.name) }
        if (chosen == null) return state.update { it.copy(setup = Setup.NoContainers) }
        checkFlatpak(chosen)
    }

    fun selectContainer(name: String) {
        if (state.value.task != null) return
        prefs.container = name
        state.update { it.copy(container = name, setup = Setup.Checking, installed = null, updates = null) }
        viewModelScope.launch(Dispatchers.IO) { findContainers() }
    }

    /** Opened from the update notification: that container and the Updates tab. */
    fun showFromNotification(container: String?, tab: StoreTab) {
        state.update { it.copy(tab = tab, details = null) }
        if (container != null && container != state.value.container) selectContainer(container)
    }

    private fun checkFlatpak(container: Container) {
        val result = runner.run(container.name, FlatpakScripts.detect()).valueOrNull()
        val setup = SETUP_BY_STATUS[result?.status]?.invoke(container) ?: Setup.Failed
        state.update { it.updateIf(it.container == container.name) { copy(setup = setup) } }
        if (setup == Setup.Ready && state.value.container == container.name) refreshInstalled(checkUpdates = true)
    }

    fun installFlatpak() {
        val container = currentContainer() ?: return
        val task = FlatpakScripts.installFlatpak(container.distro) ?: return
        runTask(StoreTask(TaskKind.SETUP, null, container.name), task) { isOk ->
            runner.takeIf { isOk }?.run(container.name, FlatpakScripts.addFlathub())
            checkFlatpak(container)
            isOk
        }
    }

    private fun currentContainer(): Container? = state.value.let { ui -> ui.containers.firstOrNull { it.name == ui.container } }

    // ---- catalog -----------------------------------------------------------------------------

    fun selectTab(tab: StoreTab) {
        state.update { it.copy(tab = tab, details = null) }
        if (tab == StoreTab.UPDATES && state.value.updates == null && state.value.setup == Setup.Ready) checkUpdates()
    }

    fun selectSource(source: FeedSource) {
        state.update { it.copy(source = source, tab = StoreTab.DISCOVER, details = null) }
        loadFeed()
    }

    fun search(query: String) {
        val text = query.trim()
        selectSource(FeedSource.Search(text).takeIf { text.isNotEmpty() } ?: FeedSource.Listed(StoreList.POPULAR))
    }

    fun retryFeed() = loadFeed()

    private fun loadFeed() {
        val source = state.value.source
        feedJob?.cancel()
        state.update { it.copy(feed = Feed.Loading) }
        feedJob = viewModelScope.launch(Dispatchers.IO) {
            val feed = runCatching { FlathubClient.fetchPage(source, 1) }
                .map { Feed.Loaded(it.apps, it.page, it.hasMore) }.getOrDefault(Feed.Failed)
            state.update { it.updateIf(it.source == source) { copy(feed = feed) } }
        }
    }

    fun loadMore() {
        val loaded = state.value.feed as? Feed.Loaded ?: return
        if (!loaded.hasMore || loaded.isLoadingMore) return
        val source = state.value.source
        state.update { it.copy(feed = loaded.copy(isLoadingMore = true)) }
        viewModelScope.launch(Dispatchers.IO) {
            val next = runCatching { FlathubClient.fetchPage(source, loaded.page + 1) }.getOrNull()
            val feed = next?.let { page -> Feed.Loaded((loaded.apps + page.apps).distinctBy { it.appId }, page.page, page.hasMore) }
                ?: loaded.copy(isLoadingMore = false)
            state.update { it.updateIf(it.source == source) { copy(feed = feed) } }
        }
    }

    fun openDetails(appId: String) {
        state.update { it.copy(details = DetailsState(appId)) }
        viewModelScope.launch(Dispatchers.IO) {
            val details = runCatching { FlathubClient.fetchDetails(appId) }.getOrNull()
            val size = details?.let { FlathubClient.fetchSize(appId) }
            state.update { ui ->
                ui.details?.takeIf { it.appId == appId }?.let { ui.copy(details = it.copy(details = details, size = size, isFailed = details == null)) } ?: ui
            }
        }
    }

    fun closeDetails() = state.update { it.copy(details = null) }

    // ---- flatpak -----------------------------------------------------------------------------

    fun install(appId: String, name: String) = runAppTask(TaskKind.INSTALL, appId, name, FlatpakScripts.install(appId))

    fun update(appId: String, name: String, installation: Installation) =
        runAppTask(TaskKind.UPDATE, appId, name, FlatpakScripts.update(appId, installation))

    fun remove(appId: String, name: String, installation: Installation) =
        runAppTask(TaskKind.REMOVE, appId, name, FlatpakScripts.uninstall(appId, installation))

    fun open(appId: String, name: String) = runAppTask(TaskKind.OPEN, appId, name, FlatpakScripts.open(appId), isQuiet = true)

    /** The person's installation first, then the system one when it has updates too (as root). */
    fun updateAll() {
        val installations = state.value.updates.orEmpty().map { it.installation }.toSet().ifEmpty { setOf(Installation.USER) }
        val container = state.value.container ?: return
        val tasks = Installation.entries.filter { it in installations }.map(FlatpakScripts::updateAll)
        runTask(StoreTask(TaskKind.UPDATE_ALL, null, container), tasks.first()) { isOk ->
            val isAllOk = isOk && tasks.drop(1).all { runner.run(container, it).valueOrNull()?.isOk == true }
            refreshInstalled(checkUpdates = true)
            isAllOk
        }
    }

    private fun runAppTask(kind: TaskKind, appId: String, name: String, task: FlatpakTask, isQuiet: Boolean = false) =
        runTask(StoreTask(kind, appId, name), task, isQuiet) { isOk ->
            if (kind != TaskKind.OPEN) refreshInstalled(checkUpdates = kind != TaskKind.INSTALL)
            isOk
        }

    /**
     * Runs one task at a time in the chosen container, its progress read from the output; [after] runs on the same
     * thread with whether it worked and gives the final answer (a later step can still fail).
     */
    private fun runTask(task: StoreTask, script: FlatpakTask, isQuiet: Boolean = false, after: (Boolean) -> Boolean = { it }) {
        val container = state.value.container ?: return
        if (state.value.task != null) return
        state.update { it.copy(task = task) }
        viewModelScope.launch(Dispatchers.IO) {
            val result = runner.run(container, script) { output ->
                FlatpakProgress.parse(output)?.let { progress -> state.update { ui -> ui.copy(task = ui.task?.copy(progress = progress)) } }
            }
            val isOk = (result as? DaemonResult.Ok)?.value?.isOk == true
            val isDone = after(isOk)
            val message = StoreMessage(task.kind.doneText.takeIf { isDone } ?: task.kind.failedText, task.name)
            state.update { it.copy(task = null, message = message.takeUnless { isQuiet && isDone }) }
        }
    }

    fun refreshInstalled(checkUpdates: Boolean = false) {
        val container = state.value.container ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val output = runner.run(container, FlatpakScripts.list()).valueOrNull()
            val installed = output?.takeIf { it.isOk }?.let { FlatpakScripts.parseInstalled(it.output) }
            state.update { it.updateIf(it.container == container) { copy(installed = installed ?: this.installed ?: emptyList()) } }
            if (checkUpdates) checkUpdates()
        }
    }

    fun checkUpdates() {
        val container = state.value.container ?: return
        if (state.value.isCheckingUpdates) return
        state.update { it.copy(isCheckingUpdates = true) }
        viewModelScope.launch(Dispatchers.IO) {
            val output = runner.run(container, FlatpakScripts.updates()).valueOrNull()
            val updates = output?.takeIf { it.isOk }?.let { FlatpakScripts.parseUpdates(it.output) }
            state.update { ui -> ui.copy(isCheckingUpdates = false, updates = updates?.takeIf { ui.container == container } ?: ui.updates) }
        }
    }

    fun setNotifyingUpdates(isOn: Boolean) {
        prefs.isNotifyingUpdates = isOn
        UpdateCheck.schedule(getApplication<Application>(), isOn)
        state.update { it.copy(isNotifyingUpdates = isOn) }
    }

    fun onMessageShown() = state.update { it.copy(message = null) }

    /** [change] applied only when the reply is still for what the window shows (the person may have moved on). */
    private fun StoreUi.updateIf(isSame: Boolean, change: StoreUi.() -> StoreUi): StoreUi = takeUnless { isSame } ?: change()

    private companion object {
        /** The exit status of [FlatpakScripts.detect]: there, missing (installable or not). */
        val SETUP_BY_STATUS: Map<Int?, (Container) -> Setup> = mapOf(
            0 to { _ -> Setup.Ready },
            FlatpakScripts.MISSING to { container -> Setup.FlatpakMissing(FlatpakScripts.canInstallFlatpak(container.distro)) },
        )
    }
}
