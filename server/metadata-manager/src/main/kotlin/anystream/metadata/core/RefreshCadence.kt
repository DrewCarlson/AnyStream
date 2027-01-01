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
package anystream.metadata.core

import anystream.di.ServerScope
import anystream.metadata.core.api.ProviderRecord
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.ReleaseDateType
import anystream.models.ShowStatus
import anystream.models.TitleReleaseDateRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/** Understands the names providers use, like "Returning Series" or "InProduction". */
internal fun parseShowStatus(status: String?): ShowStatus? {
    val name = status?.lowercase().orEmpty()
    return when {
        listOf("end", "cancel", "finish").any(name::contains) -> ShowStatus.ENDED
        listOf("planned", "production", "pilot", "upcoming").any(name::contains) -> ShowStatus.UPCOMING
        listOf("returning", "continuing").any(name::contains) -> ShowStatus.CONTINUING
        else -> null
    }
}

private val HOME_TYPES = setOf(ReleaseDateType.DIGITAL, ReleaseDateType.DISC, ReleaseDateType.TV)
private val HOME_AFTER_CINEMA = 90.days
private val HOME_AFTER_FIRST_DATE = 365.days

/**
 * How often a movie is refreshed that is monitored and has no file, as its [dates] decide when it's searched. Null when nothing
 * new is expected anymore.
 */
fun findAwaitedInterval(
    dates: Collection<TitleReleaseDateRow>,
    now: Instant,
): Duration? {
    fun findFirst(types: Set<ReleaseDateType>) = dates.filter { it.type in types }.minOfOrNull { it.date.atStartOfDayIn(TimeZone.UTC) }

    val home = findFirst(HOME_TYPES)
    val cinema = findFirst(setOf(ReleaseDateType.CINEMA))
    // Once it's out, the date of a cinema doesn't matter anymore.
    val deciding = if (home != null && home <= now) listOf(home) else listOfNotNull(home, cinema)
    if (deciding.any { (it - now).absoluteValue <= 7.days }) return 12.hours
    val expected = home
        ?: cinema?.let { it + HOME_AFTER_CINEMA }
        ?: findFirst(ReleaseDateType.entries.toSet())?.let { it + HOME_AFTER_FIRST_DATE }
    return 3.days.takeIf { expected == null || now < expected + 90.days }
}

private val TAKES_DETAILS_FOR = 14.days
private val EPISODE_ORDER = compareBy<AwaitedEpisode>({ it.season }, { it.number })

/** @property isAwaited whether it's monitored and has no file, so that its date and title decide when and as what it's searched. */
class AwaitedEpisode(
    val season: Int?,
    val number: Int?,
    val title: String?,
    val airsAt: Instant?,
    val isAwaited: Boolean,
)

/**
 * How often a show is refreshed because an awaited episode has no date or title yet. Those are usually added soon after the episode
 * before it has aired. Null when the usual time is enough.
 */
fun findAwaitedEpisodeInterval(
    episodes: Collection<AwaitedEpisode>,
    now: Instant,
): Duration? {
    val isIncomplete = episodes
        .filter { (it.season ?: 0) > 0 }
        .sortedWith(EPISODE_ORDER)
        .zipWithNext()
        .any { (before, episode) ->
            val sinceBefore = before.airsAt?.let { now - it }
            episode.isAwaited &&
                (episode.airsAt == null || episodeTitleKey(episode.title) == null) &&
                sinceBefore != null &&
                sinceBefore >= Duration.ZERO &&
                sinceBefore <= TAKES_DETAILS_FOR
        }
    return 1.days.takeIf { isIncomplete }
}

/** The provider can answer with an old record, and has the rest some time later. */
private val RETRIES = listOf(6.hours, 12.hours, 1.days, 3.days)

/** Whether the countries or the ids of the networks are missing. */
internal val ProviderRecord.isOldRecord: Boolean
    get() = when (this) {
        is ProviderRecord.Movie -> countries == null
        is ProviderRecord.TvShow -> countries == null || (networks.isNotEmpty() && networks.none { it.tmdbId != null })
        else -> false
    }

/** When a title that [isOldRecord] is refreshed again after so many [attempts], null for its usual time. */
internal fun findRetry(attempts: Int): Duration? = RETRIES.getOrNull(attempts)

/**
 * Pure helper that picks the next refresh time for a metadata record based on
 * its release / airing signals. Cadence values are pulled from [SettingsLookup]
 * (seeded by V2 migration with the §2.5 defaults).
 *
 * Plan §2.5.
 */
@SingleIn(ServerScope::class)
@Inject
class RefreshCadence(
    private val settings: SettingsLookup,
) {
    /**
     * Compute the next refresh instant for a freshly-written [ProviderRecord].
     *
     * @param awaitedDates of a movie that is monitored and has no file, null for all others.
     */
    suspend fun computeNextRefreshAt(
        record: ProviderRecord,
        now: Instant,
        awaitedDates: List<TitleReleaseDateRow>? = null,
    ): Instant =
        when (record) {
            is ProviderRecord.Movie -> {
                val next = computeMovie(record.releaseDate, now)
                val interval = awaitedDates?.let { findAwaitedInterval(it, now) }
                if (interval == null) next else minOf(next, now + interval)
            }

            is ProviderRecord.TvShow -> {
                val next = computeShow(
                    status = record.status,
                    firstAirDate = record.firstAirDate,
                    lastAirDate = record.lastAirDate,
                    nextAirDate = record.nextAirDate,
                    now = now,
                )
                if (record.isAiring(now)) minOf(next, now + ONE_DAY) else next
            }

            is ProviderRecord.TvSeason -> {
                computeMovie(record.airDate, now)
            }

            // treat seasons like dated content
            is ProviderRecord.TvEpisode -> {
                computeMovie(record.airDate, now)
            }
        }

    /** Whether an episode airs soon or has just aired, when its details are still added. */
    private fun ProviderRecord.TvShow.isAiring(now: Instant): Boolean =
        seasons.any { season ->
            season.episodes.any { episode -> episode.airDate?.let { (it - now).absoluteValue < SEVEN_DAYS } == true }
        }

    /**
     * Field-level entry point used by tests and for re-computing cadence from
     * an already-persisted [Metadata] row when a full [ProviderRecord] is not
     * on hand.
     */
    suspend fun computeNextRefreshAt(
        kind: MediaKind,
        mediaType: MediaType?,
        status: String?,
        firstAirDate: Instant?,
        lastAirDate: Instant?,
        nextAirDate: Instant?,
        releaseDate: Instant?,
        now: Instant,
    ): Instant {
        return when {
            kind == MediaKind.TV && mediaType == MediaType.TV_SHOW -> {
                computeShow(status, firstAirDate, lastAirDate, nextAirDate, now)
            }

            else -> {
                computeMovie(releaseDate ?: firstAirDate, now)
            }
        }
    }

    private suspend fun computeShow(
        status: String?,
        firstAirDate: Instant?,
        lastAirDate: Instant?,
        nextAirDate: Instant?,
        now: Instant,
    ): Instant {
        if (parseShowStatus(status) == ShowStatus.ENDED) {
            return now + settings.refreshEndedCadence()
        }
        // Currently airing with a known next air date.
        if (nextAirDate != null) {
            val lead = settings.refreshAiringLeadWindow()
            val trail = settings.refreshAiringTrailWindow()
            val leadTarget = nextAirDate - lead
            return when {
                // The date can be moved forward until then.
                now < leadTarget -> minOf(leadTarget, now + DEFAULT_HIATUS_CADENCE)

                now < nextAirDate -> nextAirDate

                now < nextAirDate + trail -> nextAirDate + trail

                else -> now + DEFAULT_HIATUS_CADENCE
            }
        }
        // On hiatus or between seasons.
        if (lastAirDate != null || firstAirDate != null) {
            return now + DEFAULT_HIATUS_CADENCE
        }
        return now + DEFAULT_FALLBACK
    }

    private suspend fun computeMovie(
        releaseDate: Instant?,
        now: Instant,
    ): Instant {
        if (releaseDate == null) return now + DEFAULT_FALLBACK
        val delta = releaseDate - now
        return when {
            // Future release buckets:
            delta > THIRTY_DAYS -> now + settings.refreshUnreleasedFarCadence()

            delta > ONE_DAY -> now + settings.refreshUnreleasedNearCadence()

            delta > Duration.ZERO -> now + settings.refreshUnreleasedImminentCadence()

            // Just-released (within 7d after): aggressive.
            -delta < SEVEN_DAYS -> now + settings.refreshUnreleasedImminentCadence()

            // Released within 90d.
            -delta < NINETY_DAYS -> now + settings.refreshReleasedRecentCadence()

            // Older.
            else -> now + settings.refreshReleasedOldCadence()
        }
    }

    companion object {
        private val ONE_DAY: Duration = 1.days
        private val SEVEN_DAYS: Duration = 7.days
        private val THIRTY_DAYS: Duration = 30.days
        private val NINETY_DAYS: Duration = 90.days
        private val DEFAULT_FALLBACK: Duration = 30.days
        private val DEFAULT_HIATUS_CADENCE: Duration = 7.days // weekly per §2.5 hiatus row
    }
}
