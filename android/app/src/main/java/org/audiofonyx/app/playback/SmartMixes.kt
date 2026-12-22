package org.audiofonyx.app.playback

import org.audiofonyx.app.R
import org.audiofonyx.app.uiText

import org.audiofonyx.app.SavedAudioAccount
import org.audiofonyx.core.FfiTrack
import kotlin.random.Random

internal enum class SmartList(val id: String, private val titleRes: Int, private val descriptionRes: Int) {
    Mix("mix", R.string.ui_smart_for_you, R.string.ui_smart_for_you_hint),
    MostPlayed("most-played", R.string.ui_most_played, R.string.ui_smart_most_played_hint),
    Recent("recent", R.string.ui_smart_recent, R.string.ui_smart_recent_hint),
    Rediscover("rediscover", R.string.ui_overlooked_favorites, R.string.ui_smart_overlooked_hint),;

    val title: String get() = uiText(titleRes)
    val description: String get() = uiText(descriptionRes)
}

internal data class SmartLists(
    val entries: Map<SmartList, List<FfiTrack>>,
    val favoritesUnavailable: Boolean,
    val offline: Boolean,
    val recentEpisodes: List<FfiTrack>,
)

internal fun makeSmartLists(
    account: SavedAudioAccount,
    history: List<ListeningEntry>,
    favorites: List<FfiTrack>,
    now: Long,
    random: Random,
    playableIds: Set<String>? = null,
): Map<SmartList, List<FfiTrack>> {
    fun eligible(track: FfiTrack): Boolean = account.owns(track) && track.releaseKind != "podcast" &&
        (playableIds == null || track.id in playableIds)
    val listens = history.filter { eligible(it.track) }
        .sortedByDescending { it.playedAt }
    val recent = listens.map { it.track }.distinctBy { it.id }
    val latest = listens.associateByLastPlay()
    val counts = listens.groupingBy { it.track.id }.eachCount()
    val favoriteTracks = favorites.filter(::eligible)
        .distinctBy { it.id }
    val cutoff = now - 14 * 24 * 60 * 60 * 1_000L
    val rediscover = favoriteTracks.filter { (latest[it.id] ?: Long.MIN_VALUE) < cutoff }
        .sortedBy { latest[it.id] ?: Long.MIN_VALUE }
    val mostPlayed = recent.sortedByDescending { counts.getValue(it.id) }
    // Alternate the two sources. Shared entries occupy a single slot.
    val favoritesPool = favoriteTracks.shuffled(random).iterator()
    val historyPool = recent.shuffled(random).iterator()
    val mix = linkedMapOf<String, FfiTrack>()
    while (mix.size < MAX_TRACKS && (favoritesPool.hasNext() || historyPool.hasNext())) {
        if (favoritesPool.hasNext()) {
            val track = favoritesPool.next()
            mix.putIfAbsent(track.id, track)
        }
        if (mix.size < MAX_TRACKS && historyPool.hasNext()) {
            val track = historyPool.next()
            mix.putIfAbsent(track.id, track)
        }
    }

    return mapOf(
        SmartList.Mix to mix.values.toList(),
        SmartList.MostPlayed to mostPlayed.take(MAX_TRACKS),
        SmartList.Recent to recent.take(MAX_TRACKS),
        SmartList.Rediscover to rediscover.take(MAX_TRACKS),
    )
}

private fun List<ListeningEntry>.associateByLastPlay(): Map<String, Long> = buildMap {
    for (entry in this@associateByLastPlay) putIfAbsent(entry.track.id, entry.playedAt)
}

private const val MAX_TRACKS = 40
