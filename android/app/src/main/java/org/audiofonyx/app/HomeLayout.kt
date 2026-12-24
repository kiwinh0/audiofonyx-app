package org.audiofonyx.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

internal enum class HomeBlock(private val labelRes: Int) {
    Feature(R.string.ui_home_feature), Time(R.string.home_time), Albums(R.string.home_arrivals), Recent(R.string.ui_home_recent),
    MostPlayed(R.string.ui_most_played), Rediscover(R.string.ui_overlooked_favorites);

    val label: String get() = uiText(labelRes)

    companion object {
        val defaults = listOf(Feature, Time, Albums, Recent)
        private const val VERSION = "2:"

        /** A layout saved before the time block existed gets it once, behind the first block. */
        fun read(value: String?): List<HomeBlock> {
            if (value.isNullOrEmpty()) return defaults
            val saved = value.removePrefix(VERSION).split(',').mapNotNull { name -> entries.find { it.name == name } }.distinct()
            if (value.startsWith(VERSION)) return saved.ifEmpty { defaults }
            val place = if (saved.firstOrNull() == Feature) 1 else 0
            return (saved - Time).toMutableList().apply { add(place, Time) }
        }

        fun write(layout: List<HomeBlock>) = VERSION + layout.joinToString(",") { it.name }
    }
}

@Composable
internal fun HomeCustomize(account: SavedAudioAccount, layout: List<HomeBlock>, save: (List<HomeBlock>) -> Unit) {
    var editing by remember(account) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.End) {
        FilledTonalButton(onClick = { editing = true }) {
            Icon(painterResource(R.drawable.ic_tune), null, Modifier.size(20.dp))
            Text(uiText(R.string.ui_home_customize), Modifier.padding(start = 8.dp))
        }
    }
    if (!editing) return
    var draft by remember(layout) { mutableStateOf(layout) }
    AlertDialog(
        onDismissRequest = { editing = false },
        title = { Text(uiText(R.string.ui_home_customize)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                (draft + HomeBlock.entries.filterNot { it in draft }).forEach { block ->
                    val index = draft.indexOf(block)
                    key(block) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(index >= 0, enabled = index < 0 || draft.size > 1,
                                onCheckedChange = { draft = if (it) draft + block else draft - block })
                            Text(block.label, Modifier.weight(1f))
                            if (index >= 0) {
                                for (delta in listOf(-1, 1)) {
                                    val up = delta < 0
                                    IconButton(enabled = index + delta in draft.indices, onClick = {
                                        draft = draft.toMutableList().apply {
                                            add(index + delta, removeAt(index))
                                        }
                                    }) {
                                        Icon(painterResource(R.drawable.ic_collapse),
                                            uiText(if (up) R.string.ui_move_up_named else R.string.ui_move_down_named, block.label),
                                            Modifier.rotate(if (up) 180f else 0f).size(20.dp))
                                    }
                                }
                            }
                        }
                    }
                }
                TextButton(onClick = { draft = HomeBlock.defaults }) { Text(uiText(R.string.ui_home_reset)) }
            }
        },
        confirmButton = { Button(onClick = { save(draft); editing = false }) { Text(uiText(R.string.ui_save)) } },
        dismissButton = { TextButton(onClick = { editing = false }) { Text(uiText(R.string.ui_cancel)) } },
    )
}
