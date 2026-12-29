package org.lineageos.pcterminal.store

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.lineageos.pcterminal.MainActivity
import org.lineageos.pcterminal.R

/** The store's window: search and container on top, the tabs, the page, and the running task at the bottom. */
@Composable
fun StoreWindow(viewModel: StoreViewModel) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val message = ui.message?.let { stringResource(it.text, it.name) }
    LaunchedEffect(ui.message) {
        if (message == null) return@LaunchedEffect
        snackbar.showSnackbar(message)
        viewModel.onMessageShown()
    }
    BackHandler(enabled = ui.details != null, onBack = viewModel::closeDetails)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainer) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Column(Modifier.fillMaxSize()) {
                TopBar(ui, viewModel)
                StoreTabs(ui, viewModel)
                SetupBanner(ui, viewModel)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    ui.details?.let { DetailsPage(it, ui, viewModel) } ?: TAB_PAGES.getValue(ui.tab)(ui, viewModel)
                }
                ui.task?.let { TaskBar(it) }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
        }
    }
}

private val TAB_PAGES: Map<StoreTab, @Composable (StoreUi, StoreViewModel) -> Unit> = mapOf(
    StoreTab.DISCOVER to { ui, vm -> DiscoverPage(ui, vm) },
    StoreTab.INSTALLED to { ui, vm -> InstalledPage(ui, vm) },
    StoreTab.UPDATES to { ui, vm -> UpdatesPage(ui, vm) },
)

private val TAB_TITLES: Map<StoreTab, Int> = mapOf(
    StoreTab.DISCOVER to R.string.store_tab_discover,
    StoreTab.INSTALLED to R.string.store_tab_installed,
    StoreTab.UPDATES to R.string.store_tab_updates,
)

@Composable
private fun TopBar(ui: StoreUi, viewModel: StoreViewModel) {
    var query by rememberSaveable { mutableStateOf("") }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.store_app_name), style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.weight(1f).widthIn(max = 560.dp),
            singleLine = true,
            placeholder = { Text(stringResource(R.string.store_search_hint)) },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = ""; viewModel.search("") }) { Icon(Icons.Filled.Close, stringResource(R.string.store_search_clear)) }
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { viewModel.search(query) }),
        )
        ContainerPicker(ui, viewModel)
    }
}

/** Which container the apps go to; only with more than one. */
@Composable
private fun ContainerPicker(ui: StoreUi, viewModel: StoreViewModel) {
    if (ui.containers.size < 2) return
    var isOpen by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { isOpen = true }, enabled = ui.task == null) {
            Text(stringResource(R.string.store_container, ui.container.orEmpty()), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Filled.ArrowDropDown, null)
        }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
            ui.containers.forEach { container ->
                DropdownMenuItem(text = { Text(container.name) }, onClick = { isOpen = false; viewModel.selectContainer(container.name) })
            }
        }
    }
}

@Composable
private fun StoreTabs(ui: StoreUi, viewModel: StoreViewModel) {
    PrimaryTabRow(selectedTabIndex = ui.tab.ordinal, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        StoreTab.entries.forEach { tab ->
            val count = ui.updates.orEmpty().size.takeIf { tab == StoreTab.UPDATES && it > 0 }
            val title = stringResource(TAB_TITLES.getValue(tab))
            Tab(
                selected = ui.tab == tab,
                onClick = { viewModel.selectTab(tab) },
                text = { Text(count?.let { stringResource(R.string.store_tab_with_count, title, it) } ?: title) },
            )
        }
    }
}

/** What keeps the container from taking apps, and what to do about it. */
private class BannerSpec(val text: Int, val action: Int? = null, val onAction: (StoreViewModel, android.content.Context) -> Unit = { _, _ -> })

/** Flatpak is missing: installable with the distribution's packages, or not. */
private val MISSING_BANNERS: Map<Boolean, BannerSpec> = mapOf(
    true to BannerSpec(R.string.store_flatpak_missing, R.string.store_flatpak_install) { vm, _ -> vm.installFlatpak() },
    false to BannerSpec(R.string.store_flatpak_unsupported),
)

private val BANNERS: Map<Class<out Setup>, (Setup) -> BannerSpec?> = mapOf(
    Setup.Checking::class.java to { _ -> BannerSpec(R.string.store_setup_checking) },
    Setup.Ready::class.java to { _ -> null },
    Setup.NoDaemon::class.java to { _ -> BannerSpec(R.string.store_no_daemon) },
    Setup.NoContainers::class.java to { _ ->
        BannerSpec(R.string.store_no_containers, R.string.store_open_terminal) { _, context ->
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    },
    Setup.FlatpakMissing::class.java to { setup -> MISSING_BANNERS.getValue((setup as Setup.FlatpakMissing).canInstall) },
    Setup.Failed::class.java to { _ -> BannerSpec(R.string.store_setup_error) },
)

@Composable
private fun SetupBanner(ui: StoreUi, viewModel: StoreViewModel) {
    val spec = BANNERS[ui.setup.javaClass]?.invoke(ui.setup) ?: return
    val context = LocalContext.current
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (ui.setup == Setup.Checking) CircularProgressIndicator(Modifier.size(24.dp))
            Text(stringResource(spec.text), Modifier.weight(1f))
            spec.action?.let { action ->
                Button(onClick = { spec.onAction(viewModel, context) }, enabled = ui.task == null) { Text(stringResource(action)) }
            }
        }
    }
}

private val TASK_TEXTS: Map<TaskKind, Int> = mapOf(
    TaskKind.SETUP to R.string.store_setup_running,
    TaskKind.INSTALL to R.string.store_install_running,
    TaskKind.UPDATE to R.string.store_update_running,
    TaskKind.UPDATE_ALL to R.string.store_update_all_running,
    TaskKind.REMOVE to R.string.store_remove_running,
    TaskKind.OPEN to R.string.store_open_running,
)

@Composable
private fun TaskBar(task: StoreTask) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(TASK_TEXTS.getValue(task.kind), task.name), style = MaterialTheme.typography.bodyMedium)
        task.progress?.let { progress -> LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth()) }
            ?: LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}
