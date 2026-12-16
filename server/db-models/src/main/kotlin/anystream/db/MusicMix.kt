/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package anystream.db

import anystream.models.MetadataId
import anystream.models.api.MusicTrack
import kotlin.math.ln
import kotlin.random.Random
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

private const val MAX_ARTIST_RUN = 3

/** How much more often the artists that a mix starts from are in it. */
private const val OWN_ARTIST_WEIGHT = 5.0

internal class MixCandidate(
    val track: MusicTrack,
    /** Of the album. */
    val artistId: MetadataId,
    /** By an artist that the mix starts from. */
    val isOwnArtist: Boolean,
    /** With a genre that the mix starts from. */
    val sharesGenre: Boolean,
    val lastHeardAt: Instant?,
)

/**
 * At most [size] tracks that begin with [first]. Of the [others], related ones come before the rest, and what wasn't
 * heard recently is more likely.
 */
internal fun createMix(
    first: MixCandidate,
    others: List<MixCandidate>,
    size: Int,
    now: Instant,
    random: Random,
): List<MusicTrack> {
    // A shuffle where a higher weight tends to come earlier.
    val waiting = others
        .map { it to -ln(1 - random.nextDouble()) / it.weight(now) }
        .sortedWith(compareByDescending<Pair<MixCandidate, Double>> { it.first.isOwnArtist || it.first.sharesGenre }.thenBy { it.second })
        .mapTo(mutableListOf()) { it.first }
    val mix = mutableListOf(first)
    while (mix.size < size && waiting.isNotEmpty()) {
        val run = mix.takeLast(MAX_ARTIST_RUN).map(MixCandidate::artistId)
        val repeated = run.first().takeIf { run.size == MAX_ARTIST_RUN && run.distinct().size == 1 }
        // There can be nothing else in a small library.
        mix += waiting.removeAt(waiting.indexOfFirst { it.artistId != repeated }.coerceAtLeast(0))
    }
    return mix.map(MixCandidate::track)
}

private fun MixCandidate.weight(now: Instant): Double {
    val age = lastHeardAt?.let { now - it }
    val freshness = when {
        age == null || age > 30.days -> 1.0
        age > 7.days -> 0.6
        age > 1.days -> 0.3
        else -> 0.05
    }
    return if (isOwnArtist) freshness * OWN_ARTIST_WEIGHT else freshness
}
