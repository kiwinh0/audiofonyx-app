package org.audiofonyx.app

import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

private enum class AdminPage(@StringRes val title: Int, val icon: Int) {
    Downloads(R.string.srv_nav_downloads, R.drawable.ic_car_download),
    Requests(R.string.srv_nav_requests, R.drawable.ic_bell),
    Users(R.string.srv_account_users, R.drawable.ic_person),
    Library(R.string.srv_nav_library, R.drawable.ic_library),
    Storage(R.string.srv_maintenance_heading, R.drawable.ic_servers),
    Tools(R.string.srv_nav_tools, R.drawable.ic_tune),
    Updates(R.string.srv_updates_heading, R.drawable.ic_update),
}

@Composable
internal fun AdministrationPages(session: ServerSession) {
    if (!session.admin) return Notice(uiText(R.string.srv_nav_admin_only), error = true)
    var page by rememberSaveable(session.account.accountId) { mutableStateOf<AdminPage?>(null) }
    val open = page
    if (open != null) InnerPage(uiText(open.title), uiText(R.string.srv_nav_admin)) { page = null }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when (open) {
            null -> ServerHome(session) { session.touch(); page = it }
            AdminPage.Downloads -> DownloadsPage(session)
            AdminPage.Requests -> RequestsPage(session)
            AdminPage.Users -> UsersPage(session)
            AdminPage.Library -> LibraryPage(session)
            AdminPage.Storage -> StoragePage(session)
            AdminPage.Tools -> ToolsPage(session)
            AdminPage.Updates -> UpdatesPage(session)
        }
    }
}

@Composable
private fun size(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)

private fun fact(label: Int, value: Any) = "${uiText(label)}: $value"

/** How full something is, as the one kind of bar of these pages. */
@Composable
private fun LevelBar(fraction: Float, color: Color = MaterialTheme.colorScheme.primary) {
    Box(Modifier.fillMaxWidth().height(8.dp).clip(SmallTileShape).background(strongCard())) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(color))
    }
}

@Composable
private fun Level(label: String, detail: String, fraction: Float?) {
    Column(Modifier.groupedRow().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (fraction != null) LevelBar(fraction)
    }
}

@Composable
private fun ServerHome(session: ServerSession, open: (AdminPage) -> Unit) {
    val inbox = serverData(session) { session.get("auth/notifications?limit=1") }
    val metrics = serverData(session, every = 5_000) { session.get("settings/system-metrics") }
    val pending = inbox.value?.optInt("pending_requests") ?: 0
    val update = inbox.value?.text("update_version").orEmpty()
    RowGroup {
        AdminPage.entries.forEach { page ->
            MenuRow(page.icon, uiText(page.title), when {
                page == AdminPage.Requests && pending > 0 -> fact(R.string.srv_requests_tab_pending, pending)
                page == AdminPage.Updates && update.isNotEmpty() -> uiText(R.string.srv_updates_ready, update)
                else -> null
            }) { open(page) }
        }
    }
    PageHeading(uiText(R.string.srv_server_info_usage))
    WithServerData(metrics) { data ->
        RowGroup {
            val cpu = data.optJSONObject("cpu")?.takeUnless { it.isNull("percent") }?.optDouble("percent")
            Level("CPU", cpu?.let { "${it.roundToInt()} %" } ?: uiText(R.string.srv_server_info_unavailable), cpu?.let { (it / 100).toFloat() })
            Usage(uiText(R.string.srv_server_info_memory), data.optJSONObject("memory"))
            Usage(uiText(R.string.srv_server_info_disk), data.optJSONObject("disk"))
        }
    }
}

@Composable
private fun Usage(label: String, data: JSONObject?) {
    val total = data?.optLong("totalBytes") ?: 0
    val used = data?.optLong("usedBytes") ?: 0
    if (total <= 0) Level(label, uiText(R.string.srv_server_info_unavailable), null)
    else Level(label, uiText(R.string.srv_downloads_ready_of, size(used), size(total)), used.toFloat() / total)
}

// Downloads

private enum class DownloadView(@StringRes val title: Int, val icon: Int, val states: Set<String>) {
    Active(R.string.srv_downloads_view_active, R.drawable.ic_car_download, emptySet()),
    Ready(R.string.srv_downloads_view_ready, R.drawable.ic_library, setOf("ready")),
    Failed(R.string.srv_downloads_view_failed, R.drawable.ic_repeat, setOf("failed")),
    Cancelled(R.string.srv_downloads_view_cancelled, R.drawable.ic_clear, setOf("cancelled"));

    fun holds(state: String) = if (this == Active) state !in FINISHED else state in states
}

private val FINISHED = setOf("ready", "failed", "cancelled")

private fun stateText(state: String) = uiText(when (state) {
    "queued" -> R.string.srv_downloads_state_queued
    "searching" -> R.string.srv_downloads_state_searching
    "resolving" -> R.string.srv_downloads_state_resolving
    "downloading" -> R.string.srv_downloads_state_downloading
    "verifying" -> R.string.srv_downloads_state_verifying
    "tagging" -> R.string.srv_downloads_state_tagging
    "importing" -> R.string.srv_downloads_state_importing
    "ready" -> R.string.srv_downloads_state_ready
    "failed" -> R.string.srv_downloads_state_failed
    else -> R.string.srv_downloads_state_cancelled
})

private fun JSONObject.hasCover() = text("track_id").isNotEmpty() || text("cover_url").isNotEmpty()

/** The cover of a song that is on its way, or of the one already in the library. */
@Composable
private fun WantedCover(session: ServerSession, item: JSONObject, side: Int) {
    val shape = Modifier.size(side.dp).clip(ButtonShape)
    val track = item.text("track_id")
    if (track.isEmpty()) return CatalogCover(item.text("cover_url").ifEmpty { null }, R.drawable.ic_car_music, shape, 200)
    val image by produceState<ImageBitmap?>(null, session, track) {
        value = try {
            val bytes = session.bytes("library/tracks/$track/cover?size=200")
            withContext(Dispatchers.Default) { decodeCover(bytes, 200) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
    CoverPicture(image, R.drawable.ic_car_music, shape)
}

@Composable
private fun DownloadsPage(session: ServerSession) {
    val work = rememberServerWork()
    val data = serverData(session, every = 3_000) { session.get("acquisition/wanted?limit=500") }
    var view by rememberSaveable { mutableStateOf(DownloadView.Active) }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var clearing by remember { mutableStateOf(false) }
    ConnectedTabs(DownloadView.entries.map { TabItem(it, uiText(it.title), it.icon) }, view) { view = it; expanded = null }
    WorkNotice(work)
    fun act(method: String, path: String, vararg fields: Pair<String, Any?>) = work.run {
        session.change(method, path, *fields)
        data.reload()
    }
    WithServerData(data) { page ->
        val paused = page.optBoolean("paused")
        val all = page.list("wanted")
        val shown = all.filter { view.holds(it.text("state")) }
        if (view == DownloadView.Active) {
            if (paused) Notice(uiText(R.string.srv_downloads_queue_paused))
            EndRow {
                FilledTonalButton(enabled = !work.busy, onClick = { act("PUT", "acquisition/queue", "paused" to !paused) }) {
                    Text(uiText(if (paused) R.string.srv_downloads_resume else R.string.srv_downloads_pause))
                }
            }
        } else if (shown.isNotEmpty()) EndRow {
            TextButton(enabled = !work.busy, onClick = { clearing = true }) { Text(uiText(R.string.srv_downloads_clear)) }
        }
        if (shown.isEmpty()) Notice(uiText(when (view) {
            DownloadView.Active -> R.string.srv_downloads_no_active_downloads
            DownloadView.Ready -> R.string.srv_downloads_empty_ready
            DownloadView.Failed -> R.string.srv_downloads_empty_failed
            DownloadView.Cancelled -> R.string.srv_downloads_empty_cancelled
        }))
        shown.groupBy { item -> item.text("album").ifBlank { null } }.forEach { (album, songs) ->
            key(album) {
                DownloadCard(session, album ?: uiText(R.string.srv_downloads_loose), songs,
                    // The cover may come from a song that is already in the library.
                    all.firstOrNull { album != null && it.text("album") == album && it.hasCover() } ?: songs.first(),
                    expanded == album.orEmpty(), work.busy,
                    toggle = { session.touch(); expanded = if (expanded == album.orEmpty()) null else album.orEmpty() }, act = ::act)
            }
        }
    }
    if (clearing) ConfirmDialog(uiText(R.string.srv_downloads_clear), uiText(R.string.srv_downloads_clear_list),
        uiText(R.string.srv_downloads_clear), close = { clearing = false }) {
        act("DELETE", "acquisition/wanted?state=${view.states.single()}")
    }
}

@Composable
private fun DownloadCard(
    session: ServerSession, title: String, songs: List<JSONObject>, cover: JSONObject, open: Boolean, busy: Boolean,
    toggle: () -> Unit, act: (String, String, Array<out Pair<String, Any?>>) -> Unit,
) {
    val running = songs.firstOrNull { it.text("state") == "downloading" }
        ?: songs.firstOrNull { it.text("state") !in FINISHED + "queued" }
    val lead = running ?: songs.first()
    RowGroup {
        Column(Modifier.groupedRow().clickable(role = Role.Button, onClick = toggle).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                WantedCover(session, cover, 60)
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(lead.text("artist"), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(listOf(songCount(songs.size), stateText(lead.text("state"))).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, maxLines = 1)
                }
                Chevron()
            }
            if (running != null) LevelBar(running.optDouble("progress", 0.0).toFloat())
        }
        if (open) songs.forEach { item -> key(item.text("id")) { WantedRow(session, item, busy, act) } }
    }
}

@Composable
private fun WantedRow(
    session: ServerSession, item: JSONObject, busy: Boolean, act: (String, String, Array<out Pair<String, Any?>>) -> Unit,
) {
    val state = item.text("state")
    val path = "acquisition/wanted/${item.text("id")}"
    var removing by remember { mutableStateOf(false) }
    Row(Modifier.groupedRow().padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        WantedCover(session, item, 44)
        Column(Modifier.weight(1f)) {
            Text(item.text("title"), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(stateText(state) + if (state == "downloading") " · ${(item.optDouble("progress", 0.0) * 100).roundToInt()} %" else "",
                style = MaterialTheme.typography.bodySmall, maxLines = 1,
                color = if (state == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (state == "failed" || state == "cancelled") PlayerAction(R.drawable.ic_repeat, uiText(R.string.srv_downloads_retry), !busy) {
            act("POST", "$path/retry", emptyArray())
        }
        if (state in FINISHED) PlayerAction(R.drawable.ic_clear, uiText(R.string.srv_downloads_remove_entry), !busy) { removing = true }
        else PlayerAction(R.drawable.ic_clear, uiText(R.string.srv_downloads_cancel), !busy && !item.optBoolean("import_pending")) {
            act("POST", "$path/cancel", emptyArray())
        }
    }
    if (removing) ConfirmDialog(uiText(R.string.srv_downloads_remove_entry), uiText(R.string.srv_downloads_remove_this_entry_from_download_history),
        uiText(R.string.srv_downloads_remove), close = { removing = false }) { act("DELETE", path, emptyArray()) }
}

// Requests

@Composable
private fun RequestsPage(session: ServerSession) {
    val work = rememberServerWork()
    val data = serverData(session, every = 15_000) { session.get("acquisition/requests?limit=200").list("requests") }
    var status by rememberSaveable { mutableStateOf("pending") }
    ConnectedTabs(listOf(
        TabItem("pending", uiText(R.string.srv_requests_tab_pending), R.drawable.ic_car_recent),
        TabItem("approved", uiText(R.string.srv_requests_tab_approved), R.drawable.ic_car_download),
        TabItem("rejected", uiText(R.string.srv_requests_tab_rejected), R.drawable.ic_clear),
    ), status) { status = it }
    WorkNotice(work)
    WithServerData(data) { all ->
        val shown = all.filter { it.text("status") == status }
        if (shown.isEmpty()) Notice(uiText(R.string.srv_requests_nothing_here))
        shown.forEach { item ->
            key(item.text("id")) {
                RowGroup {
                    Row(Modifier.groupedRow().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                        WantedCover(session, item, 60)
                        Column(Modifier.weight(1f)) {
                            Text(item.text("title").ifBlank { uiText(R.string.community_request_fallback) },
                                style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOf(item.text("artist"), item.text("album")).filter(String::isNotBlank).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOf(item.text("requester_username"), serverDate(item.text("created_at"))).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (status == "pending") Row(Modifier.groupedRow().padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                        fun review(decision: String, said: Int) = work.run(said) {
                            session.change("PUT", "acquisition/requests/${item.text("id")}", "decision" to decision)
                            data.reload()
                        }
                        TextButton(enabled = !work.busy, onClick = { review("reject", R.string.srv_requests_rejected_notice) }) {
                            Text(uiText(R.string.srv_requests_reject_action))
                        }
                        Button(enabled = !work.busy, onClick = { review("approve", R.string.srv_requests_approved_notice) }) {
                            Text(uiText(R.string.srv_requests_approve))
                        }
                    }
                }
            }
        }
    }
}

// Users

@Composable
private fun UsersPage(session: ServerSession) {
    val work = rememberServerWork()
    val data = serverData(session) { session.get("users").list("users") }
    var editing by remember { mutableStateOf<JSONObject?>(null) }
    var deleting by remember { mutableStateOf<JSONObject?>(null) }
    WorkNotice(work)
    WithServerData(data) { users ->
        RowGroup {
            users.forEach { user ->
                val mine = user.text("id") == session.account.userId
                ServerRow(R.drawable.ic_person, user.text("username"),
                    uiText(if (user.text("role") == "admin") R.string.srv_account_admin_role else R.string.srv_account_user_role) +
                        if (mine) " · ${uiText(R.string.srv_account_self)}" else "") {
                    if (!mine) {
                        PlayerAction(R.drawable.ic_tune, uiText(R.string.srv_account_edit_user, user.text("username")), !work.busy) { editing = user }
                        PlayerAction(R.drawable.ic_clear, uiText(R.string.srv_account_delete_user, user.text("username")), !work.busy) { deleting = user }
                    }
                }
            }
        }
        EndRow { Button(enabled = !work.busy, onClick = { editing = JSONObject() }) { Text(uiText(R.string.srv_account_add_user)) } }
    }
    editing?.let { user ->
        UserDialog(user, close = { editing = null }) { name, password, role ->
            val id = user.text("id")
            work.run(if (id.isEmpty()) R.string.srv_account_created_user else R.string.srv_account_updated_user) {
                if (id.isEmpty()) session.change("POST", "users", "username" to name, "password" to password, "role" to role)
                else session.change("PUT", "users/$id", "username" to name, "role" to role)
                data.reload()
            }
        }
    }
    deleting?.let { user ->
        ConfirmDialog(uiText(R.string.srv_account_delete_user_title), uiText(R.string.srv_account_delete_prompt, user.text("username")),
            uiText(R.string.srv_account_delete_user_title), close = { deleting = null }) {
            work.run(R.string.srv_account_removed_user) { session.change("DELETE", "users/${user.text("id")}"); data.reload() }
        }
    }
}

@Composable
private fun UserDialog(user: JSONObject, close: () -> Unit, save: (String, String, String) -> Unit) {
    val creating = user.text("id").isEmpty()
    var name by remember { mutableStateOf(user.text("username")) }
    var admin by remember { mutableStateOf(user.text("role") == "admin") }
    val password = rememberTextFieldState()
    AlertDialog(onDismissRequest = close,
        title = { Text(if (creating) uiText(R.string.srv_account_add_user) else uiText(R.string.srv_account_edit_user, user.text("username"))) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(64) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text(uiText(R.string.srv_account_username)) })
                if (creating) {
                    PasswordField(password, uiText(R.string.connect_password), fresh = true)
                    SettingHint(uiText(R.string.srv_account_new_pass_min))
                }
                BinaryChoice(uiText(R.string.srv_account_user_role), uiText(R.string.srv_account_admin_role), admin, true) { admin = it }
            }
        },
        confirmButton = {
            TextButton(enabled = name.trim().length >= 2 && (!creating || password.text.length >= 8), onClick = {
                close()
                save(name.trim(), password.text.toString(), if (admin) "admin" else "listener")
            }) { Text(uiText(R.string.ui_save)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(uiText(R.string.ui_cancel)) } })
}

// Library, storage, tools and updates

@Composable
private fun LibraryPage(session: ServerSession) {
    val work = rememberServerWork()
    val stats = serverData(session) { session.get("maintenance/storage") }
    val scan = serverData(session, every = 3_000) { session.get("library/scan") }
    WorkNotice(work)
    WithServerData(stats) { data ->
        Facts(
            uiText(R.string.srv_server_info_tracks) to data.optInt("library_tracks").toString(),
            uiText(R.string.srv_server_info_albums) to data.optInt("library_albums").toString(),
            uiText(R.string.srv_server_info_artists) to data.optInt("library_artists").toString(),
            uiText(R.string.srv_server_info_audio_storage) to size(data.optLong("library_bytes")),
        )
    }
    PageHeading(uiText(R.string.srv_library_last_scan))
    WithServerData(scan) { data ->
        val running = data.text("state") == "running"
        LaunchedEffect(running) { if (!running) stats.reload() }
        when (data.text("state")) {
            "running" -> Notice(uiText(R.string.srv_library_scanning), busy = true)
            "failed" -> Notice(uiText(R.string.srv_library_scan_failed), error = true)
            "done" -> Notice(listOf(uiText(R.string.srv_library_scan_complete), serverDate(data.text("finished_at"))).joinToString(" · "))
            else -> Notice(uiText(R.string.srv_server_info_no_scan))
        }
        EndRow {
            Button(enabled = !running && !work.busy, onClick = { work.run { session.change("POST", "library/scan"); scan.reload() } }) {
                Text(uiText(R.string.srv_library_scan))
            }
        }
    }
}

@Composable
private fun Facts(vararg rows: Pair<String, String>) = RowGroup {
    rows.forEach { (label, value) ->
        Row(Modifier.groupedRow().padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun StoragePage(session: ServerSession) {
    val work = rememberServerWork()
    val data = serverData(session) { session.get("maintenance/storage") }
    val schedule = serverData(session) { session.get("maintenance/backup-schedule").optInt("interval_hours") }
    var deleting by remember { mutableStateOf<String?>(null) }
    WorkNotice(work)
    WithServerData(data) { report ->
        report.text("pending_restore").takeIf(String::isNotEmpty)?.let { Notice(uiText(R.string.srv_maintenance_pending, it)) }
        Facts(
            uiText(R.string.srv_maintenance_free_space) to size(report.optLong("free_bytes")),
            uiText(R.string.srv_maintenance_library) to size(report.optLong("library_bytes")),
            uiText(R.string.srv_maintenance_database) to size(report.optLong("database_bytes")),
            uiText(R.string.srv_maintenance_backup) to size(report.optLong("backups_bytes")),
        )
        PageHeading(uiText(R.string.srv_maintenance_backup))
        SettingHint(uiText(R.string.srv_maintenance_backup_help))
        schedule.value?.let { hours ->
            val choices = listOf(0 to R.string.srv_maintenance_disabled, 6 to R.string.srv_maintenance_six,
                12 to R.string.srv_maintenance_twelve, 24 to R.string.srv_maintenance_day, 168 to R.string.srv_maintenance_week)
                .map { (value, label) -> value to uiText(label) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(uiText(R.string.srv_maintenance_auto), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                ChoiceButton(choices.firstOrNull { it.first == hours }?.second ?: uiText(R.string.srv_maintenance_auto_every, hours),
                    choices, uiText(R.string.srv_maintenance_frequency), !work.busy) { every ->
                    work.run { session.change("PUT", "maintenance/backup-schedule", "interval_hours" to every); schedule.reload() }
                }
            }
        }
        val backups = report.list("backups")
        if (backups.isEmpty()) Notice(uiText(R.string.srv_maintenance_empty)) else RowGroup {
            backups.forEach { backup ->
                ServerRow(R.drawable.ic_servers, serverDate(backup.text("modified_at")), size(backup.optLong("size_bytes"))) {
                    PlayerAction(R.drawable.ic_clear, uiText(R.string.srv_maintenance_delete_title), !work.busy) { deleting = backup.text("name") }
                }
            }
        }
        EndRow {
            Button(enabled = !work.busy, onClick = { work.run { session.change("POST", "maintenance/backups"); data.reload() } }) {
                Text(uiText(R.string.srv_maintenance_create))
            }
        }
        SettingHint(uiText(R.string.srv_app_admin_web_only))
    }
    deleting?.let { name ->
        ConfirmDialog(uiText(R.string.srv_maintenance_delete_title), uiText(R.string.srv_maintenance_delete_confirm, name),
            uiText(R.string.srv_maintenance_delete), close = { deleting = null }) {
            work.run { session.change("DELETE", "maintenance/backups/$name"); data.reload() }
        }
    }
}

@Composable
private fun ToolsPage(session: ServerSession) {
    val work = rememberServerWork()
    val data = serverData(session) { session.get("tools").list("tools") }
    val automatic = serverData(session) { session.get("tools/auto-update").optBoolean("enabled") }
    WorkNotice(work)
    if (work.busy) Notice(uiText(R.string.srv_updates_checking), busy = true)
    WithServerData(data) { tools ->
        RowGroup {
            tools.forEach { tool ->
                val version = tool.text("active_version")
                val latest = tool.text("latest_version")
                val newer = tool.optBoolean("managed") && latest.isNotEmpty() && latest != version && tool.text("pinned_version").isEmpty()
                ServerRow(R.drawable.ic_tune, tool.text("display_name"),
                    if (tool.text("active_source") == "missing") uiText(R.string.srv_tools_missing)
                    else version.ifEmpty { uiText(R.string.srv_tools_system) },
                    if (newer) "${uiText(R.string.srv_tools_latest)} $latest" else null) {
                    if (newer) TextButton(enabled = !work.busy, onClick = {
                        work.run(R.string.srv_tools_latest_activated) {
                            session.change("POST", "tools/${tool.text("name")}/install", "version" to latest, "activate" to true)
                            data.reload()
                        }
                    }) { Text(uiText(R.string.srv_updates_install)) }
                }
            }
        }
        automatic.value?.let { enabled ->
            SwitchRow(uiText(R.string.srv_tools_auto), null, enabled, !work.busy) { on ->
                work.run { session.change("PUT", "tools/auto-update", "enabled" to on); automatic.reload() }
            }
        }
        EndRow {
            FilledTonalButton(enabled = !work.busy, onClick = {
                work.run(R.string.srv_tools_checked) { session.change("POST", "tools/check"); data.reload() }
            }) { Text(uiText(R.string.srv_tools_check)) }
        }
    }
}

@Composable
private fun SwitchRow(title: String, detail: String?, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            detail?.let { SettingHint(it) }
        }
        Switch(checked, change, enabled = enabled)
    }
}

/** How long the server may take to come back with the new version. */
private const val RESTART_LIMIT = 5 * 60_000L

@Composable
private fun UpdatesPage(session: ServerSession) {
    val work = rememberServerWork()
    val data = serverData(session) { session.get("settings/updates") }
    var asking by remember { mutableStateOf(false) }
    var installing by remember { mutableStateOf<String?>(null) }
    WorkNotice(work)
    WithServerData(data) { release ->
        val current = release.text("current")
        val version = release.text("version")
        val newer = version.isNotEmpty() && version != current
        Facts(uiText(R.string.srv_tools_version).replaceFirstChar { it.titlecase(AppUiText.locale()) } to current)
        when {
            installing != null -> Notice(uiText(R.string.srv_updates_step_restart) + " " + uiText(R.string.srv_updates_keep_open), busy = true)
            !release.optBoolean("configured") -> Notice(uiText(R.string.srv_updates_unconfigured))
            newer -> {
                Notice(uiText(R.string.srv_updates_ready, version))
                PageHeading(uiText(R.string.srv_updates_whats_new, version))
                // The notes are written in Markdown; the marks add nothing on a phone.
                Text(release.text("notes").replace("**", "").trim(), style = MaterialTheme.typography.bodyMedium)
            }
            else -> Notice(uiText(R.string.srv_updates_up_to_date))
        }
        if (installing == null) {
            EndRow {
                FilledTonalButton(enabled = !work.busy, onClick = {
                    work.run { session.change("POST", "settings/updates/check"); data.reload() }
                }) { Text(uiText(R.string.srv_updates_check)) }
                if (newer && release.optBoolean("can_install") && !release.optBoolean("launcher_outdated")) {
                    Button(enabled = !work.busy, onClick = { asking = true }) { Text(uiText(R.string.srv_updates_install)) }
                }
            }
            if (newer && !release.optBoolean("can_install")) SettingHint(uiText(R.string.srv_api_error_updates_notice_only))
            if (newer && release.optBoolean("launcher_outdated")) SettingHint(uiText(R.string.srv_updates_launcher_outdated, version))
            SwitchRow(uiText(R.string.srv_updates_betas), uiText(R.string.srv_updates_betas_help), release.optBoolean("betas"), !work.busy) { on ->
                work.run { session.change("PUT", "settings/updates/betas", "enabled" to on); data.reload() }
            }
        }
        if (asking) ConfirmDialog(uiText(R.string.srv_updates_ready, version),
            uiText(R.string.srv_updates_backup_first) + " " + uiText(R.string.srv_updates_keep_open),
            uiText(R.string.srv_updates_install), danger = false, close = { asking = false }) {
            work.run {
                installing = version
                try {
                    session.change("POST", "settings/updates/apply", "version" to version)
                    awaitVersion(session, version)
                    work.done = null
                } finally {
                    installing = null
                    data.reload()
                }
            }
        }
    }
}

/** The server stops answering while it restarts: that is part of the update, not a failure. */
private suspend fun awaitVersion(session: ServerSession, version: String) {
    val limit = android.os.SystemClock.elapsedRealtime() + RESTART_LIMIT
    while (android.os.SystemClock.elapsedRealtime() < limit) {
        delay(3_000)
        session.touch()
        try {
            val status = session.get("settings/updates")
            if (status.text("current") == version) return
            if (status.text("step").isEmpty() && status.text("queued_version").isEmpty() && status.text("problem").isNotEmpty()) break
        } catch (refusal: ServerRefusal) {
            if (refusal.status !in 502..504) throw refusal
        } catch (_: org.audiofonyx.core.CoreException) {
            continue
        }
    }
    throw ServerRefusal(0, "updates_install_failed")
}
