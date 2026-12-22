package org.audiofonyx.app

import org.audiofonyx.core.splitArtistCredits

internal class ArtistCredits(values: Sequence<String>) {
    private val raw = values.filter(String::isNotBlank).distinct().toList()
    private val credits = raw.zip(splitArtistCredits(raw)).toMap()
    val names = credits.values.flatten().distinctBy { it.lowercase() }.sortedBy { it.lowercase() }
    fun namesFor(raw: String) = credits[raw].orEmpty()
}
