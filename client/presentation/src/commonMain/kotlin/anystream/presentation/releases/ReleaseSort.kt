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
package anystream.presentation.releases

import anystream.models.api.FoundRelease

enum class ReleaseSort {
    /** Like the server sorts them for a title. */
    BEST,
    QUALITY,
    SIZE,
    AGE,

    /** Usenet has none, so that its releases come after them, by the number of downloads. */
    SEEDERS,
    NAME,
}

data class ReleaseOrder(
    val sort: ReleaseSort,
    /** Whether the largest, best or newest is first. */
    val isDescending: Boolean = sort != ReleaseSort.NAME,
) {
    /** Null when there is only one. */
    val directionLabel: String?
        get() = when (sort) {
            ReleaseSort.BEST -> null
            ReleaseSort.QUALITY -> if (isDescending) "Highest first" else "Lowest first"
            ReleaseSort.SIZE -> if (isDescending) "Largest first" else "Smallest first"
            ReleaseSort.AGE -> if (isDescending) "Newest first" else "Oldest first"
            ReleaseSort.SEEDERS -> if (isDescending) "Most first" else "Fewest first"
            ReleaseSort.NAME -> if (isDescending) "Z to A" else "A to Z"
        }

    val reversed: ReleaseOrder get() = copy(isDescending = !isDescending)
}

class ReleaseSorting(
    val order: ReleaseOrder,
    /** Those that make a difference for the releases, with their labels. */
    val options: List<Pair<ReleaseSort, String>>,
    val onChange: (ReleaseOrder) -> Unit,
)

internal fun sortingOf(
    releases: List<FoundRelease>,
    order: ReleaseOrder,
    hasBest: Boolean,
    onChange: (ReleaseOrder) -> Unit,
): ReleaseSorting {
    val hasSeeders = releases.any { it.seeders != null }
    val options = listOfNotNull(
        (ReleaseSort.BEST to "Best match").takeIf { hasBest },
        ReleaseSort.QUALITY to "Quality",
        ReleaseSort.SIZE to "Size",
        ReleaseSort.AGE to "Age",
        (ReleaseSort.SEEDERS to if (hasSeeders || !releases.hasPopularity) "Seeders" else "Downloads")
            .takeIf { releases.hasPopularity || order.sort == ReleaseSort.SEEDERS },
        ReleaseSort.NAME to "Name",
    )
    return ReleaseSorting(order, options, onChange)
}

/** Whether anything is known about how many others have them. */
internal val List<FoundRelease>.hasPopularity: Boolean get() = any { it.seeders != null || it.grabs != null }

/** Those that say nothing about it are always last. Equal ones stay in the order of the server. */
internal fun List<FoundRelease>.sortedBy(order: ReleaseOrder): List<FoundRelease> {
    fun <T : Comparable<T>> by(value: (FoundRelease) -> T?): Comparator<FoundRelease> {
        val present = if (order.isDescending) reverseOrder<T>() else naturalOrder()
        return compareBy(nullsLast(present), value)
    }
    return when (order.sort) {
        ReleaseSort.BEST -> this
        ReleaseSort.QUALITY -> sortedWith(by { it.qualityRank })
        ReleaseSort.SIZE -> sortedWith(by { release -> release.sizeBytes?.takeIf { it > 0 } })
        ReleaseSort.AGE -> sortedWith(by { it.publishedAt })
        ReleaseSort.SEEDERS -> sortedWith(by { it.seeders }.then(by { it.grabs }))
        ReleaseSort.NAME -> sortedWith(by { it.title.lowercase() })
    }
}

/** From the worst to the best, like the server names them. */
private val SOURCES =
    listOf("Workprint", "CAM", "Telesync", "Telecine", "Screener", "Regional", "TV", "DVD", "WEBRip", "WEB-DL", "Blu-ray")

private const val REMUX = "Remux"

/** The resolution counts first, then where it comes from. Null when neither is known. */
private val FoundRelease.qualityRank: Int?
    get() {
        val words = quality?.split(' ') ?: return null
        val resolution = words.firstNotNullOfOrNull { it.removeSuffix("p").toIntOrNull() }
        val source = words.maxOf { SOURCES.indexOf(it) }
        if (resolution == null && source < 0) return null
        return (resolution ?: 0) * 100 + (source + 1) * 2 + if (REMUX in words) 1 else 0
    }
