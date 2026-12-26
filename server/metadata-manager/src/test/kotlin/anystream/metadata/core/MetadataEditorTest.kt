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
import anystream.db.AudiobookFileDao
import anystream.db.AudiobookTags
import anystream.db.MetadataDao
import anystream.db.TestLibrary
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderRecord
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.RemoteId
import anystream.models.api.EditedField
import anystream.models.api.MediaField
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.time.Instant

private const val MOVIE = "wire:movie:77"
private const val SHOW = "wire:tv:1"

class MetadataEditorTest :
    FunSpec({
        val db by bindTestDatabase()
        val metadataDao by bindForTest({ MetadataDao(db) })
        val writer by bindForTest({ MetadataWriter(db, RefreshCadence(DatabaseSettingsLookup(db))) })
        val editor by bindForTest({ MetadataEditor(db, writer) })

        fun movie(name: String = "one") =
            ProviderRecord.Movie(
                remoteId = RemoteId.parseOrThrow(MOVIE),
                title = "title $name",
                originalTitle = "original $name",
                tagline = "tagline $name",
                overview = "overview $name",
                releaseDate = Instant.parse(if (name == "one") "2001-01-01T00:00:00Z" else "2002-02-02T00:00:00Z"),
                certification = if (name == "one") "12" else "16",
                certificationCountry = "DE",
            )

        fun show(name: String = "one") =
            ProviderRecord.TvShow(
                remoteId = RemoteId.parseOrThrow(SHOW),
                title = "show $name",
                originalTitle = "original $name",
                seasons = listOf(
                    ProviderRecord.TvSeason(
                        remoteId = RemoteId.parseOrThrow("$SHOW-1"),
                        showRemoteId = RemoteId.parseOrThrow(SHOW),
                        seasonNumber = 1,
                        title = "season $name",
                        episodes = listOf(
                            ProviderRecord.TvEpisode(
                                remoteId = RemoteId.parseOrThrow("$SHOW-1-1"),
                                showRemoteId = RemoteId.parseOrThrow(SHOW),
                                seasonNumber = 1,
                                episodeNumber = 1,
                                title = "episode $name",
                                overview = "overview $name",
                            ),
                        ),
                    ),
                ),
            )

        suspend fun write(record: ProviderRecord) {
            writer.write(record, ProviderId("wire")).shouldBeInstanceOf<WorkerOutcome.Success<*>>()
        }

        suspend fun find(remoteId: String): Metadata = metadataDao.findByRemoteId(remoteId).shouldNotBeNull()

        suspend fun edit(
            remoteId: String,
            vararg changes: Pair<MediaField, String?>,
        ) = editor.edit(find(remoteId), changes.toMap())

        suspend fun fields(remoteId: String) = editor.find(find(remoteId).id).shouldNotBeNull().fields

        val entered = mapOf(
            MediaField.TITLE to "my title",
            MediaField.SORT_TITLE to "sorted",
            MediaField.ORIGINAL_TITLE to "my original",
            MediaField.TAGLINE to "my tagline",
            MediaField.OVERVIEW to "my\noverview",
            MediaField.RELEASE_DATE to "1999-12-31",
            MediaField.CONTENT_RATING to "R",
        )

        test("refreshing keeps locked fields, and unlocking restores what the provider says by then") {
            write(movie("one"))
            val before = find(MOVIE)
            before.minAge shouldBe 12
            edit(MOVIE, *entered.toList().toTypedArray()) shouldBe EditResult.Changed
            repeat(2) {
                fields(MOVIE).mapValues { it.value.value } shouldBe entered
                find(MOVIE).minAge shouldBe 17
                write(movie("two"))
            }

            fields(MOVIE).mapValues { it.value.original } shouldBe mapOf(
                MediaField.TITLE to "title two",
                MediaField.SORT_TITLE to null,
                MediaField.ORIGINAL_TITLE to "original two",
                MediaField.TAGLINE to "tagline two",
                MediaField.OVERVIEW to "overview two",
                MediaField.RELEASE_DATE to "2002-02-02",
                MediaField.CONTENT_RATING to "16",
            )
            edit(MOVIE, *MediaField.of(MediaType.MOVIE).map { it to null }.toTypedArray())
            val restored = find(MOVIE)
            write(movie("two"))
            val refreshed = find(MOVIE)
            restored.copy(
                updatedAt = refreshed.updatedAt,
                metadataRevision = refreshed.metadataRevision,
                lastRefreshedAt = refreshed.lastRefreshedAt,
                nextRefreshAt = refreshed.nextRefreshAt,
            ) shouldBe refreshed
            refreshed.minAge shouldBe 16
            fields(MOVIE).values.none { it.isLocked } shouldBe true
            write(movie("one"))
            find(MOVIE).title shouldBe "title one"
        }

        test("only the fields that were edited are locked") {
            write(movie("one"))
            edit(MOVIE, MediaField.TAGLINE to "")
            write(movie("two"))
            fields(MOVIE).run {
                getValue(MediaField.TAGLINE) shouldBe EditedField(value = null, isLocked = true, original = "tagline two")
                getValue(MediaField.TITLE) shouldBe EditedField("title two")
                getValue(MediaField.RELEASE_DATE) shouldBe EditedField("2002-02-02")
            }
        }

        test("editing a field again keeps the value of the provider") {
            write(movie("one"))
            edit(MOVIE, MediaField.TITLE to "first")
            edit(MOVIE, MediaField.TITLE to " second\n title ")
            fields(MOVIE).getValue(MediaField.TITLE) shouldBe EditedField("second title", isLocked = true, original = "title one")
        }

        test("a rating that is locked without a change keeps its country") {
            write(movie("one"))
            edit(MOVIE, MediaField.CONTENT_RATING to "12")
            find(MOVIE).run {
                contentRatingCountry shouldBe "DE"
                minAge shouldBe 12
            }
        }

        test("shows, seasons and episodes keep their fields") {
            write(show("one"))
            val ids = listOf(SHOW, "$SHOW-1", "$SHOW-1-1")
            ids.forEach { edit(it, MediaField.TITLE to "my title", MediaField.OVERVIEW to "my overview") }
            edit(SHOW, MediaField.ORIGINAL_TITLE to "my original", MediaField.TAGLINE to "my tagline")
            write(show("two"))
            ids.forEach { id -> withClue(id) { find(id).run { title to overview } shouldBe ("my title" to "my overview") } }
            find(SHOW).run { originalTitle to tagline } shouldBe ("my original" to "my tagline")
            ids.forEach { edit(it, MediaField.TITLE to null, MediaField.OVERVIEW to null) }
            ids.map { find(it).title } shouldBe listOf("show two", "season two", "episode two")
            find("$SHOW-1-1").overview shouldBe "overview two"
        }

        test("values that can't be used change nothing") {
            write(movie("one"))
            write(show("one"))
            listOf(
                MediaField.TITLE to " ",
                MediaField.TITLE to "a".repeat(301),
                MediaField.RELEASE_DATE to "soon",
                MediaField.RELEASE_DATE to "2001-02-30",
                MediaField.CONTENT_RATING to "a".repeat(21),
            ).forEach { (field, text) ->
                edit(MOVIE, MediaField.OVERVIEW to "changed", field to text) shouldBe EditResult.Invalid(field)
            }
            edit("$SHOW-1", MediaField.TAGLINE to "a") shouldBe EditResult.Invalid(MediaField.TAGLINE)
            fields(MOVIE).values.none { it.isLocked } shouldBe true
        }

        test("a title that is gone can't be edited") {
            write(movie("one"))
            val title = find(MOVIE)
            metadataDao.deleteById(title.id)
            editor.edit(title, mapOf(MediaField.TITLE to "a")) shouldBe EditResult.NotFound
        }

        test("edits during a refresh aren't lost") {
            repeat(25) { round ->
                write(show("one"))
                val ids = listOf(SHOW, "$SHOW-1", "$SHOW-1-1")
                coroutineScope {
                    val refresh = async(Dispatchers.Default) { repeat(3) { write(show("two")) } }
                    ids.map { id -> async(Dispatchers.Default) { edit(id, MediaField.TITLE to "mine $round") } }.awaitAll()
                    refresh.await()
                }
                ids.map { find(it).title }.distinct() shouldBe listOf("mine $round")
                ids.map { fields(it).getValue(MediaField.TITLE).original } shouldBe listOf("show two", "season two", "episode two")
                ids.forEach { edit(it, MediaField.TITLE to null) }
            }
        }

        test("files are still recognized by the name that the provider has") {
            write(movie("one"))
            edit(MOVIE, MediaField.TITLE to "mine", MediaField.RELEASE_DATE to "1980-01-01")
            metadataDao.findAsProvided(find(MOVIE)).run {
                title shouldBe "title one"
                firstAvailableAt shouldBe Instant.parse("2001-01-01T00:00:00Z")
            }
        }

        test("books keep what a user has entered when their files are read again") {
            val library = TestLibrary(db)
            val files = AudiobookFileDao(db)
            val tags = AudiobookTags("Title", listOf("Ann Writer"), listOf("Bob Voice"), "Series", "1", 1999, genres = listOf("Fantasy"))
            val id = library.addAudiobook("book", tags = tags)

            suspend fun fields() = editor.find(id).shouldNotBeNull().fields

            suspend fun edit(vararg changes: Pair<MediaField, String?>) =
                editor.edit(metadataDao.find(id).shouldNotBeNull(), changes.toMap())
            fields().getValue(MediaField.NARRATORS) shouldBe EditedField("Bob Voice")
            fields().getValue(MediaField.YEAR) shouldBe EditedField("1999")

            val entered = mapOf(
                MediaField.TITLE to "My title",
                MediaField.AUTHORS to "Ann Writer, Cid Other",
                MediaField.NARRATORS to "",
                MediaField.SERIES to "Other series",
                MediaField.SERIES_NUMBER to "2.5",
                MediaField.YEAR to "2001",
                MediaField.PUBLISHER to "Publisher",
                MediaField.LANGUAGE to "German",
                MediaField.GENRES to "Crime, Fantasy",
            )
            edit(*entered.toList().toTypedArray()) shouldBe EditResult.Changed
            files.update(id, files.findByBook(id).map { it.copy(tags = it.tags.copy(title = "New title", year = 1998)) })
            val stored = fields()
            entered.forEach { (field, text) -> withClue(field) { stored.getValue(field).value.orEmpty() shouldBe text } }
            stored.getValue(MediaField.TITLE).original shouldBe "New title"
            stored.getValue(MediaField.ISBN).isLocked shouldBe false

            edit(*entered.keys.map { it to null }.toTypedArray())
            fields().run {
                getValue(MediaField.TITLE) shouldBe EditedField("New title")
                getValue(MediaField.YEAR) shouldBe EditedField("1998")
                getValue(MediaField.AUTHORS) shouldBe EditedField("Ann Writer")
                getValue(MediaField.GENRES) shouldBe EditedField("Fantasy")
            }
            listOf(MediaField.YEAR to "99", MediaField.SERIES_NUMBER to "two", MediaField.LANGUAGE to "1080p").forEach { change ->
                edit(change) shouldBe EditResult.Invalid(change.first)
            }
        }
    })
