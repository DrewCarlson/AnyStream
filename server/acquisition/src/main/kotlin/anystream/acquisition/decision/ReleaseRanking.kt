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

import anystream.acquisition.release.ReleaseName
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
            .then(profile.grading.compareReleases(wanted))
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

    /** The best one first. Of several by the group of the season, that is the one like the present files. */
    fun <T> sort(
        releases: Collection<T>,
        decisionOf: (T) -> ReleaseDecision,
    ): List<T> {
        val sorted = releases.sortedWith { first, second -> compare(decisionOf(first), decisionOf(second)) }.toMutableList()
        if (profile.groupItem == null) return sorted
        sorted
            .filter { release -> decisionOf(release).let { it.isAccepted && it.isOfFollowedGroup() } }
            .groupBy { decisionOf(it).items }
            .values
            .filter { it.size > 1 }
            .forEach { ofGroup ->
                val first = ofGroup.first()
                val usual = findUsual(decisionOf(first), ofGroup.map(decisionOf)) ?: return@forEach
                val best = ofGroup.first { decisionOf(it) === usual }
                if (best === first) return@forEach
                sorted.remove(best)
                sorted.add(sorted.indexOf(first), best)
            }
        return sorted
    }

    private fun ReleaseDecision.isOfFollowedGroup(): Boolean {
        val group = candidate.name?.group ?: return false
        val followed = wanted.items.filter { it.id in items }.mapNotNull { it.followedGroup }
        return followed.isNotEmpty() && followed.all { it.equals(group, ignoreCase = true) }
    }

    /** Not one that the [first] would replace soon after, or that nobody has. */
    private fun findUsual(
        first: ReleaseDecision,
        others: List<ReleaseDecision>,
    ): ReleaseDecision? {
        val group = first.candidate.name?.group
        val seasons = wanted.items
            .filter { it.id in first.items }
            .map { it.seasonId }
            .toSet()
        val present = wanted.items
            .filter { it.seasonId in seasons }
            .mapNotNull { it.file?.release }
            .filter { it.group.equals(group, ignoreCase = true) }
        val resolution = present.findMostCommon { it.quality.resolution }
        val source = present.findMostCommon { it.quality.source }
        val codec = present.findMostCommon { it.videoCodec }
        return others
            .filter { it.candidate.isReliable() || !first.candidate.isReliable() }
            .filter { other -> other.score?.let { first.score?.improves(it) } == false }
            .maxByOrNull { other ->
                val name = other.candidate.name
                listOf(
                    resolution != null && name?.quality?.resolution == resolution,
                    source != null && name?.quality?.source == source,
                    codec != null && name?.videoCodec == codec,
                ).count { it }
            }
    }

    private fun <T : Any> List<ReleaseName>.findMostCommon(value: (ReleaseName) -> T?): T? =
        mapNotNull(value)
            .groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key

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

internal fun ReleaseCandidate.isReliable(): Boolean =
    when (protocol) {
        DownloadProtocol.TORRENT -> (seeders ?: 0) >= RELIABLE_SEEDERS
        DownloadProtocol.USENET -> true
    }
