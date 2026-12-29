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
package anystream.acquisition.decision

import anystream.models.DownloadProtocol
import anystream.models.MetadataId
import kotlin.math.abs
import kotlin.math.ln
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** Fewer than these can stop at any time. */
private const val RELIABLE_SEEDERS = 3
private val SEEDER_STEPS = listOf(3, 10, 50, 250)
private const val MANY_GRABS = 10

/** Older posts miss parts more often. */
private val FRESH_POST = 365.days

/**
 * Sorts the releases of one search, the best one first. The accepted ones come before the others, and only the same
 * release is equal to itself.
 *
 * A Usenet download comes from the servers of the user and not from other people. It counts as one with enough seeders,
 * and as one with many when it's fresh or was downloaded often.
 */
class ReleaseRanking(
    private val profile: QualityProfile,
    private val wanted: WantedRelease,
    private val now: Instant,
    /** What only keeps the server from replacing a file doesn't count then. */
    private val isOfPerson: Boolean = false,
) : Comparator<ReleaseDecision> {
    private val runtimes: Map<MetadataId, Duration?> = wanted.items.associate { it.id to it.runtime }

    private val order: Comparator<ReleaseDecision> =
        compareByDescending<ReleaseDecision> { if (isOfPerson) it.isSuitable else it.isAccepted }
            .thenBy { it.tier ?: Int.MAX_VALUE }
            .thenByDescending { it.candidate.isReliable() }
            .thenByDescending {
                it.candidate.name
                    ?.revision
                    ?.real ?: 0
            }.thenByDescending {
                it.candidate.name
                    ?.revision
                    ?.version ?: 0
            }.thenByDescending { it.hasLanguage() }
            .thenByDescending { it.statesLanguage() }
            .thenByDescending { it.points }
            .thenBy { profile.preferredProtocol != null && it.candidate.protocol != profile.preferredProtocol }
            .thenByDescending { it.countWantedItems() }
            .thenByDescending { it.candidate.sourceStep() }
            .thenBy { it.candidate.provider.priority }
            .thenBy { it.distanceFromPreferredSize() }
            // From here on, the order only has to be the same each time.
            .thenByDescending { it.candidate.seeders ?: 0 }
            .thenByDescending { it.candidate.grabs ?: 0 }
            .thenByDescending { it.candidate.publishedAt ?: Instant.DISTANT_PAST }
            .thenBy { it.candidate.providerId }
            .thenBy { it.candidate.releaseId }

    override fun compare(
        first: ReleaseDecision,
        second: ReleaseDecision,
    ): Int = order.compare(first, second)

    private fun ReleaseCandidate.isReliable(): Boolean =
        when (protocol) {
            DownloadProtocol.TORRENT -> (seeders ?: 0) >= RELIABLE_SEEDERS
            DownloadProtocol.USENET -> true
        }

    /** From 0 to 4, comparable between the protocols. */
    private fun ReleaseCandidate.sourceStep(): Int =
        when (protocol) {
            DownloadProtocol.TORRENT -> {
                SEEDER_STEPS.count { (seeders ?: 0) >= it }
            }

            DownloadProtocol.USENET -> {
                val isFresh = publishedAt != null && now - publishedAt < FRESH_POST
                val isOftenLoaded = (grabs ?: 0) >= MANY_GRABS
                2 + (if (isFresh) 1 else 0) + (if (isOftenLoaded) 1 else 0)
            }
        }

    private fun ReleaseDecision.hasLanguage(): Boolean =
        candidate.name?.languages?.has(profile.audioLanguage, wanted.originalLanguage, candidate.provider.multiLanguages) == true

    private fun ReleaseDecision.statesLanguage(): Boolean =
        candidate.name?.languages?.states(profile.audioLanguage, wanted.originalLanguage, candidate.provider.multiLanguages) == true

    private fun ReleaseDecision.countWantedItems(): Int = (items - skippedItems).size

    /** Half and double the size are equally far away. Unknown sizes come last. */
    private fun ReleaseDecision.distanceFromPreferredSize(): Double {
        val name = candidate.name ?: return Double.MAX_VALUE
        val size = candidate.sizeBytes?.takeIf { it > 0 } ?: return Double.MAX_VALUE
        val runtime = items.map { runtimes[it] ?: return Double.MAX_VALUE }.fold(Duration.ZERO, Duration::plus)
        val preferred = profile.sizeRangeOf(name.quality, runtime)?.preferred?.takeIf { it > 0 } ?: return Double.MAX_VALUE
        return abs(ln(size.toDouble() / preferred))
    }
}
