package org.audiofonyx.app

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player

@Composable
internal fun PlayerAction(
    icon: Int,
    description: String,
    enabled: Boolean = true,
    active: Boolean? = null,
    onClick: () -> Unit,
) {
    val modifier = if (active == null) Modifier else Modifier.semantics { selected = active }
    val surface = if (enabled && active == true) {
        modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = .14f), CircleShape)
    } else modifier
    IconButton(onClick = onClick, enabled = enabled, modifier = surface) {
        Icon(
            painterResource(icon), description,
            tint = when {
                !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                active == true -> MaterialTheme.colorScheme.primary
                active == false -> MaterialTheme.colorScheme.onSurfaceVariant
                else -> MaterialTheme.colorScheme.onSurface
            },
        )
    }
}

@Composable
internal fun PlayControl(state: PlaybackUiState, compact: Boolean, onClick: () -> Unit) {
    val action = when {
        state.ended -> uiText(R.string.ui_play_again_queue)
        state.isPlaying -> uiText(R.string.ui_pause)
        state.canResume -> uiText(R.string.ui_continue_playing)
        else -> uiText(R.string.ui_play)
    }
    FilledIconButton(
        onClick = onClick,
        enabled = state.connected && (state.hasItem || state.canResume),
        modifier = Modifier.size(if (compact) 48.dp else 68.dp).semantics { contentDescription = action },
    ) {
        Crossfade(state.isPlaying, animationSpec = motion(150), label = uiText(R.string.ui_playback)) { playing ->
            Icon(
                painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play),
                contentDescription = null,
                modifier = Modifier.size(if (compact) 26.dp else 36.dp),
            )
        }
    }
}

@Composable
internal fun TransportControls(
    state: PlaybackUiState,
    previous: () -> Unit,
    play: () -> Unit,
    next: () -> Unit,
    shuffle: () -> Unit,
    repeat: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        PlayerAction(R.drawable.ic_shuffle, if (state.shuffle) uiText(R.string.ui_shuffle_disable) else uiText(R.string.ui_shuffle_enable),
            state.connected && state.hasItem, state.shuffle, shuffle)
        PlayerAction(R.drawable.ic_previous, uiText(R.string.ui_previous), state.connected && state.hasPrevious, onClick = previous)
        PlayControl(state, compact = false, onClick = play)
        PlayerAction(R.drawable.ic_next, uiText(R.string.ui_next), state.connected && state.hasNext, onClick = next)
        PlayerAction(
            if (state.repeatMode == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat,
            when (state.repeatMode) {
                Player.REPEAT_MODE_ONE -> uiText(R.string.ui_repeat_track_change)
                Player.REPEAT_MODE_ALL -> uiText(R.string.ui_repeat_queue_change)
                else -> uiText(R.string.ui_repeat_off_change)
            },
            state.connected && state.hasItem, state.repeatMode != Player.REPEAT_MODE_OFF, repeat,
        )
    }
}
