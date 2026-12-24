package org.audiofonyx.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The same header on every screen: where you are, search and your account. */
@Composable
internal fun AppHeader(title: String, account: SavedAudioAccount, back: (() -> Unit)?, search: () -> Unit, menu: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = if (back == null) 20.dp else 4.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        back?.let { IconButton(onClick = it) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.connect_back)) } }
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (back == null) {
            IconButton(onClick = search) { Icon(painterResource(R.drawable.ic_search), stringResource(R.string.nav_search)) }
            val label = stringResource(R.string.nav_account_menu)
            IconButton(onClick = menu, modifier = Modifier.semantics { contentDescription = label }) { Avatar(account, 34) }
        }
    }
}

@Composable
private fun Avatar(account: SavedAudioAccount, size: Int) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center) {
        Text(account.username.ifBlank { account.displayName }.take(1).uppercase(AppUiText.locale()),
            color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.titleSmall)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountSheet(
    account: SavedAudioAccount, offline: Boolean, notifications: () -> Unit, settings: () -> Unit,
    servers: () -> Unit, sync: (() -> Unit)?, close: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = close, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 16.dp)) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Avatar(account, 46)
                Column(Modifier.weight(1f)) {
                    Text(account.username.ifBlank { account.displayName }, style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(account.displayName, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            if (!offline) SheetRow(R.drawable.ic_bell, stringResource(R.string.community_notifications), notifications)
            SheetRow(R.drawable.ic_tune, stringResource(R.string.app_settings_open), settings)
            sync?.let { SheetRow(R.drawable.ic_repeat, uiText(R.string.ui_browse_sync_library), it) }
            SheetRow(R.drawable.ic_servers, stringResource(R.string.nav_servers), servers)
        }
    }
}

@Composable
private fun SheetRow(icon: Int, label: String, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).clickable(onClick = action)
        .padding(horizontal = 12.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(painterResource(icon), null, tint = MaterialTheme.colorScheme.primary)
        Text(label, style = MaterialTheme.typography.titleSmall)
    }
}
