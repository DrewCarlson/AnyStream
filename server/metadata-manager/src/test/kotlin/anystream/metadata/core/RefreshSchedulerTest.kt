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

import anystream.commands.CommandAcceptance
import anystream.commands.JobId
import anystream.commands.LibraryCommand
import anystream.commands.RejectionReason
import anystream.db.LOOK_UP_BOOKS_SETTING
import anystream.db.LOOK_UP_MUSIC_SETTING
import anystream.db.LibraryDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.JOB
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.REQUESTED_LOOKUP
import anystream.db.tables.references.SETTING
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.future.await
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

class RefreshSchedulerTest :
    FunSpec({

        val db by bindTestDatabase()

        suspend fun seedMetadata(
            id: String,
            type: MediaType,
            nextRefreshAt: Long?,
            rootId: String? = null,
        ) {
            val now = Clock.System.now()
            db
                .insertInto(METADATA)
                .set(METADATA.ID, MetadataId(id))
                .set(METADATA.ROOT_ID, rootId?.let(::MetadataId))
                .set(METADATA.TITLE, "Title $id")
                .set(METADATA.OVERVIEW, "")
                .set(METADATA.CREATED_AT, now)
                .set(METADATA.UPDATED_AT, now)
                .set(
                    METADATA.MEDIA_KIND,
                    when (type) {
                        MediaType.MOVIE -> MediaKind.MOVIE
                        MediaType.BOOK -> MediaKind.BOOK
                        MediaType.AUDIOBOOK -> MediaKind.AUDIOBOOK
                        MediaType.MUSIC_ARTIST, MediaType.MUSIC_ALBUM, MediaType.MUSIC_TRACK -> MediaKind.MUSIC
                        else -> MediaKind.TV
                    },
                ).set(METADATA.MEDIA_TYPE, type)
                .set(METADATA.METADATA_REVISION, 1)
                .set(METADATA.NEXT_REFRESH_AT, nextRefreshAt)
                .executeAsync()
                .await()
        }

        class RecordingSink : RefreshCommandSink {
            val commands = mutableListOf<LibraryCommand>()

            override suspend fun submit(command: LibraryCommand): CommandAcceptance {
                commands += command
                return CommandAcceptance.Accepted(JobId(commands.size.toLong()))
            }
        }

        test("tick submits RefreshMetadata commands only for due rows")
            .config(timeout = Duration.parse("10s")) {
                val now = 10_000L
                seedMetadata("wire:movie:due-1", MediaType.MOVIE, nextRefreshAt = 5_000L)
                seedMetadata("wire:movie:due-equal", MediaType.MOVIE, nextRefreshAt = 10_000L)
                seedMetadata("wire:movie:future", MediaType.MOVIE, nextRefreshAt = 20_000L)
                seedMetadata("wire:movie:nullclock", MediaType.MOVIE, nextRefreshAt = null)
                seedMetadata("wire:tv:show-due", MediaType.TV_SHOW, nextRefreshAt = 1L)

                val sink = RecordingSink()
                val scheduler = RefreshScheduler(db, sink)

                val dispatched = scheduler.tick(nowEpochMillis = now)
                dispatched shouldBe 3

                val targets = sink.commands.map {
                    it.shouldBeInstanceOf<LibraryCommand.RefreshMetadata>().target
                }
                targets shouldContainExactlyInAnyOrder listOf(
                    MetadataTarget.Movie(MetadataId("wire:movie:due-1")),
                    MetadataTarget.Movie(MetadataId("wire:movie:due-equal")),
                    MetadataTarget.Show(MetadataId("wire:tv:show-due")),
                )
            }

        test("a show is refreshed as a whole, and not again on the next tick")
            .config(timeout = Duration.parse("10s")) {
                seedMetadata("show", MediaType.TV_SHOW, nextRefreshAt = 5_000L)
                seedMetadata("later-show", MediaType.TV_SHOW, nextRefreshAt = 1.days.inWholeMilliseconds * 9)
                seedMetadata("later-episode", MediaType.TV_EPISODE, nextRefreshAt = 5_000L, rootId = "later-show")
                seedMetadata("season", MediaType.TV_SEASON, nextRefreshAt = 5_000L, rootId = "show")
                seedMetadata("episode-1", MediaType.TV_EPISODE, nextRefreshAt = 5_000L, rootId = "show")
                seedMetadata("episode-2", MediaType.TV_EPISODE, nextRefreshAt = 6_000L, rootId = "show")
                val sink = RecordingSink()
                val scheduler = RefreshScheduler(db, sink)

                scheduler.tick(nowEpochMillis = 10_000L) shouldBe 1
                scheduler.tick(nowEpochMillis = 70_000L) shouldBe 0
                sink.commands.map { it.shouldBeInstanceOf<LibraryCommand.RefreshMetadata>().target } shouldBe
                    listOf(MetadataTarget.Show(MetadataId("show")))

                // The refresh failed.
                scheduler.tick(nowEpochMillis = 10_000L + 1.days.inWholeMilliseconds) shouldBe 1
            }

        test("titles that are due the longest come first and a batch is limited")
            .config(timeout = Duration.parse("10s")) {
                seedMetadata("late", MediaType.MOVIE, nextRefreshAt = 3_000L)
                seedMetadata("later", MediaType.MOVIE, nextRefreshAt = 2_000L)
                seedMetadata("latest", MediaType.MOVIE, nextRefreshAt = 1_000L)
                val sink = RecordingSink()
                RefreshScheduler(db, sink).tick(nowEpochMillis = 10_000L, batchSize = 2) shouldBe 2
                sink.commands.map { it.shouldBeInstanceOf<LibraryCommand.RefreshMetadata>().target } shouldBe
                    listOf(MetadataTarget.Movie(MetadataId("latest")), MetadataTarget.Movie(MetadataId("later")))
            }

        suspend fun set(
            setting: String,
            isEnabled: Boolean,
        ) {
            db
                .update(SETTING)
                .set(SETTING.VALUE, "$isEnabled")
                .where(SETTING.KEY.eq(setting))
                .executeAsync()
                .await()
        }

        test("a few books are looked up in every minute, if that is turned on")
            .config(timeout = Duration.parse("10s")) {
                set(LOOK_UP_BOOKS_SETTING, isEnabled = true)
                repeat(7) { seedMetadata("book-$it", MediaType.BOOK, nextRefreshAt = null) }
                seedMetadata("audiobook", MediaType.AUDIOBOOK, nextRefreshAt = 5_000L)
                seedMetadata("later", MediaType.BOOK, nextRefreshAt = 20_000L)
                val sink = RecordingSink()
                val scheduler = RefreshScheduler(db, sink)

                scheduler.tick(nowEpochMillis = 10_000L) shouldBe 5
                scheduler.tick(nowEpochMillis = 10_000L) shouldBe 3
                sink.commands
                    .last()
                    .shouldBeInstanceOf<LibraryCommand.RefreshMetadata>()
                    .target shouldBe
                    MetadataTarget.Book(MetadataId("audiobook"))

                set(LOOK_UP_BOOKS_SETTING, isEnabled = false)
                scheduler.tick(nowEpochMillis = 30_000L) shouldBe 0
            }

        test("only a few lookups are in the queue at a time")
            .config(timeout = Duration.parse("10s")) {
                set(LOOK_UP_BOOKS_SETTING, isEnabled = true)
                repeat(9) { seedMetadata("book-$it", MediaType.BOOK, nextRefreshAt = null) }
                seedMetadata("movie", MediaType.MOVIE, nextRefreshAt = 5_000L)
                val library = LibraryDao(db).run {
                    insertDefaultLibraries()
                    fetchLibraries().first()
                }
                val directory = LibraryDao(db).insertDirectory(parentId = null, libraryId = library.id, path = "/books")

                suspend fun addJob(
                    target: String,
                    state: String,
                ) = db
                    .insertInto(JOB)
                    .set(JOB.STAGE, "REFRESH_METADATA")
                    .set(JOB.TARGET_KIND, "METADATA")
                    .set(JOB.TARGET_ID, target)
                    .set(JOB.TARGET_PATH, "/metadata/$target")
                    .set(JOB.LIBRARY_ID, library.id)
                    .set(JOB.DIRECTORY_ID, directory.id)
                    .set(JOB.STATE, state)
                    .set(JOB.NEXT_ATTEMPT_AT, 0L)
                    .set(JOB.CREATED_AT, 0L)
                    .set(JOB.UPDATED_AT, 0L)
                    .executeAsync()
                    .await()
                addJob("book-0", "RUNNING")
                addJob("book-1", "PENDING")
                addJob("book-2", "PENDING")
                addJob("book-3", "DONE")
                val scheduler = RefreshScheduler(db, RecordingSink())
                scheduler.tick(nowEpochMillis = 10_000L) shouldBe 3
                addJob("book-4", "PENDING")
                addJob("book-5", "PENDING")
                scheduler.tick(nowEpochMillis = 10_000L) shouldBe 0
            }

        test("a rejected refresh isn't counted")
            .config(timeout = Duration.parse("10s")) {
                seedMetadata("movie", MediaType.MOVIE, nextRefreshAt = 5_000L)
                val scheduler = RefreshScheduler(db) { CommandAcceptance.Rejected(RejectionReason.TargetNotFound) }
                scheduler.tick(nowEpochMillis = 10_000L) shouldBe 0
            }

        test("albums are looked up when all of their files were read, and their artists after them")
            .config(timeout = Duration.parse("10s")) {
                seedMetadata("artist", MediaType.MUSIC_ARTIST, nextRefreshAt = null)
                seedMetadata("album", MediaType.MUSIC_ALBUM, nextRefreshAt = null)
                seedMetadata("track", MediaType.MUSIC_TRACK, nextRefreshAt = null, rootId = "album")
                val sink = RecordingSink()
                val scheduler = RefreshScheduler(db, sink)
                val now = System.currentTimeMillis()
                val later = now + 1.hours.inWholeMilliseconds
                scheduler.tick(later) shouldBe 0

                set(LOOK_UP_MUSIC_SETTING, isEnabled = true)
                scheduler.tick(now) shouldBe 0
                repeat(2) { scheduler.tick(later) shouldBe 1 }
                scheduler.tick(later) shouldBe 0
                sink.commands.map {
                    it
                        .shouldBeInstanceOf<LibraryCommand.RefreshMetadata>()
                        .target.id.value
                } shouldBe
                    listOf("album", "artist")
            }

        test("what a user still waits for comes before everything else")
            .config(timeout = Duration.parse("10s")) {
                set(LOOK_UP_MUSIC_SETTING, isEnabled = true)
                repeat(6) { seedMetadata("album-$it", MediaType.MUSIC_ALBUM, nextRefreshAt = 0L) }
                seedMetadata("artist", MediaType.MUSIC_ARTIST, nextRefreshAt = 5_000L)
                db
                    .insertInto(REQUESTED_LOOKUP)
                    .set(REQUESTED_LOOKUP.METADATA_ID, MetadataId("artist"))
                    .executeAsync()
                    .await()
                val sink = RecordingSink()
                RefreshScheduler(db, sink).tick(nowEpochMillis = 10_000L) shouldBe 1
                sink.commands
                    .single()
                    .shouldBeInstanceOf<LibraryCommand.RefreshMetadata>()
                    .target.id.value shouldBe "artist"
            }

        test("what a user still waits for is looked up when others aren't")
            .config(timeout = Duration.parse("10s")) {
                for ((id, type) in listOf("album" to MediaType.MUSIC_ALBUM, "book" to MediaType.BOOK)) {
                    seedMetadata(id, type, nextRefreshAt = 5_000L)
                    seedMetadata("other-$id", type, nextRefreshAt = 5_000L)
                    db
                        .insertInto(REQUESTED_LOOKUP)
                        .set(REQUESTED_LOOKUP.METADATA_ID, MetadataId(id))
                        .executeAsync()
                        .await()
                }
                val sink = RecordingSink()
                RefreshScheduler(db, sink).tick(nowEpochMillis = 10_000L) shouldBe 2
                sink.commands.map {
                    it
                        .shouldBeInstanceOf<LibraryCommand.RefreshMetadata>()
                        .target.id.value
                } shouldContainExactlyInAnyOrder
                    listOf("album", "book")
            }

        test("tick is a no-op when nothing is due")
            .config(timeout = Duration.parse("10s")) {
                seedMetadata("wire:movie:future", MediaType.MOVIE, nextRefreshAt = 9_999_999L)
                val sink = RecordingSink()
                val scheduler = RefreshScheduler(db, sink)
                scheduler.tick(nowEpochMillis = 1L) shouldBe 0
                sink.commands shouldHaveSize 0
            }
    })
