package org.lineageos.pcterminal.store

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.lineageos.pcterminal.R
import org.lineageos.pcterminal.core.Formats
import org.lineageos.pcterminal.core.flatpak.Flathub
import org.lineageos.pcterminal.core.flatpak.Installation
import org.lineageos.pcterminal.core.flatpak.StoreApp
import org.lineageos.pcterminal.core.flatpak.StoreList

private val PAGE_PADDING = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
private val ICON_SIZE = 48.dp
private const val ICON_PIXELS = 128
private const val SCREENSHOT_PIXELS = 1024

private val LIST_TITLES: Map<StoreList, Int> = mapOf(
    StoreList.POPULAR to R.string.store_list_popular,
    StoreList.TRENDING to R.string.store_list_trending,
    StoreList.RECENTLY_ADDED to R.string.store_list_new,
    StoreList.RECENTLY_UPDATED to R.string.store_list_updated,
)

private val CATEGORY_TITLES: Map<String, Int> = mapOf(
    "audiovideo" to R.string.store_category_audiovideo,
    "development" to R.string.store_category_development,
    "education" to R.string.store_category_education,
    "game" to R.string.store_category_game,
    "graphics" to R.string.store_category_graphics,
    "network" to R.string.store_category_network,
    "office" to R.string.store_category_office,
    "science" to R.string.store_category_science,
    "system" to R.string.store_category_system,
    "utility" to R.string.store_category_utility,
)

// ---- Discover -------------------------------------------------------------------------------------

@Composable
fun DiscoverPage(ui: StoreUi, viewModel: StoreViewModel) {
    Column(Modifier.fillMaxSize()) {
        SourceChips(ui.source, viewModel)
        FEED_VIEWS.getValue(ui.feed.javaClass)(ui, viewModel)
    }
}

private val FEED_VIEWS: Map<Class<out Feed>, @Composable (StoreUi, StoreViewModel) -> Unit> = mapOf(
    Feed.Loading::class.java to { _, _ -> Centered { CircularProgressIndicator() } },
    Feed.Failed::class.java to { _, vm -> Problem(R.string.store_offline, R.string.store_retry, vm::retryFeed) },
    Feed.Loaded::class.java to { ui, vm -> AppGrid(ui.feed as Feed.Loaded, ui, vm) },
)

@Composable
private fun SourceChips(source: FeedSource, viewModel: StoreViewModel) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StoreList.entries.forEach { list ->
            val chip = FeedSource.Listed(list)
            FilterChip(selected = source == chip, onClick = { viewModel.selectSource(chip) }, label = { Text(stringResource(LIST_TITLES.getValue(list))) })
        }
        Flathub.CATEGORIES.forEach { category ->
            val chip = FeedSource.Category(category)
            FilterChip(selected = source == chip, onClick = { viewModel.selectSource(chip) }, label = { Text(stringResource(CATEGORY_TITLES.getValue(category))) })
        }
    }
}

@Composable
private fun AppGrid(feed: Feed.Loaded, ui: StoreUi, viewModel: StoreViewModel) {
    if (feed.apps.isEmpty()) return Problem(R.string.store_nothing_found)
    val installed = ui.installedIds
    val updates = ui.updateIds
    LazyVerticalGrid(
        columns = GridCells.Adaptive(300.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PAGE_PADDING,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(feed.apps, key = { it.appId }) { app ->
            AppCard(app, badgeOf(app.appId in installed, app.appId in updates)) { viewModel.openDetails(app.appId) }
        }
        if (feed.hasMore) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                LaunchedEffect(feed.page) { viewModel.loadMore() }
                Centered { CircularProgressIndicator(Modifier.size(24.dp)) }
            }
        }
    }
}

/** The small label on a card: nothing, installed, or an update. */
private fun badgeOf(isInstalled: Boolean, hasUpdate: Boolean): Int? =
    mapOf(true to R.string.store_badge_update, false to R.string.store_badge_installed)[hasUpdate].takeIf { isInstalled }

@Composable
private fun AppCard(app: StoreApp, badge: Int?, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            AppIcon(app.iconUrl, ICON_SIZE)
            Column(Modifier.weight(1f)) {
                NameLine(app.name, app.isVerified, MaterialTheme.typography.titleMedium)
                Text(app.summary, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                badge?.let { Text(stringResource(it), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary) }
            }
        }
    }
}

@Composable
private fun NameLine(name: String, isVerified: Boolean, style: androidx.compose.ui.text.TextStyle) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(name, style = style, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (isVerified) Icon(Icons.Filled.Verified, stringResource(R.string.store_verified), Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun AppIcon(url: String?, size: Dp) {
    val image by rememberRemoteImage(url, ICON_PIXELS)
    val modifier = Modifier.size(size).clip(RoundedCornerShape(8.dp))
    image?.let { Image(it, contentDescription = null, modifier = modifier) }
        ?: Icon(Icons.Filled.Apps, contentDescription = null, modifier = modifier, tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

// ---- Installed ------------------------------------------------------------------------------------

@Composable
fun InstalledPage(ui: StoreUi, viewModel: StoreViewModel) {
    if (ui.setup != Setup.Ready) return
    val installed = ui.installed ?: return Centered { CircularProgressIndicator() }
    if (installed.isEmpty()) return Problem(R.string.store_installed_empty)
    var removing by remember { mutableStateOf<Removal?>(null) }
    val updates = ui.updateIds
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PAGE_PADDING, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(installed, key = { "${it.installation.code}/${it.appId}" }) { app ->
            AppRow(
                iconUrl = Flathub.buildIconUrl(app.appId),
                name = app.name,
                detail = listOf(app.version, stringResource(INSTALLATION_TITLES.getValue(app.installation))).filter { it.isNotBlank() }.joinToString("  ·  "),
                onClick = { viewModel.openDetails(app.appId) },
            ) {
                val isIdle = ui.task == null
                updates[app.appId]?.let { TextButton(onClick = { viewModel.update(app.appId, app.name, app.installation) }, enabled = isIdle) { Text(stringResource(R.string.store_action_update)) } }
                TextButton(onClick = { viewModel.open(app.appId, app.name) }, enabled = isIdle) { Text(stringResource(R.string.store_action_open)) }
                TextButton(onClick = { removing = Removal(app.appId, app.name, app.installation) }, enabled = isIdle) { Text(stringResource(R.string.store_action_remove)) }
            }
        }
    }
    removing?.let { removal ->
        RemoveDialog(removal.name, onDismiss = { removing = null }) {
            removing = null
            viewModel.remove(removal.appId, removal.name, removal.installation)
        }
    }
}

/** The app the person asked to remove, until they confirm. */
private data class Removal(val appId: String, val name: String, val installation: Installation)

private val INSTALLATION_TITLES: Map<Installation, Int> = mapOf(
    Installation.USER to R.string.store_installation_user,
    Installation.SYSTEM to R.string.store_installation_system,
)

@Composable
private fun AppRow(iconUrl: String?, name: String, detail: String, onClick: () -> Unit, actions: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            AppIcon(iconUrl, 40.dp)
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            actions()
        }
    }
}

@Composable
private fun RemoveDialog(name: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.store_remove_title, name)) },
        text = { Text(stringResource(R.string.store_remove_text)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.store_action_remove)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.store_cancel)) } },
    )
}

// ---- Updates --------------------------------------------------------------------------------------

@Composable
fun UpdatesPage(ui: StoreUi, viewModel: StoreViewModel) {
    val names = ui.installed.orEmpty().associate { it.appId to it.name }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PAGE_PADDING, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.store_notify_updates), Modifier.weight(1f))
                Switch(checked = ui.isNotifyingUpdates, onCheckedChange = viewModel::setNotifyingUpdates)
            }
        }
        if (ui.setup == Setup.Ready) updateItems(ui, names, viewModel)
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.updateItems(ui: StoreUi, names: Map<String, String>, viewModel: StoreViewModel) {
    val updates = ui.updates
    item {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(updatesSummary(ui), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = viewModel::checkUpdates, enabled = !ui.isCheckingUpdates && ui.task == null) { Text(stringResource(R.string.store_check_again)) }
            Button(onClick = viewModel::updateAll, enabled = !updates.isNullOrEmpty() && ui.task == null) { Text(stringResource(R.string.store_update_all)) }
        }
    }
    items(updates.orEmpty(), key = { "${it.installation.code}/${it.appId}" }) { update ->
        val name = names[update.appId] ?: update.appId
        AppRow(Flathub.buildIconUrl(update.appId), name, update.version, onClick = { viewModel.openDetails(update.appId) }) {
            TextButton(onClick = { viewModel.update(update.appId, name, update.installation) }, enabled = ui.task == null) {
                Text(stringResource(R.string.store_action_update))
            }
        }
    }
}

@Composable
private fun updatesSummary(ui: StoreUi): String {
    val count = ui.updates?.size
    if (ui.isCheckingUpdates || count == null) return stringResource(R.string.store_updates_checking)
    if (count == 0) return stringResource(R.string.store_updates_none)
    return androidx.compose.ui.res.pluralStringResource(R.plurals.store_updates_title, count, count)
}

// ---- An app's page --------------------------------------------------------------------------------

@Composable
fun DetailsPage(state: DetailsState, ui: StoreUi, viewModel: StoreViewModel) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = viewModel::closeDetails) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.store_back)) }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) { DETAILS_VIEWS.getValue(viewOf(state))(state, ui, viewModel) }
    }
}

private enum class DetailsView { CONTENT, FAILED, LOADING }

private fun viewOf(state: DetailsState): DetailsView =
    state.details?.let { DetailsView.CONTENT } ?: DetailsView.FAILED.takeIf { state.isFailed } ?: DetailsView.LOADING

private val DETAILS_VIEWS: Map<DetailsView, @Composable (DetailsState, StoreUi, StoreViewModel) -> Unit> = mapOf(
    DetailsView.CONTENT to { state, ui, vm -> DetailsContent(state, ui, vm) },
    DetailsView.FAILED to { state, _, vm -> Problem(R.string.store_details_failed, R.string.store_retry) { vm.openDetails(state.appId) } },
    DetailsView.LOADING to { _, _, _ -> Centered { CircularProgressIndicator() } },
)

@Composable
private fun DetailsContent(state: DetailsState, ui: StoreUi, viewModel: StoreViewModel) {
    val details = state.details ?: return
    val uriHandler = LocalUriHandler.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PAGE_PADDING, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                AppIcon(details.iconUrl, 96.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    NameLine(details.name, details.isVerified, MaterialTheme.typography.headlineSmall)
                    if (details.developer.isNotBlank()) Text(details.developer, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(details.summary)
                }
            }
        }
        item { DetailsActions(details.appId, details.name, ui, viewModel) }
        item { Text(factsOf(state), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (details.screenshots.isNotEmpty()) {
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(details.screenshots) { url -> Screenshot(url) }
                }
            }
        }
        items(details.description) { paragraph -> Text(paragraph, style = MaterialTheme.typography.bodyLarge) }
        details.homepage?.let { url ->
            item { TextButton(onClick = { runCatching { uriHandler.openUri(url) } }) { Text(stringResource(R.string.store_homepage)) } }
        }
    }
}

/** Install, or Open / Update / Remove when it is there; the running task's progress in place of the buttons. */
@Composable
private fun DetailsActions(appId: String, name: String, ui: StoreUi, viewModel: StoreViewModel) {
    var isRemoving by remember { mutableStateOf(false) }
    val installed = ui.installedIds[appId]
    val update = ui.updateIds[appId]
    val isIdle = ui.task == null && ui.setup == Setup.Ready
    val task = ui.task
    if (task != null && task.appId == appId) return Text(stringResource(TASK_TITLES.getValue(task.kind)), color = MaterialTheme.colorScheme.primary)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (installed == null) Button(onClick = { viewModel.install(appId, name) }, enabled = isIdle) { Text(stringResource(R.string.store_action_install)) }
        installed?.let { app ->
            Button(onClick = { viewModel.open(appId, name) }, enabled = isIdle) { Text(stringResource(R.string.store_action_open)) }
            update?.let { OutlinedButton(onClick = { viewModel.update(appId, name, app.installation) }, enabled = isIdle) { Text(stringResource(R.string.store_action_update)) } }
            OutlinedButton(onClick = { isRemoving = true }, enabled = isIdle) { Text(stringResource(R.string.store_action_remove)) }
        }
    }
    installed?.takeIf { isRemoving }?.let { app ->
        RemoveDialog(name, onDismiss = { isRemoving = false }) {
            isRemoving = false
            viewModel.remove(appId, name, app.installation)
        }
    }
}

private val TASK_TITLES: Map<TaskKind, Int> = mapOf(
    TaskKind.SETUP to R.string.store_working,
    TaskKind.INSTALL to R.string.store_installing,
    TaskKind.UPDATE to R.string.store_updating,
    TaskKind.UPDATE_ALL to R.string.store_updating,
    TaskKind.REMOVE to R.string.store_removing,
    TaskKind.OPEN to R.string.store_opening,
)

@Composable
private fun factsOf(state: DetailsState): String {
    val details = state.details ?: return ""
    return listOfNotNull(
        details.version?.let { stringResource(R.string.store_fact_version, it) },
        details.license?.let { stringResource(R.string.store_fact_license, it) },
        state.size?.downloadBytes?.let { stringResource(R.string.store_fact_download, Formats.formatBytes(it)) },
        state.size?.installedBytes?.let { stringResource(R.string.store_fact_installed, Formats.formatBytes(it)) },
    ).joinToString("  ·  ")
}

@Composable
private fun Screenshot(url: String) {
    val image by rememberRemoteImage(url, SCREENSHOT_PIXELS)
    val modifier = Modifier.height(260.dp).clip(RoundedCornerShape(12.dp))
    image?.let { Image(it, contentDescription = null, modifier = modifier, contentScale = ContentScale.FillHeight) }
        ?: Box(modifier.size(width = 340.dp, height = 260.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp)) }
}

// ---- shared -----------------------------------------------------------------------------------------

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun Problem(text: Int, action: Int? = null, onAction: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(text), style = MaterialTheme.typography.bodyLarge)
        action?.let { OutlinedButton(onClick = onAction) { Text(stringResource(it)) } }
    }
}
