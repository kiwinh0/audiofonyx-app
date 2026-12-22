package org.audiofonyx.app.playback

import org.audiofonyx.app.R
import org.audiofonyx.app.SavedAudioAccount
import org.audiofonyx.core.FfiTrack

internal enum class CarHomeTab(val mediaId: String, val label: Int, val icon: Int) {
    Recent("audiofonyx:recent", R.string.car_recent, R.drawable.ic_car_recent),
    Favorites("audiofonyx:favorites", R.string.car_favorites, R.drawable.ic_car_favorite),
    Downloads("audiofonyx:downloads", R.string.car_downloads, R.drawable.ic_car_download),
    Library("audiofonyx:library-home", R.string.car_library, R.drawable.ic_library),
}

internal fun carHomeTabs(limit: Int): List<CarHomeTab> {
    val count = limit.coerceIn(1, CarHomeTab.entries.size)
    if (count == 1) return listOf(CarHomeTab.Recent)
    return CarHomeTab.entries.take(count - 1) + CarHomeTab.Library
}

internal fun recentCarTracks(
    account: SavedAudioAccount,
    history: List<ListeningEntry>,
    downloaded: Set<String>?,
): List<FfiTrack> = history.asSequence()
    .filter { account.owns(it.track) && (downloaded == null || it.track.id in downloaded) }
    .sortedByDescending { it.playedAt }
    .map { it.track }
    .distinctBy { it.id }
    .toList()
