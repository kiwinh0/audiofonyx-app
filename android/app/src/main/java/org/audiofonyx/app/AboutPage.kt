package org.audiofonyx.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private const val PROJECT = "https://github.com/kiwinh0/audiofonyx-app"

internal fun appVersion(context: Context): String =
    context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

@Composable
internal fun AboutPage(app: AudiofonyxApplication, account: SavedAudioAccount?, offline: Boolean) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val version = remember { appVersion(context) }
    val server by produceState<Pair<Boolean, String>>(false to "", account, offline) {
        value = account?.let { app.serverVersion(it, offline) } ?: (false to "")
    }
    var licence by rememberSaveable { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    fun open(url: String) {
        // A phone without a browser has nothing to open the page with.
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(Modifier.fillMaxWidth().padding(vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Logo()
            Text("Audiofonyx", style = MaterialTheme.typography.headlineMedium)
            Text(stringResource(R.string.about_version, version), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val (online, serverVersion) = server
        if (account != null) {
            PageHeading(stringResource(R.string.about_server))
            val state = when {
                online -> stringResource(R.string.about_connected, serverVersion)
                serverVersion.isNotEmpty() -> stringResource(R.string.about_offline, serverVersion)
                else -> stringResource(R.string.about_offline_unknown)
            }
            RowGroup { ServerRow(R.drawable.ic_servers, account.displayName, state, account.endpoint) }
        }
        PageHeading(stringResource(R.string.about_project))
        RowGroup {
            MenuRow(R.drawable.ic_news, stringResource(R.string.about_news), stringResource(R.string.about_news_hint)) {
                open("$PROJECT/releases")
            }
            MenuRow(R.drawable.ic_code, stringResource(R.string.about_source), "github.com/kiwinh0") { open(PROJECT) }
            MenuRow(R.drawable.ic_report, stringResource(R.string.about_report), stringResource(R.string.about_report_hint)) {
                open("$PROJECT/issues/new")
            }
        }
        PageHeading(stringResource(R.string.about_legal))
        RowGroup {
            MenuRow(R.drawable.ic_licence, stringResource(R.string.about_licence), "MIT · © 2026 kiwinho") { licence = true }
            MenuRow(R.drawable.ic_packages, stringResource(R.string.about_third), stringResource(R.string.about_third_hint)) {
                open("$PROJECT/blob/main/THIRD_PARTY_NOTICES.md")
            }
        }
        RowGroup {
            val hint = stringResource(if (copied) R.string.about_copied else R.string.about_copy_hint)
            MenuRow(R.drawable.ic_copy, stringResource(R.string.about_copy), hint) {
                // The address of the server is left out: these details are meant to be shared.
                val details = "Audiofonyx $version\nServer ${serverVersion.ifEmpty { "?" }}\n" +
                    "Android ${Build.VERSION.RELEASE} (${Build.MANUFACTURER} ${Build.MODEL})"
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Audiofonyx", details)))
                    copied = true
                }
            }
        }
        SettingHint(stringResource(R.string.about_privacy))
    }
    if (licence) {
        val text = remember { context.resources.openRawResource(R.raw.licence).bufferedReader().use { it.readText() } }
        AlertDialog(
            onDismissRequest = { licence = false },
            title = { Text(stringResource(R.string.about_licence)) },
            text = { Text(text, Modifier.verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall) },
            confirmButton = { TextButton({ licence = false }) { Text(stringResource(R.string.about_close)) } },
        )
    }
}

@Composable
private fun Logo() {
    // The icon of the app: its wave over its gradient, which Compose cannot read as a picture.
    val ink = colorResource(R.color.audiofonyx_ink)
    val lagoon = colorResource(R.color.audiofonyx_lagoon)
    Box(Modifier.size(92.dp).clip(RoundedCornerShape(28.dp)).background(Brush.linearGradient(listOf(ink, lagoon)))) {
        Image(painterResource(R.drawable.audiofonyx_wave), null, Modifier.fillMaxSize())
    }
}
