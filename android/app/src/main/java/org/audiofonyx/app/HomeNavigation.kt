package org.audiofonyx.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape

internal enum class HomeDestination(val label: Int, val icon: Int) {
    Home(R.string.nav_home, R.drawable.ic_home),
    Library(R.string.nav_library, R.drawable.ic_library),
    Discover(R.string.community_discover, R.drawable.ic_discover),
    Podcasts(R.string.ui_podcasts, R.drawable.ic_podcast),
    Collection(R.string.nav_collection, R.drawable.ic_car_playlist),
    // Reached from the header, not from the bar.
    Search(R.string.nav_search, R.drawable.ic_search),
    Notifications(R.string.community_notifications, R.drawable.ic_bell),
    Accounts(R.string.nav_servers, R.drawable.ic_servers);

    val inBar: Boolean get() = ordinal <= Collection.ordinal
}

internal enum class LibrarySection(private val labelRes: Int, val icon: Int) {
    Mixes(R.string.ui_mixes, R.drawable.ic_shuffle),
    Podcasts(R.string.ui_podcasts, R.drawable.ic_podcast),
    Albums(R.string.ui_albums, R.drawable.ic_library),
    Artists(R.string.ui_artists, R.drawable.ic_car_artist),
    Songs(R.string.ui_songs, R.drawable.ic_car_music),
    Favorites(R.string.ui_favorites, R.drawable.ic_car_favorite),
    Playlists(R.string.ui_playlists, R.drawable.ic_car_playlist),
    History(R.string.ui_history, R.drawable.ic_car_recent),
    Downloads(R.string.ui_downloads, R.drawable.ic_car_download),;

    val label: String get() = uiText(labelRes)

    /** The destination whose tabs hold this section. */
    val home: HomeDestination get() = when (this) {
        Mixes, Albums, Artists, Songs -> HomeDestination.Library
        Favorites, Playlists, History, Downloads -> HomeDestination.Collection
        Podcasts -> HomeDestination.Podcasts
    }
}

@Composable
internal fun AudiofonyxTheme(appearance: Appearance, content: @Composable () -> Unit) {
    val dark = when (appearance.theme) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    val colors = if (dark) darkColorScheme(
        primary = Color(0xFF81DCC5), onPrimary = Color(0xFF00382D),
        primaryContainer = Color(0xFF005141), onPrimaryContainer = Color(0xFFA0F5DE),
        secondaryContainer = Color(0xFF234640), onSecondaryContainer = Color(0xFFAFF3E1),
        onSurfaceVariant = Color(0xFFB7C9CC), outlineVariant = Color(0xFF3B4D52),
        surface = Color(0xFF101926), surfaceContainerLow = Color(0xFF1A2430), surfaceContainer = Color(0xFF1C2733),
        surfaceContainerHigh = Color(0xFF222D38), surfaceContainerHighest = Color(0xFF2B3742), onSurface = Color.White,
        background = Color(0xFF101926), onBackground = Color.White,
    ) else lightColorScheme(
        primary = Color(0xFF006B55), onPrimary = Color.White,
        primaryContainer = Color(0xFFAEF2DE), onPrimaryContainer = Color(0xFF002117),
        secondaryContainer = Color(0xFFCCECE3), onSecondaryContainer = Color(0xFF123F36),
        onSurfaceVariant = Color(0xFF45585D), outlineVariant = Color(0xFFB9CDCF),
        surface = Color(0xFFF6FAFB), surfaceContainerLow = Color(0xFFEEF5F6), surfaceContainer = Color(0xFFE8F1F4),
        surfaceContainerHigh = Color(0xFFE0EAEE), onSurface = Color(0xFF18252D),
    )
    val shapes = androidx.compose.material3.Shapes(
        extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(16.dp),
        large = RoundedCornerShape(24.dp), extraLarge = RoundedCornerShape(30.dp),
    )
    MaterialTheme(colorScheme = colors, shapes = shapes) {
        androidx.compose.runtime.CompositionLocalProvider(LocalReducedMotion provides appearance.reducedMotion) {
            Surface(modifier = Modifier.fillMaxSize(), content = content)
        }
    }
}

@Composable
internal fun OpeningLibrary() {
    Column(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Ink, Lagoon))),
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(painterResource(R.drawable.audiofonyx_wave), null, Modifier.size(80.dp))
        Text("AudioFonyx", color = Color.White, style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.nav_opening_library), color = Color(0xFFCBEBE4))
        androidx.compose.material3.LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth(0.42f), color = Color.White, trackColor = Color.White.copy(alpha = 0.18f),
        )
    }
}

@Composable
internal fun SavedServerHeader(account: SavedAudioAccount, editingAddress: Boolean) {
    val provider = "AudioFonyx"
    Surface(shape = MaterialTheme.shapes.extraLarge, contentColor = Color.White) {
        Column(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(Ink, Lagoon))).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(painterResource(R.drawable.ic_servers), null, Modifier.size(24.dp), tint = Mint)
                Text("$provider  ·  ${account.username}", color = Mint, style = MaterialTheme.typography.labelLarge)
            }
            Text(if (editingAddress) stringResource(R.string.alias_change) else stringResource(R.string.nav_sign_in),
                Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            Text(account.displayName, style = MaterialTheme.typography.titleMedium)
            if (editingAddress) Text(account.endpoint, color = Color(0xFFCBEBE4),
                style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun ScreenHeading(title: String, subtitle: String?) {
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        subtitle?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
    }
}

@Composable
internal fun HomeNavigation(destination: HomeDestination, offline: Boolean, select: (HomeDestination) -> Unit) {
    val colors = MaterialTheme.colorScheme
    NavigationBar(containerColor = colors.surfaceContainer, tonalElevation = 0.dp) {
        // Without the server there is no catalogue and no podcast list to show.
        HomeDestination.entries.filter {
            it.inBar && !(offline && (it == HomeDestination.Discover || it == HomeDestination.Podcasts))
        }.forEach { entry ->
            val selected = entry == destination
            val emphasis by animateFloatAsState(if (selected) 1f else 0f, motion(180), label = uiText(R.string.ui_destination))
            NavigationBarItem(
                selected = selected,
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = colors.onSecondaryContainer, selectedTextColor = colors.onSurface,
                    indicatorColor = colors.secondaryContainer, unselectedIconColor = colors.onSurfaceVariant,
                    unselectedTextColor = colors.onSurfaceVariant,
                ),
                onClick = { select(entry) },
                icon = {
                    Icon(painterResource(entry.icon), null, Modifier.graphicsLayer {
                        scaleX = 1f + emphasis * .08f
                        scaleY = scaleX
                    })
                },
                label = { Text(stringResource(entry.label), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
}

@Composable
internal fun LibraryFilters(
    destination: HomeDestination, section: LibrarySection, enabled: Boolean, offline: Boolean,
    select: (LibrarySection) -> Unit,
) {
    val sections = when (destination) {
        HomeDestination.Collection -> if (offline) listOf(
            LibrarySection.Downloads, LibrarySection.Favorites, LibrarySection.History,
        ) else listOf(
            LibrarySection.Playlists, LibrarySection.Favorites, LibrarySection.History, LibrarySection.Downloads,
        )
        else -> listOf(LibrarySection.Albums, LibrarySection.Artists, LibrarySection.Songs, LibrarySection.Mixes)
    }
    SectionFilters(sections, section, enabled, select)
}

@Composable
internal fun SectionFilters(
    sections: List<LibrarySection>, section: LibrarySection, enabled: Boolean, select: (LibrarySection) -> Unit,
) {
    val scroll = rememberLazyListState()
    val reduced = LocalReducedMotion.current
    LaunchedEffect(section, sections, reduced) {
        val index = sections.indexOf(section)
        val layout = scroll.layoutInfo
        if (index >= 0 && layout.visibleItemsInfo.none {
                it.index == index && it.offset >= 0 && it.offset + it.size <= layout.viewportEndOffset
            }) scroll.revealItem(index, reduced)
    }
    val colors = MaterialTheme.colorScheme
    // One grouped bar, like the tool bar of the player, instead of loose buttons.
    Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = MaterialTheme.shapes.extraLarge,
        color = colors.surfaceContainerHigh) {
        LazyRow(Modifier.fillMaxWidth().padding(4.dp), state = scroll, horizontalArrangement = Arrangement.SpaceBetween) {
            items(sections, key = { it.name }) { entry ->
                val selected = entry == section
                val background by androidx.compose.animation.animateColorAsState(
                    if (selected) colors.primary else Color.Transparent, motion(180), label = uiText(R.string.ui_library_section))
                Surface(selected = selected, onClick = { select(entry) }, enabled = enabled,
                    shape = MaterialTheme.shapes.large, color = background,
                    contentColor = if (selected) colors.onPrimary else colors.onSurfaceVariant) {
                    Text(entry.label, Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
            }
        }
    }
}

@Composable
internal fun LibraryPicker(state: AudioConnectionState, select: (String) -> Unit) {
    if (state.libraries.size < 2) return
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        state.libraries.forEach { (id, name) ->
            FilterChip(
                selected = id == state.selectedLibraryId,
                onClick = { select(id) },
                enabled = !state.busy,
                label = { Text(name) },
            )
        }
    }
}

@Composable
internal fun AccountRows(
    state: AudioConnectionState,
    select: (String) -> Unit,
    reconnect: (SavedAudioAccount, Boolean) -> Unit,
    rename: (String, String) -> Unit,
    remove: (String) -> Unit,
    add: (() -> Unit)? = null,
) {
    var menu by remember(state.availableAccounts, state.busy) { mutableStateOf<String?>(null) }
    var editing by remember(state.availableAccounts) { mutableStateOf<SavedAudioAccount?>(null) }
    var removing by remember(state.availableAccounts) { mutableStateOf<SavedAudioAccount?>(null) }
    var query by remember(state.availableAccounts) { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme
    if (state.availableAccounts.size > 4) {
        OutlinedTextField(query, { query = it }, singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
            label = { Text(stringResource(R.string.nav_server_search)) })
    }
    val matches = remember(state.availableAccounts, state.account, query) {
        val term = query.trim()
        state.availableAccounts.filter { account ->
            listOf(account.displayName, account.username, account.endpoint, account.provider)
                .any { it.contains(term, ignoreCase = true) }
        }.sortedByDescending { it.credentialReference == state.account?.credentialReference }
    }
    if (matches.isEmpty() && query.isNotBlank()) Notice(stringResource(R.string.nav_server_search_empty))
    matches.forEach { account ->
        val active = account.credentialReference == state.account?.credentialReference
        val provider = "AudioFonyx"
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(MaterialTheme.shapes.extraLarge)
            .background(if (active) colors.secondaryContainer else colors.surfaceContainer)
            .padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).then(if (active) Modifier else Modifier.clickable(enabled = !state.busy,
                onClickLabel = stringResource(R.string.connection_connect)) { select(account.accountId) }).padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_servers), null, Modifier.size(26.dp), tint = colors.primary)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    if (active) Text(if (state.offlineOnly) stringResource(R.string.nav_account_offline) else stringResource(R.string.nav_account_active),
                        color = colors.primary, style = MaterialTheme.typography.labelSmall)
                    Text(account.displayName, style = MaterialTheme.typography.titleMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOf(provider, account.username).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium)
                    Text(account.endpoint, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Box {
                PlayerAction(R.drawable.ic_more, uiText(R.string.ui_account_options, account.displayName), enabled = !state.busy) { menu = account.credentialReference }
                DropdownMenu(expanded = menu == account.credentialReference, onDismissRequest = { menu = null }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.nav_sign_in_again)) }, onClick = { menu = null; reconnect(account, false) })
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.alias_change)) },
                        enabled = account.remoteServerId.isNotBlank(),
                        onClick = { menu = null; reconnect(account, true) },
                    )
                    DropdownMenuItem(text = { Text(stringResource(R.string.nav_rename)) }, onClick = {
                        menu = null
                        editing = account
                    })
                    androidx.compose.material3.HorizontalDivider()
                    DropdownMenuItem(text = { Text(stringResource(R.string.nav_remove_device), color = colors.error) }, onClick = { menu = null; removing = account })
                }
            }
        }
    }
    add?.let { Button(onClick = it, enabled = !state.busy, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) { Text(stringResource(R.string.nav_add_server)) } }
    val account = editing ?: removing ?: return
    val isRemoval = removing != null
    var name by remember(account, isRemoval) { mutableStateOf(account.displayName) }
    val valid = name.isNotBlank() && name.trim() != account.displayName.trim() && name.trim().length <= 100
    fun dismiss() {
        editing = null
        removing = null
    }
    AlertDialog(
        onDismissRequest = ::dismiss,
        icon = { Icon(painterResource(R.drawable.ic_servers), null, tint = if (isRemoval) colors.error else colors.primary) },
        title = { Text(if (isRemoval) uiText(R.string.ui_remove_account_confirm) else stringResource(R.string.nav_rename)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(account.displayName, style = MaterialTheme.typography.titleMedium)
                Text(listOf(account.username, account.endpoint).filter(String::isNotBlank).joinToString("\n"),
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                if (isRemoval) {
                    Text(uiText(R.string.ui_remove_account_help))
                } else {
                    OutlinedTextField(name, { name = it }, singleLine = true, enabled = !state.busy,
                        label = { Text(uiText(R.string.ui_server_name)) }, modifier = Modifier.fillMaxWidth(),
                        isError = name.isBlank() || name.trim().length > 100,
                        supportingText = { Text(if (name.isBlank()) uiText(R.string.ui_server_name_required) else "${name.trim().length}/100") })
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !state.busy && (isRemoval || valid), onClick = {
                dismiss()
                if (isRemoval) remove(account.accountId) else rename(account.accountId, name.trim())
            }) {
                if (isRemoval) Text(uiText(R.string.ui_remove_account), color = colors.error) else Text(uiText(R.string.ui_save))
            }
        },
        dismissButton = { TextButton(onClick = ::dismiss) { Text(uiText(R.string.ui_cancel)) } },
    )
}
