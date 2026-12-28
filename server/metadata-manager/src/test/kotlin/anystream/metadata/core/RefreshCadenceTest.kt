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

import anystream.metadata.core.api.ProviderRecord
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.ReleaseDateType
import anystream.models.RemoteId
import anystream.models.TitleReleaseDateRow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.comparables.shouldBeBetween
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

private class FakeSettings(
    private val airingLead: Duration = 24.hours,
    private val airingTrail: Duration = 6.hours,
    private val unreleasedFar: Duration = 7.days,
    private val unreleasedNear: Duration = 1.days,
    private val unreleasedImminent: Duration = 1.hours,
    private val releasedRecent: Duration = 7.days,
    private val releasedOld: Duration = 90.days,
    private val ended: Duration = 90.days,
) : SettingsLookup {
    override suspend fun refreshAiringLeadWindow() = airingLead

    override suspend fun refreshAiringTrailWindow() = airingTrail

    override suspend fun refreshUnreleasedFarCadence() = unreleasedFar

    override suspend fun refreshUnreleasedNearCadence() = unreleasedNear

    override suspend fun refreshUnreleasedImminentCadence() = unreleasedImminent

    override suspend fun refreshReleasedRecentCadence() = releasedRecent

    override suspend fun refreshReleasedOldCadence() = releasedOld

    override suspend fun refreshEndedCadence() = ended
}

class RefreshCadenceTest :
    FunSpec({

        val now: Instant = Instant.parse("2026-04-30T00:00:00Z")
        val cadence = RefreshCadence(FakeSettings())

        test("a movie that somebody waits for is refreshed often around its dates") {
            val home = ReleaseDateType.DIGITAL
            val cinema = ReleaseDateType.CINEMA

            fun find(vararg dates: Pair<ReleaseDateType, Duration>) =
                findAwaitedInterval(
                    dates.map { (type, distance) ->
                        TitleReleaseDateRow(MetadataId("movie"), type, "", (now + distance).toLocalDateTime(TimeZone.UTC).date)
                    },
                    now,
                )
            find(home to 5.days) shouldBe 12.hours
            find(home to (-7).days) shouldBe 12.hours
            find(cinema to 2.days, home to 90.days) shouldBe 12.hours
            find(cinema to (-20).days, home to 60.days) shouldBe 3.days
            find(home to (-80).days) shouldBe 3.days
            find(home to (-91).days) shouldBe null
            // The cinemas don't matter anymore.
            find(cinema to 2.days, home to (-91).days) shouldBe null
            find(cinema to (-170).days) shouldBe 3.days
            find(cinema to (-190).days) shouldBe null
            find() shouldBe 3.days
        }

        test("waiting for a movie never makes its refresh later") {
            val record = ProviderRecord.Movie(RemoteId.parseOrThrow("wire:movie:1"), "x", releaseDate = now - 900.days)
            val usual = cadence.computeNextRefreshAt(record, now)
            cadence.computeNextRefreshAt(record, now, emptyList()) shouldBe minOf(usual, now + 3.days)
            val old = listOf(TitleReleaseDateRow(MetadataId("movie"), ReleaseDateType.DIGITAL, "", LocalDate(2020, 1, 1)))
            cadence.computeNextRefreshAt(record, now, old) shouldBe usual
        }

        test("airing show with future next_air_date schedules ~lead before that date")
            .config(timeout = Duration.parse("10s")) {
                val nextAir = now + 3.days
                val record = ProviderRecord.TvShow(
                    remoteId = RemoteId.parseOrThrow("wire:tv:1"),
                    title = "x",
                    status = "Returning Series",
                    nextAirDate = nextAir,
                    firstAirDate = now - 30.days,
                )
                val nextRefresh = cadence.computeNextRefreshAt(record, now)
                // Expect nextAir - 24h
                nextRefresh shouldBe (nextAir - 24.hours)
            }

        test("a show whose next episode is far away is still refreshed every week")
            .config(timeout = Duration.parse("10s")) {
                val record = ProviderRecord.TvShow(
                    remoteId = RemoteId.parseOrThrow("wire:tv:1"),
                    title = "x",
                    status = "Returning Series",
                    nextAirDate = now + 90.days,
                )
                cadence.computeNextRefreshAt(record, now) shouldBe now + 7.days
            }

        test("airing show within lead window but before nextAir snaps to nextAir")
            .config(timeout = Duration.parse("10s")) {
                val nextAir = now + 6.hours
                val record = ProviderRecord.TvShow(
                    remoteId = RemoteId.parseOrThrow("wire:tv:1"),
                    title = "x",
                    status = "Returning Series",
                    nextAirDate = nextAir,
                )
                cadence.computeNextRefreshAt(record, now) shouldBe nextAir
            }

        test("airing show after next_air_date refreshes again at trail window")
            .config(timeout = Duration.parse("10s")) {
                val nextAir = now - 1.hours
                val record = ProviderRecord.TvShow(
                    remoteId = RemoteId.parseOrThrow("wire:tv:1"),
                    title = "x",
                    status = "Returning Series",
                    nextAirDate = nextAir,
                )
                cadence.computeNextRefreshAt(record, now) shouldBe (nextAir + 6.hours)
            }

        test("a show is refreshed every day while an episode airs soon or has just aired")
            .config(timeout = Duration.parse("10s")) {
                val showId = RemoteId.parseOrThrow("wire:tv:1")

                fun show(
                    status: String,
                    vararg airDates: Instant?,
                ) = ProviderRecord.TvShow(
                    remoteId = showId,
                    title = "x",
                    status = status,
                    firstAirDate = now - 365.days,
                    seasons = listOf(
                        ProviderRecord.TvSeason(
                            remoteId = RemoteId.parseOrThrow("wire:tv:1-1"),
                            showRemoteId = showId,
                            seasonNumber = 1,
                            episodes = airDates.mapIndexed { index, airDate ->
                                ProviderRecord.TvEpisode(
                                    remoteId = RemoteId.parseOrThrow("wire:tv:1-1-$index"),
                                    showRemoteId = showId,
                                    seasonNumber = 1,
                                    episodeNumber = index,
                                    title = "x",
                                    airDate = airDate,
                                )
                            },
                        ),
                    ),
                )
                cadence.computeNextRefreshAt(show("Returning Series", now - 30.days, now - 2.days), now) shouldBe now + 1.days
                cadence.computeNextRefreshAt(show("Returning Series", now + 5.days), now) shouldBe now + 1.days
                cadence.computeNextRefreshAt(show("Ended", now - 2.days), now) shouldBe now + 1.days
                cadence.computeNextRefreshAt(show("Returning Series", now - 30.days, now + 30.days, null), now) shouldBe now + 7.days
            }

        test("ended show uses ended cadence")
            .config(timeout = Duration.parse("10s")) {
                val record = ProviderRecord.TvShow(
                    remoteId = RemoteId.parseOrThrow("wire:tv:1"),
                    title = "x",
                    status = "Ended",
                    lastAirDate = now - 365.days,
                )
                cadence.computeNextRefreshAt(record, now) shouldBe (now + 90.days)
            }

        test("cancelled show uses ended cadence")
            .config(timeout = Duration.parse("10s")) {
                val record = ProviderRecord.TvShow(
                    remoteId = RemoteId.parseOrThrow("wire:tv:1"),
                    title = "x",
                    status = "Canceled",
                )
                cadence.computeNextRefreshAt(record, now) shouldBe (now + 90.days)
            }

        test("unreleased far movie (>30 days out) uses far cadence")
            .config(timeout = Duration.parse("10s")) {
                val record = ProviderRecord.Movie(
                    remoteId = RemoteId.parseOrThrow("wire:movie:1"),
                    title = "x",
                    releaseDate = now + 60.days,
                )
                cadence.computeNextRefreshAt(record, now) shouldBe (now + 7.days)
            }

        test("unreleased near movie (within 30d) uses near cadence")
            .config(timeout = Duration.parse("10s")) {
                val record = ProviderRecord.Movie(
                    remoteId = RemoteId.parseOrThrow("wire:movie:1"),
                    title = "x",
                    releaseDate = now + 10.days,
                )
                cadence.computeNextRefreshAt(record, now) shouldBe (now + 1.days)
            }

        test("unreleased imminent movie (within 24h) uses imminent cadence")
            .config(timeout = Duration.parse("10s")) {
                val record = ProviderRecord.Movie(
                    remoteId = RemoteId.parseOrThrow("wire:movie:1"),
                    title = "x",
                    releaseDate = now + 6.hours,
                )
                cadence.computeNextRefreshAt(record, now) shouldBe (now + 1.hours)
            }

        test("just-released movie (within 7d after release) uses imminent cadence")
            .config(timeout = Duration.parse("10s")) {
                val record = ProviderRecord.Movie(
                    remoteId = RemoteId.parseOrThrow("wire:movie:1"),
                    title = "x",
                    releaseDate = now - 3.days,
                )
                cadence.computeNextRefreshAt(record, now) shouldBe (now + 1.hours)
            }

        test("recently-released movie (within 90d) uses recent cadence")
            .config(timeout = Duration.parse("10s")) {
                val record = ProviderRecord.Movie(
                    remoteId = RemoteId.parseOrThrow("wire:movie:1"),
                    title = "x",
                    releaseDate = now - 30.days,
                )
                cadence.computeNextRefreshAt(record, now) shouldBe (now + 7.days)
            }

        test("old movie (>90d) uses old cadence")
            .config(timeout = Duration.parse("10s")) {
                val record = ProviderRecord.Movie(
                    remoteId = RemoteId.parseOrThrow("wire:movie:1"),
                    title = "x",
                    releaseDate = now - 365.days,
                )
                cadence.computeNextRefreshAt(record, now) shouldBe (now + 90.days)
            }

        test("a show is refreshed daily while an episode that somebody waits for has no date or title") {
            fun episode(
                number: Int,
                airsAt: Instant?,
                title: String? = "The Trial",
                isAwaited: Boolean = true,
                season: Int = 1,
            ) = AwaitedEpisode(season, number, title, airsAt, isAwaited)

            fun find(vararg episodes: AwaitedEpisode) = findAwaitedEpisodeInterval(episodes.toList(), now)
            val before = episode(1, now - 3.days, isAwaited = false)
            find(before, episode(2, null)) shouldBe 1.days
            find(episode(2, null), before) shouldBe 1.days
            find(before, episode(2, now + 4.days, title = "Episode 2")) shouldBe 1.days
            find(before, episode(2, now + 4.days, title = null)) shouldBe 1.days
            find(before, episode(1, null, season = 2)) shouldBe 1.days
            // Everything is known, or nobody waits for it.
            find(before, episode(2, now + 4.days)) shouldBe null
            find(before, episode(2, null, isAwaited = false)) shouldBe null
            // Not anymore, and not yet.
            find(episode(1, now - 15.days), episode(2, null)) shouldBe null
            find(episode(1, now + 1.days), episode(2, null)) shouldBe null
            find(episode(1, null), episode(2, null)) shouldBe null
            find(episode(1, now - 3.days, season = 0), episode(2, null, season = 0)) shouldBe null
        }

        test("movie with no release date falls back to ~30d default")
            .config(timeout = Duration.parse("10s")) {
                val record = ProviderRecord.Movie(
                    remoteId = RemoteId.parseOrThrow("wire:movie:1"),
                    title = "x",
                )
                // Default fallback is 30 days; tolerate +-second drift.
                val expected = (now + 30.days).toEpochMilliseconds()
                cadence
                    .computeNextRefreshAt(record, now)
                    .toEpochMilliseconds()
                    .shouldBeBetween(expected - 1000, expected + 1000)
            }

        test("field-level entrypoint matches show-with-nextAir behaviour")
            .config(timeout = Duration.parse("10s")) {
                val nextAir = now + 5.days
                val result = cadence.computeNextRefreshAt(
                    kind = MediaKind.TV,
                    mediaType = MediaType.TV_SHOW,
                    status = "Returning Series",
                    firstAirDate = null,
                    lastAirDate = null,
                    nextAirDate = nextAir,
                    releaseDate = null,
                    now = now,
                )
                result shouldBe (nextAir - 24.hours)
            }
    })
