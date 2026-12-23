package org.audiofonyx.app

import android.content.Context
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class ThemeMode(private val labelRes: Int) {
    System(R.string.app_language_system), Light(R.string.app_theme_light), Dark(R.string.app_theme_dark),;

    val label: String get() = uiText(labelRes)
}

private val lyricDelays = listOf(0, -50, -100, -150, -200, -300, -500, 50, 100, 150, 200, 300, 500)

internal data class Appearance(
    val theme: ThemeMode,
    val reducedMotion: Boolean,
    val audioSummary: Boolean,
    val upcoming: Boolean,
    val remaining: Boolean,
    val lyricDelayMs: Int,
)

internal class AppPreferences(context: Context) {
    private val file = context.getSharedPreferences("audiofonyx.appearance.v1", Context.MODE_PRIVATE)
    private val options = MutableStateFlow(Appearance(
        ThemeMode.entries.firstOrNull { it.name == file.getString("theme", null) } ?: ThemeMode.System,
        file.getBoolean("reducedMotion", false),
        file.getBoolean("audioSummary", true),
        file.getBoolean("upcoming", true),
        file.getBoolean("remaining", false),
        file.getInt("lyricDelayMs", 0).takeIf { it in lyricDelays } ?: 0,
    ))
    val state = options.asStateFlow()

    fun save(value: Appearance) {
        file.edit {
            putString("theme", value.theme.name)
            putBoolean("reducedMotion", value.reducedMotion)
            putBoolean("audioSummary", value.audioSummary)
            putBoolean("upcoming", value.upcoming)
            putBoolean("remaining", value.remaining)
            putInt("lyricDelayMs", value.lyricDelayMs)
        }
        options.value = value
    }
}

@Composable
internal fun DisplayToggle(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(value = checked, role = Role.Switch, onValueChange = change)
        .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked, onCheckedChange = null)
    }
}

@Composable
internal fun AppSettings(app: AudiofonyxApplication, account: SavedAudioAccount, close: () -> Unit) {
    val preferences = app.appearance
    val current by preferences.state.collectAsState()
    val activity = LocalActivity.current
    val currentLanguage = activity?.let(AppLanguage::current) ?: AppLanguage.System
    val languageLabels = AppLanguage.entries.associateWith { it.ownName ?: stringResource(R.string.app_language_system) }
    val themeLabels = mapOf(
        ThemeMode.System to stringResource(R.string.app_language_system),
        ThemeMode.Light to stringResource(R.string.app_theme_light),
        ThemeMode.Dark to stringResource(R.string.app_theme_dark),
    )
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.widthIn(max = 620.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    PlayerAction(R.drawable.ic_collapse, stringResource(R.string.app_back_servers), onClick = close)
                    Text(stringResource(R.string.app_settings), style = MaterialTheme.typography.titleLarge)
                }
                Column(Modifier.widthIn(max = 620.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp)) {
                    SectionHeading(stringResource(R.string.app_appearance))
                    PlaybackChoice(stringResource(R.string.app_language), currentLanguage, AppLanguage.entries, languageLabels::getValue) {
                        if (activity != null) AppLanguage.select(activity, it)
                    }
                    PlaybackChoice(stringResource(R.string.app_theme), current.theme, ThemeMode.entries, themeLabels::getValue) {
                        preferences.save(current.copy(theme = it))
                    }
                    DisplayToggle(stringResource(R.string.app_reduce_motion), current.reducedMotion) {
                        preferences.save(current.copy(reducedMotion = it))
                    }
                    SectionHeading(stringResource(R.string.app_now_playing))
                    DisplayToggle(stringResource(R.string.app_audio_quality), current.audioSummary) {
                        preferences.save(current.copy(audioSummary = it))
                    }
                    DisplayToggle(stringResource(R.string.app_next_track), current.upcoming) {
                        preferences.save(current.copy(upcoming = it))
                    }
                    DisplayToggle(stringResource(R.string.app_remaining_time), current.remaining) {
                        preferences.save(current.copy(remaining = it))
                    }
                    PlaybackChoice(stringResource(R.string.app_lyric_timing), current.lyricDelayMs, lyricDelays, ::lyricDelayLabel) { preferences.save(current.copy(lyricDelayMs = it)) }
                    SectionHeading(stringResource(R.string.app_sound_connection))
                    SoundPreferences(app, account)
                    DownloadPreferences(app, account, null, null)
                }
            }
        }
    }
}

private fun lyricDelayLabel(ms: Int) = when {
    ms < 0 -> uiText(R.string.ui_lyric_advance, -ms)
    ms > 0 -> uiText(R.string.ui_lyric_delay, ms)
    else -> uiText(R.string.ui_no_adjustment)
}

@Composable
internal fun LyricTimingMenu(preferences: AppPreferences, current: Appearance) {
    var open by remember { mutableStateOf(false) }
    Box {
        PlayerAction(R.drawable.ic_tune, uiText(R.string.ui_lyric_timing_format, lyricDelayLabel(current.lyricDelayMs)),
            active = current.lyricDelayMs != 0) { open = true }
        ChoiceMenu(open, { open = false }, current.lyricDelayMs, lyricDelays, ::lyricDelayLabel) {
            preferences.save(current.copy(lyricDelayMs = it))
        }
    }
}

@Composable
internal fun <T> ChoiceMenu(
    open: Boolean, dismiss: () -> Unit, current: T?, entries: List<T>,
    label: (T) -> String, enabled: (T) -> Boolean = { true }, choose: (T) -> Unit,
) {
    DropdownMenu(expanded = open, onDismissRequest = dismiss) {
        entries.forEach { entry ->
            val chosen = entry == current
            DropdownMenuItem(
                text = { Text(label(entry)) },
                modifier = Modifier.semantics { selected = chosen },
                leadingIcon = {
                    RadioButton(selected = chosen, onClick = null, enabled = enabled(entry))
                },
                enabled = enabled(entry),
                onClick = {
                    dismiss()
                    choose(entry)
                },
            )
        }
    }
}
