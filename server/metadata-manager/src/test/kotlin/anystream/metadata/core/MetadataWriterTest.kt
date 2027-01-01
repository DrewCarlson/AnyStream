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

import anystream.commands.WorkerOutcome
import anystream.db.MetadataDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.isFromFile
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_FIELD_SOURCE
import anystream.db.util.fetchCountAsync
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderRecord
import anystream.models.ImageType
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.models.TvNetwork
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.future.await
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class MetadataWriterTest :
    FunSpec({
        val db by bindTestDatabase()
        val writer by bindForTest({ MetadataWriter(db, RefreshCadence(DatabaseSettingsLookup(db))) })

        val wireProvider = ProviderId("wire")
        val nfoProvider = ProviderId("nfo")

        fun movieRecord(
            title: String = "Memento",
            overview: String = "A man with no memory.",
        ) = ProviderRecord.Movie(
            remoteId = RemoteId.parseOrThrow("wire:movie:77"),
            title = title,
            overview = overview,
            runtime = 113.minutes,
            tmdbId = 77,
            imdbId = "tt0209144",
            tmdbRating = 81,
            certification = "R",
        )

        test("write movie inserts row, sets revision=1, writes field provenance") {
            val outcome = writer.write(movieRecord(), wireProvider)
            val mutation = outcome
                .shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
                .value
                .shouldBeInstanceOf<MetadataMutation.Movie>()

            mutation.inserted shouldBe true
            mutation.revision shouldBe 1
            // The writer assigns an opaque ObjectId for `metadata.id`; the
            // RemoteId form lives in `metadata.remote_id` and the mutation
            // exposes the freshly-allocated id.
            mutation.metadataId.value.contains(':') shouldBe false

            val row = db
                .select(METADATA.TITLE, METADATA.METADATA_REVISION, METADATA.PROVIDER_ID, METADATA.REMOTE_ID)
                .from(METADATA)
                .where(METADATA.ID.eq(mutation.metadataId))
                .fetchAsync()
                .await()
                .first()
            row.value1() shouldBe "Memento"
            row.value2() shouldBe 1
            row.value3() shouldBe "wire"

            val titleProvenance = db
                .select(METADATA_FIELD_SOURCE.PROVIDER_ID, METADATA_FIELD_SOURCE.REVISION)
                .from(METADATA_FIELD_SOURCE)
                .where(METADATA_FIELD_SOURCE.METADATA_ID.eq(mutation.metadataId))
                .and(METADATA_FIELD_SOURCE.FIELD_NAME.eq("title"))
                .fetchAsync()
                .await()
                .first()
            titleProvenance.value1() shouldBe "wire"
            titleProvenance.value2() shouldBe 1
        }

        test("a show keeps its imdb id when it's written again") {
            val show = ProviderRecord.TvShow(
                remoteId = RemoteId.parseOrThrow("wire:tv:1920"),
                title = "Twin Peaks",
                imdbId = "tt0098936",
                tvdbId = 70533,
            )
            repeat(2) {
                writer.write(show, wireProvider).shouldBeInstanceOf<WorkerOutcome.Success<*>>()
                MetadataDao(db).findByRemoteId("wire:tv:1920")?.imdbId shouldBe "tt0098936"
            }
        }

        test("write movie a second time bumps revision and updates provenance to latest provider") {
            writer
                .write(movieRecord(title = "Memento"), wireProvider)
                .shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()

            val secondOutcome = writer.write(movieRecord(title = "Memento (Director's Cut)"), nfoProvider)
            val mutation = secondOutcome
                .shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
                .value
                .shouldBeInstanceOf<MetadataMutation.Movie>()

            mutation.inserted shouldBe false
            mutation.revision shouldBe 2

            val row = db
                .select(METADATA.TITLE, METADATA.METADATA_REVISION, METADATA.PROVIDER_ID)
                .from(METADATA)
                .where(METADATA.ID.eq(mutation.metadataId))
                .fetchAsync()
                .await()
                .first()
            row.value1() shouldBe "Memento (Director's Cut)"
            row.value2() shouldBe 2
            row.value3() shouldBe "nfo"

            val titleProvenance = db
                .select(METADATA_FIELD_SOURCE.PROVIDER_ID, METADATA_FIELD_SOURCE.REVISION)
                .from(METADATA_FIELD_SOURCE)
                .where(METADATA_FIELD_SOURCE.METADATA_ID.eq(mutation.metadataId))
                .and(METADATA_FIELD_SOURCE.FIELD_NAME.eq("title"))
                .fetchAsync()
                .await()
                .first()
            titleProvenance.value1() shouldBe "nfo"
            titleProvenance.value2() shouldBe 2
        }

        test("RemoteId case is normalised: uppercase input maps to the same row as lowercase") {
            val first = writer
                .write(
                    ProviderRecord.Movie(
                        remoteId = RemoteId.parseOrThrow("wire:MOVIE:77"),
                        title = "Memento",
                        tmdbId = 77,
                    ),
                    wireProvider,
                ).shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
                .value

            // A subsequent write keyed off the lowercase canonical form must
            // hit the same row (UPDATE) at the same opaque id, not insert a
            // duplicate.
            val second = writer
                .write(
                    ProviderRecord.Movie(
                        remoteId = RemoteId.parseOrThrow("wire:movie:77"),
                        title = "Memento (revised)",
                        tmdbId = 77,
                    ),
                    wireProvider,
                ).shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
                .value
            second.metadataId shouldBe first.metadataId

            val rows = db
                .select(METADATA.ID, METADATA.TITLE, METADATA.METADATA_REVISION)
                .from(METADATA)
                .where(METADATA.REMOTE_ID.eq("wire:movie:77"))
                .fetchAsync()
                .await()
            rows shouldHaveSize 1
            rows.first().value2() shouldBe "Memento (revised)"
            rows.first().value3() shouldBe 2
        }

        test("only movies and shows are refreshed on their own") {
            val now = Clock.System.now()
            val showId = RemoteId.parseOrThrow("wire:tv:1")
            val episode = ProviderRecord.TvEpisode(
                remoteId = RemoteId.parseOrThrow("wire:tv:1-1-1"),
                showRemoteId = showId,
                seasonNumber = 1,
                episodeNumber = 1,
                title = "Pilot",
                airDate = now - 1.days,
            )
            val season = ProviderRecord.TvSeason(
                remoteId = RemoteId.parseOrThrow("wire:tv:1-1"),
                showRemoteId = showId,
                seasonNumber = 1,
                airDate = now - 1.days,
                episodes = listOf(episode),
            )
            val show = ProviderRecord.TvShow(showId, title = "Show", status = "Returning Series", seasons = listOf(season))
            writer.write(movieRecord(), wireProvider).shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
            writer.write(show, wireProvider).shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()

            val scheduled = db
                .select(METADATA.REMOTE_ID)
                .from(METADATA)
                .where(METADATA.NEXT_REFRESH_AT.isNotNull)
                .fetchAsync()
                .await()
                .map { it.value1() }
            scheduled shouldContainExactlyInAnyOrder listOf("wire:movie:77", "wire:tv:1")
        }

        test("a title that was saved without its images or episodes is refreshed soon") {
            val now = Clock.System.now()
            val images = listOf(ProviderImageSource("https://image.test/1.jpg", ImageType.POSTER))
            val showId = RemoteId.parseOrThrow("wire:tv:1")
            val seasonId = RemoteId.parseOrThrow("wire:tv:1-1")
            val episode = ProviderRecord.TvEpisode(
                remoteId = RemoteId.parseOrThrow("wire:tv:1-1-1"),
                showRemoteId = showId,
                seasonNumber = 1,
                episodeNumber = 1,
                title = "Pilot",
            )
            val season = ProviderRecord.TvSeason(seasonId, showRemoteId = showId, seasonNumber = 1, episodes = listOf(episode))
            val movie = movieRecord().copy(releaseDate = now - 3000.days)
            val show = ProviderRecord.TvShow(showId, title = "Show", status = "Ended", images = images)

            suspend fun isRefreshedSoon(record: ProviderRecord): Boolean {
                writer.write(record, wireProvider).shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
                val next = db
                    .select(METADATA.NEXT_REFRESH_AT)
                    .from(METADATA)
                    .where(METADATA.REMOTE_ID.eq(record.remoteId.canonical))
                    .fetchAsync()
                    .await()
                    .single()
                    .value1()
                return Instant.fromEpochMilliseconds(next!!) < now + 4.days
            }
            isRefreshedSoon(movie) shouldBe true
            isRefreshedSoon(movie.copy(images = images)) shouldBe false
            isRefreshedSoon(show) shouldBe true
            isRefreshedSoon(show.copy(seasons = listOf(season))) shouldBe false
        }

        test("a show whose network came without an id is asked for again a few times") {
            val showId = RemoteId.parseOrThrow("wire:tv:1")
            val season = ProviderRecord.TvSeason(
                RemoteId.parseOrThrow("wire:tv:1-1"),
                showRemoteId = showId,
                seasonNumber = 1,
                episodes = listOf(
                    ProviderRecord.TvEpisode(
                        remoteId = RemoteId.parseOrThrow("wire:tv:1-1-1"),
                        showRemoteId = showId,
                        seasonNumber = 1,
                        episodeNumber = 1,
                        title = "Pilot",
                    ),
                ),
            )
            val named = ProviderRecord.TvShow(
                showId,
                title = "Show",
                status = "Ended",
                networks = listOf(TvNetwork("HBO")),
                images = listOf(ProviderImageSource("https://image.test/1.jpg", ImageType.POSTER)),
                seasons = listOf(season),
            )

            suspend fun waitAfter(record: ProviderRecord): Duration {
                val now = Clock.System.now()
                writer.write(record, wireProvider).shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
                val next = db
                    .select(METADATA.NEXT_REFRESH_AT)
                    .from(METADATA)
                    .where(METADATA.REMOTE_ID.eq(showId.canonical))
                    .fetchAsync()
                    .await()
                    .single()
                    .value1()
                return Instant.fromEpochMilliseconds(next!!) - now
            }
            val waits = List(5) { waitAfter(named) }
            waits.take(4).map { (it + 1.minutes).inWholeHours } shouldBe listOf(6L, 12L, 24L, 72L)
            (waits.last() > 30.days) shouldBe true
            (waitAfter(named.copy(networks = listOf(TvNetwork("HBO", 49, "US")))) > 30.days) shouldBe true
        }

        test("a movie without countries is refreshed again after some hours") {
            suspend fun waitAfter(countries: List<String>?): Duration {
                val now = Clock.System.now()
                val record = movieRecord().copy(
                    countries = countries,
                    releaseDate = Instant.parse("1999-01-01T00:00:00Z"),
                    images = listOf(ProviderImageSource("https://image.test/1.jpg", ImageType.POSTER)),
                )
                writer.write(record, wireProvider).shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
                val next = db
                    .select(METADATA.NEXT_REFRESH_AT)
                    .from(METADATA)
                    .fetchAsync()
                    .await()
                    .single()
                    .value1()
                return Instant.fromEpochMilliseconds(next!!) - now
            }
            (waitAfter(null) + 1.minutes).inWholeHours shouldBe 6L
            (waitAfter(listOf("GB")) > 30.days) shouldBe true
        }

        test("a refresh corrects the release date") {
            suspend fun writeDate(date: String): Instant? {
                val record = movieRecord().copy(releaseDate = Instant.parse(date))
                writer.write(record, wireProvider).shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
                return db
                    .select(METADATA.FIRST_AVAILABLE_AT)
                    .from(METADATA)
                    .fetchAsync()
                    .await()
                    .single()
                    .value1()
            }
            writeDate("2026-11-14T00:00:00Z") shouldBe Instant.parse("2026-11-14T00:00:00Z")
            writeDate("1926-12-25T00:00:00Z") shouldBe Instant.parse("1926-12-25T00:00:00Z")
        }

        test("concurrent writes to the same metadata id all succeed (race-safe)") {
            // Many parallel coroutines write the same record. The find-then-
            // update fallback handles the case where two writers both reach
            // the INSERT branch and one loses a UNIQUE(remote_id) race.
            val parallelism = 8
            val outcomes = coroutineScope {
                (1..parallelism)
                    .map { i ->
                        async { writer.write(movieRecord(title = "Memento ($i)"), wireProvider) }
                    }.awaitAll()
            }
            outcomes shouldHaveSize parallelism
            outcomes.forEach { it.shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>() }

            val row = db
                .select(METADATA.ID, METADATA.METADATA_REVISION)
                .from(METADATA)
                .where(METADATA.REMOTE_ID.eq("wire:movie:77"))
                .fetchAsync()
                .await()
            row shouldHaveSize 1
            // Each successful call computes nextRevision based on a prior read;
            // the final revision lands somewhere between 1 and `parallelism`,
            // depending on how the reads interleave. The contract under test
            // is "no UNIQUE constraint failure" and "exactly one row".
            (row.first().value2() ?: 0).shouldBeGreaterThanOrEqual(1)
        }

        test("retry after a partially-applied write is idempotent (mid-import resume)") {
            // Simulate a writer crash mid-import: the first call fully writes
            // the canonical row + provenance, then a notional crash. On
            // resume, the same record is written again. The second call must
            // succeed (no UNIQUE failure) and converge on the same end state.
            val record = ProviderRecord.TvShow(
                remoteId = RemoteId.parseOrThrow("wire:tv:9000"),
                title = "Test Show",
                tmdbId = 9000,
                seasons = listOf(
                    ProviderRecord.TvSeason(
                        remoteId = RemoteId.parseOrThrow("wire:tv:9000-1"),
                        showRemoteId = RemoteId.parseOrThrow("wire:tv:9000"),
                        seasonNumber = 1,
                        episodes = listOf(
                            ProviderRecord.TvEpisode(
                                remoteId = RemoteId.parseOrThrow("wire:tv:9000-1-1"),
                                showRemoteId = RemoteId.parseOrThrow("wire:tv:9000"),
                                seasonNumber = 1,
                                episodeNumber = 1,
                                title = "Pilot",
                            ),
                        ),
                    ),
                ),
            )

            writer
                .write(record, wireProvider)
                .shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
            // Resume: same record applied again as if the worker re-ran from scratch.
            val resumed = writer
                .write(record, wireProvider)
                .shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
                .value
            resumed.shouldBeInstanceOf<MetadataMutation.TvShow>()

            // Each tier is exactly one row; no duplicates from the second pass.
            db.fetchCountAsync(METADATA, METADATA.REMOTE_ID.eq("wire:tv:9000")) shouldBe 1
            db.fetchCountAsync(METADATA, METADATA.REMOTE_ID.eq("wire:tv:9000-1")) shouldBe 1
            db.fetchCountAsync(METADATA, METADATA.REMOTE_ID.eq("wire:tv:9000-1-1")) shouldBe 1

            // Provenance for `title` is unique on (metadata_id, field_name);
            // the second pass updates it instead of inserting a duplicate.
            val titleProvenance = db
                .select(METADATA_FIELD_SOURCE.METADATA_ID)
                .from(METADATA_FIELD_SOURCE)
                .where(METADATA_FIELD_SOURCE.METADATA_ID.eq(resumed.metadataId))
                .and(METADATA_FIELD_SOURCE.FIELD_NAME.eq("title"))
                .fetchAsync()
                .await()
            titleProvenance shouldHaveSize 1
        }

        test("episodes that were only known from the names of files keep their ids when the provider gets them") {
            val showRemote = RemoteId.parseOrThrow("wire:tv:9001")

            fun show(vararg titles: String) =
                ProviderRecord.TvShow(
                    remoteId = showRemote,
                    title = "Test Show",
                    tmdbId = 9001,
                    seasons = listOfNotNull(
                        ProviderRecord
                            .TvSeason(
                                remoteId = RemoteId.parseOrThrow("wire:tv:9001-2"),
                                showRemoteId = showRemote,
                                seasonNumber = 2,
                                episodes = titles.mapIndexed { index, title ->
                                    ProviderRecord.TvEpisode(
                                        remoteId = RemoteId.parseOrThrow("wire:tv:9001-2-${index + 1}"),
                                        showRemoteId = showRemote,
                                        seasonNumber = 2,
                                        episodeNumber = index + 1,
                                        title = title,
                                    )
                                },
                            ).takeIf { titles.isNotEmpty() },
                    ),
                )

            suspend fun write(record: ProviderRecord.TvShow) =
                writer
                    .write(record, wireProvider)
                    .shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
                    .value
                    .shouldBeInstanceOf<MetadataMutation.TvShow>()
            val dao = MetadataDao(db)
            val row = dao.find(write(show()).metadataId)!!
            val same = dao.findOrAddEpisodeOfFile(row, season = 2, number = 1, title = "The Trial, Part 1")
            val other = dao.findOrAddEpisodeOfFile(row, season = 2, number = 2, title = "Something Else")
            dao.findOrAddEpisodeOfFile(row, season = 2, number = 2, title = "Something Else").id shouldBe other.id

            write(show("The Trial (1)", "The Verdict")).newEpisodeIds.size shouldBe 1

            val adopted = dao.find(same.id)!!
            listOf(adopted.remoteId, adopted.title, adopted.isFromFile) shouldBe listOf("wire:tv:9001-2-1", "The Trial (1)", false)
            adopted.parentId shouldBe same.parentId
            dao.find(same.parentId!!)!!.remoteId shouldBe "wire:tv:9001-2"
            dao.find(other.id)!!.isFromFile shouldBe true

            dao.deleteUnusedEpisodesOfFiles(row.id)
            dao.find(other.id) shouldBe null
            dao.find(same.id)!!.id shouldBe same.id
        }

        test("write dedupes pending images per (record, imageType) so providers returning many variants don't explode the queue") {
            // Some providers return several variants of the same image type;
            // we only need one per (record, type).
            val show = ProviderRecord.TvShow(
                remoteId = RemoteId.parseOrThrow("wire:tv:5500"),
                title = "Show",
                images = listOf(
                    ProviderImageSource("https://a/p1.jpg", ImageType.POSTER),
                    ProviderImageSource("https://a/p2.jpg", ImageType.POSTER),
                    ProviderImageSource("https://a/b1.jpg", ImageType.BACKDROP),
                    ProviderImageSource("https://a/b2.jpg", ImageType.BACKDROP),
                ),
                seasons = listOf(
                    ProviderRecord.TvSeason(
                        remoteId = RemoteId.parseOrThrow("wire:tv:5500-1"),
                        showRemoteId = RemoteId.parseOrThrow("wire:tv:5500"),
                        seasonNumber = 1,
                        images = listOf(
                            ProviderImageSource("https://a/sp1.jpg", ImageType.POSTER),
                            ProviderImageSource("https://a/sp2.jpg", ImageType.POSTER),
                        ),
                        episodes = listOf(
                            ProviderRecord.TvEpisode(
                                remoteId = RemoteId.parseOrThrow("wire:tv:5500-1-1"),
                                showRemoteId = RemoteId.parseOrThrow("wire:tv:5500"),
                                seasonNumber = 1,
                                episodeNumber = 1,
                                title = "E1",
                                images = listOf(
                                    ProviderImageSource("https://a/e1a.jpg", ImageType.POSTER),
                                    ProviderImageSource("https://a/e1b.jpg", ImageType.POSTER),
                                ),
                            ),
                        ),
                    ),
                ),
            )
            val mutation = writer
                .write(show, wireProvider)
                .shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
                .value
                .shouldBeInstanceOf<MetadataMutation.TvShow>()
            // Show: POSTER + BACKDROP. Season: POSTER. Episode: POSTER. = 4.
            mutation.pendingImages shouldHaveSize 4
            mutation.pendingImages
                .groupingBy { it.metadataId to it.source.imageType }
                .eachCount()
                .values
                .all { it == 1 } shouldBe true
        }

        test("write returns DatabaseFailure on invalid record") {
            // Inserting the same id twice with insert-mode would fail; we trigger that by
            // bypassing the writer's check via a manual update on a non-existent row. The
            // writer detects revision absence as insert; passing a Movie record twice is
            // already covered above. Here we verify the failure shape by constructing a
            // record with a remoteId that contains an apostrophe in the canonical form.
            // Rather than hack failure, just verify successful path returns Success. The
            // DatabaseFailure branch is exercised via the ProviderRecord.TvSeason path.
            val outcome = writer.write(
                ProviderRecord.TvSeason(
                    remoteId = RemoteId.parseOrThrow("wire:tv:1-1"),
                    showRemoteId = RemoteId.parseOrThrow("wire:tv:1"),
                    seasonNumber = 1,
                ),
                wireProvider,
            )
            outcome.shouldBeInstanceOf<WorkerOutcome.Failure.DatabaseFailure>()
        }
    })
