package org.audiofonyx.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import org.audiofonyx.app.playback.EqualizerCurve
import org.audiofonyx.app.playback.EqualizerPreset
import org.audiofonyx.app.playback.PlaybackSettings
import kotlin.math.roundToInt
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.audiofonyx.app.playback.ReplayGainMode
import org.audiofonyx.app.playback.StreamingQuality
import org.audiofonyx.core.FfiTrack
import org.audiofonyx.core.FfiMusicEntry

@Composable
private fun SoundGroup(title: String, detail: String, content: @Composable () -> Unit) {
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    PreferenceRow(title, detail, open, R.drawable.ic_sound) { open = !open }
    val body: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content()
        }
    }
    if (LocalReducedMotion.current) {
        if (open) body()
    } else {
        androidx.compose.animation.AnimatedVisibility(visible = open) { body() }
    }
}

@Composable
internal fun SoundPreferences(app: AudiofonyxApplication, account: SavedAudioAccount) {
    val settings by app.playbackSettings.state.collectAsState()
    val supported by androidx.compose.runtime.produceState<List<StreamingQuality>?>(null, account) {
        value = app.streamingQualities(account)
    }
    val choices = supported ?: listOf(StreamingQuality.Original)
    val streamOptions = listOf(StreamingQuality.Original, StreamingQuality.Compact)
    val fade = if (settings.crossfadeSeconds == 0) uiText(R.string.ui_no_crossfade) else uiText(R.string.ui_crossfade_seconds, settings.crossfadeSeconds)
    SoundGroup(uiText(R.string.ui_playback), "$fade · ReplayGain · ${settings.replayGain.label}") {
        CrossfadeSettings(app.playbackSettings, settings.crossfadeSeconds)
        PlaybackChoice("ReplayGain", settings.replayGain, ReplayGainMode.entries, { it.label }) {
            app.playbackSettings.setReplayGain(it)
        }
        SettingHint(uiText(R.string.ui_replaygain_help))
    }
    val curve = settings.equalizer
    val profile = EqualizerPreset.entries.firstOrNull { it.gains == curve.gains }?.label ?: uiText(R.string.ui_custom)
    SoundGroup(uiText(R.string.ui_equalizer), if (curve.enabled) profile else uiText(R.string.ui_off)) {
        EqualizerSettings(app.playbackSettings, curve)
    }
    SoundGroup(uiText(R.string.ui_stream_quality), uiText(R.string.ui_wifi_mobile_summary, settings.wifi.label, settings.mobile.label)) {
        PlaybackChoice(uiText(R.string.ui_wifi_quality), settings.wifi, streamOptions, { it.label }, choices::contains) {
            app.playbackSettings.setQuality(account.credentialReference, mobile = false, it)
        }
        PlaybackChoice(uiText(R.string.ui_mobile_quality), settings.mobile, streamOptions, { it.label }, choices::contains) {
            app.playbackSettings.setQuality(account.credentialReference, mobile = true, it)
        }
        if (settings.wifi !in choices || settings.mobile !in choices) {
            SettingHint(uiText(R.string.ui_stream_quality_fallback))
        }
        if (supported?.size == 1) SettingHint(uiText(R.string.ui_seekable_mp3_unsupported))
        SettingHint(uiText(R.string.ui_seekable_mp3_hint))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CrossfadeSettings(settings: PlaybackSettings, seconds: Int) {
    val slider = remember(seconds) {
        SliderState(seconds.toFloat(), PlaybackSettings.MAX_CROSSFADE_SECONDS - 1,
            0f..PlaybackSettings.MAX_CROSSFADE_SECONDS.toFloat())
    }
    val draft = slider.value.roundToInt()
    SettingValue(uiText(R.string.ui_track_crossfade), if (draft == 0) uiText(R.string.ui_off) else "$draft s")
    Slider(
        state = slider,
        onValueChange = { slider.value = it },
        onValueChangeFinished = { settings.setCrossfade(slider.value.roundToInt()) },
        modifier = Modifier.semantics { contentDescription = uiText(R.string.ui_crossfade_duration) },
    )
    SettingHint(uiText(R.string.ui_crossfade_help))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EqualizerSettings(settings: PlaybackSettings, curve: EqualizerCurve) {
    DisplayToggle(uiText(R.string.ui_equalizer_enable), curve.enabled, settings::setEqualizerEnabled)
    if (!curve.enabled) return
    var showPresets by remember { mutableStateOf(false) }
    val preset = EqualizerPreset.entries.firstOrNull { it.gains == curve.gains }
    Box {
        PreferenceRow(uiText(R.string.ui_profile), preset?.label ?: uiText(R.string.ui_custom), showPresets) { showPresets = true }
        ChoiceMenu(showPresets, { showPresets = false }, preset, EqualizerPreset.entries, { it.label }) {
            settings.setEqualizerPreset(it)
        }
    }
    EqualizerCurve.frequencies.forEachIndexed { index, frequency ->
        val gain = curve.gains[index]
        val band = if (frequency >= 1000) "${frequency / 1000} kHz" else "$frequency Hz"
        val slider = remember(index, gain) {
            SliderState(gain.toFloat(), 2 * EqualizerCurve.MAX_GAIN - 1,
                -EqualizerCurve.MAX_GAIN.toFloat()..EqualizerCurve.MAX_GAIN.toFloat())
        }
        val value = slider.value.roundToInt()
        SettingValue(band, "${if (value > 0) "+" else ""}$value dB")
        Slider(
            state = slider,
            onValueChange = { slider.value = it },
            onValueChangeFinished = { settings.setEqualizerBand(index, slider.value.roundToInt()) },
            modifier = Modifier.semantics { contentDescription = uiText(R.string.ui_band_gain, band) },
        )
    }
}

@Composable
internal fun <T> PlaybackChoice(
    title: String,
    selected: T,
    entries: List<T>,
    label: (T) -> String,
    enabled: (T) -> Boolean = { true },
    select: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        PreferenceRow(title, label(selected), open) { open = true }
        ChoiceMenu(open, { open = false }, selected, entries, label, enabled, select)
    }
}

@Composable
internal fun CollectionPlayback(
    app: AudiofonyxApplication,
    account: SavedAudioAccount,
    id: String,
    playlist: Boolean,
    canEditQueue: Boolean,
    onPlay: (List<FfiTrack>, Int) -> Unit,
    onQueue: (FfiTrack, Boolean) -> Unit,
    readEditableEntries: Boolean = false,
    artistLinks: (@Composable (List<FfiMusicEntry>) -> Unit)? = null,
) {
    var credits by remember(account, id, playlist) { mutableStateOf(emptyList<FfiMusicEntry>()) }
    var tracks by remember(account, id, playlist, readEditableEntries) { mutableStateOf(emptyList<FfiTrack>()) }
    var retry by remember(account, id, playlist, readEditableEntries) { mutableIntStateOf(0) }
    var loading by remember(account, id, playlist, readEditableEntries) { mutableStateOf(true) }
    var failed by remember(account, id, playlist, readEditableEntries) { mutableStateOf(false) }
    LaunchedEffect(account, id, playlist, readEditableEntries, retry) {
        loading = true
        failed = false
        try {
            // Publish one complete snapshot. A retry starts afresh if the server changed.
            val songs = mutableListOf<FfiTrack>()
            val artists = linkedMapOf<String, FfiMusicEntry>()
            var offset = 0u
            while (true) {
                val following = if (readEditableEntries) {
                    val page = app.playlistEntries(account, id, offset, 100u)
                    page.entries.mapTo(songs) { it.track }
                    page.next
                } else {
                    val page = app.downloadCollectionPage(account, id, playlist, offset, 100u)
                    page.albumArtists.forEach { artists.putIfAbsent(it.id, it) }
                    songs.addAll(page.tracks)
                    page.next
                } ?: break
                check(following > offset)
                offset = following
            }
            if (!playlist) songs.sortWith(albumOrder)
            tracks = songs
            credits = artists.values.toList()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }
    if (loading) Text(uiText(R.string.ui_songs_loading))
    if (failed) TextButton(onClick = { retry++ }) { Text(uiText(R.string.ui_playlist_load_retry)) }
    if (!loading && !failed && tracks.isEmpty()) Text(uiText(R.string.ui_no_songs_available))
    if (!loading && !failed && tracks.isNotEmpty()) {
        if (!playlist) {
            val summary = remember(tracks) {
                val names = tracks.mapNotNull { it.artist?.takeIf(String::isNotBlank) }.distinct()
                val artist = if (names.size > 1) uiText(R.string.ui_various_artists) else names.singleOrNull()
                val year = tracks.mapNotNull { it.year }.distinct().singleOrNull()
                val duration = tracks.takeIf { list -> list.all { (it.durationSeconds ?: 0.0) > 0 } }
                    ?.let { list -> playbackTime((list.sumOf { it.durationSeconds ?: 0.0 } * 1000).toLong()) }
                listOfNotNull(artist, year?.toString(), songCount(tracks.size), duration).joinToString(" · ")
            }
            if (credits.isNotEmpty()) artistLinks?.invoke(credits)
            Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        androidx.compose.material3.Button(onClick = { onPlay(tracks, 0) }, enabled = canEditQueue,
            modifier = Modifier.fillMaxWidth()) {
            androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_play), null)
            Text(if (playlist) uiText(R.string.ui_play_playlist) else uiText(R.string.ui_play_album), Modifier.padding(start = 8.dp))
        }
        val list = key(account, id, playlist) { rememberLazyListState() }
        if (!playlist) DiscNavigation(tracks, list)
        val matches = if (playlist) key(account, id) { PlaylistSearch(tracks) } else null
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp).padding(top = 4.dp), state = list) {
            items(count = matches?.size ?: tracks.size, key = { matches?.get(it) ?: it }) { row ->
                val index = matches?.get(row) ?: row
                TrackActions(tracks[index], canEditQueue, { onPlay(tracks, index) }, onQueue,
                    albumOrder = !playlist, playlistPosition = if (playlist) index + 1 else null)
            }
        }
    }
}
