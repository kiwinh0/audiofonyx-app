package org.audiofonyx.app

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Glass = Color(0x80081018)

/**
 * The same header on every screen: where you are, search and your account.
 * Over a cover the buttons sit on dark glass and the title belongs to the page.
 */
@Composable
internal fun AppHeader(
    title: String, account: SavedAudioAccount, back: (() -> Unit)?, backLabel: String?, overCover: Boolean,
    modifier: Modifier, search: () -> Unit, menu: () -> Unit,
) {
    Row(modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (back != null) HeaderButton(backLabel ?: stringResource(R.string.connect_back), overCover, back) {
            Icon(painterResource(R.drawable.ic_back), null)
        }
        if (overCover) Spacer(Modifier.weight(1f))
        else Text(title, Modifier.weight(1f).padding(start = 4.dp).semantics { heading() },
            fontSize = if (back == null) 29.sp else 20.sp, letterSpacing = (-.03).em(if (back == null) 29 else 20),
            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (back == null) {
            HeaderButton(stringResource(R.string.nav_search), overCover, search) {
                Icon(painterResource(R.drawable.ic_search), null)
            }
            HeaderButton(stringResource(R.string.nav_account_menu), overCover, menu) {
                if (overCover) Text(account.initial(), style = MaterialTheme.typography.titleSmall)
                else Avatar(account, 36)
            }
        }
    }
}

private fun Double.em(size: Int) = (this * size).sp

@Composable
private fun HeaderButton(label: String, glass: Boolean, action: () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(15.dp)).background(if (glass) Glass else Color.Transparent)
        .clickable(role = Role.Button, onClick = action).semantics { contentDescription = label },
        contentAlignment = Alignment.Center) {
        androidx.compose.runtime.CompositionLocalProvider(
            LocalContentColor provides if (glass) Color.White else MaterialTheme.colorScheme.onSurface, content = content)
    }
}

private fun SavedAudioAccount.initial() =
    username.ifBlank { displayName }.take(1).uppercase(AppUiText.locale())

@Composable
internal fun Avatar(account: SavedAudioAccount, size: Int) {
    Box(Modifier.size(size.dp).clip(RoundedCornerShape(13.dp)).background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center) {
        Text(account.initial(), color = MaterialTheme.colorScheme.onSecondaryContainer,
            style = MaterialTheme.typography.titleSmall)
    }
}

/** The player and the sections are one floating piece. Only the open section carries its name. */
@Composable
internal fun Dock(
    destination: HomeDestination, offline: Boolean, sections: Boolean,
    player: (@Composable () -> Unit)?, select: (HomeDestination) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.padding(horizontal = 10.dp).padding(bottom = 10.dp).widthIn(max = 560.dp).fillMaxWidth(),
        shape = RoundedCornerShape(28.dp), color = colors.surfaceContainer, shadowElevation = 12.dp) {
        Column(Modifier.padding(9.dp)) {
            player?.invoke()
            if (sections) Row(Modifier.fillMaxWidth().selectableGroup().padding(top = if (player == null) 0.dp else 7.dp)) {
                // Without the server there is no catalogue and no podcast list to show.
                HomeDestination.entries.filter {
                    it.inBar && !(offline && (it == HomeDestination.Discover || it == HomeDestination.Podcasts))
                }.forEach { entry ->
                    val selected = entry == destination
                    val label = stringResource(entry.label)
                    val size = if (selected) Modifier.animateContentSize(motion(220)) else Modifier.weight(1f)
                    Row(size.heightIn(min = 48.dp).clip(RoundedCornerShape(15.dp))
                        .background(if (selected) colors.secondaryContainer else Color.Transparent)
                        .selectable(selected, role = Role.Tab) { select(entry) }
                        .semantics { contentDescription = label }
                        .padding(horizontal = if (selected) 14.dp else 0.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                        val ink = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant
                        Icon(painterResource(entry.icon), null, Modifier.size(23.dp), tint = ink)
                        if (selected) Text(label, Modifier.widthIn(max = 150.dp), color = ink, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountSheet(
    account: SavedAudioAccount, offline: Boolean, profile: () -> Unit,
    notifications: () -> Unit, settings: () -> Unit,
    servers: () -> Unit, sync: (() -> Unit)?, about: () -> Unit, signOut: () -> Unit, close: () -> Unit,
) {
    var leaving by remember { mutableStateOf(false) }
    if (leaving) AlertDialog(
        onDismissRequest = { leaving = false },
        title = { Text(stringResource(R.string.srv_account_sign_out)) },
        text = { Text(stringResource(R.string.ui_remove_account_help)) },
        confirmButton = { TextButton(signOut) { Text(stringResource(R.string.srv_account_sign_out)) } },
        dismissButton = { TextButton({ leaving = false }) { Text(stringResource(R.string.ui_cancel)) } },
    )
    ModalBottomSheet(onDismissRequest = close, containerColor = MaterialTheme.colorScheme.surfaceContainerLow, shape = SheetShape) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(bottom = 16.dp)) {
            Row(Modifier.padding(horizontal = 6.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Avatar(account, 46)
                Column(Modifier.weight(1f)) {
                    Text(account.username.ifBlank { account.displayName }, style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(account.displayName, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (!offline) RowGroup {
                MenuRow(R.drawable.ic_person, stringResource(R.string.srv_account_profile), action = profile)
            }
            RowGroup {
                if (!offline) MenuRow(R.drawable.ic_bell, stringResource(R.string.community_notifications), action = notifications)
                MenuRow(R.drawable.ic_tune, stringResource(R.string.app_settings_open), action = settings)
            }
            RowGroup {
                sync?.let { MenuRow(R.drawable.ic_repeat, uiText(R.string.ui_browse_sync_library), action = it) }
                MenuRow(R.drawable.ic_servers, stringResource(R.string.nav_servers), account.displayName, servers)
            }
            RowGroup {
                MenuRow(R.drawable.ic_info, stringResource(R.string.about_title), appVersion(LocalContext.current), about)
                MenuRow(R.drawable.ic_sign_out, stringResource(R.string.srv_account_sign_out)) { leaving = true }
            }
        }
    }
}
