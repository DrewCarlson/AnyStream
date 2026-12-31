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
import anystream.db.SettingsDao
import anystream.db.TagsDao
import anystream.db.TitleCastDao
import anystream.db.TitleSearchDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.TITLE_CAST_REQUEST
import anystream.metadata.core.api.MetadataProvider
import anystream.metadata.core.api.ProviderCast
import anystream.metadata.core.api.ProviderCredit
import anystream.metadata.core.api.ProviderCreditType
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRecord
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.settings.ServerSettings
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private val VOICES = ProviderCast(
    credits = listOf("Original" to "ja", "Dub" to "en").mapIndexed { index, (name, language) ->
        ProviderCredit(
            personName = name,
            type = ProviderCreditType.CAST,
            character = "Aki",
            order = 0,
            personAnilistId = index + 1,
            language = language,
            characterIds = listOf(7),
        )
    },
    isComplete = true,
)

class AnimeCastsTest :
    FunSpec({
        /** What was asked for, with the language. */
        val asked = mutableListOf<Pair<String, String>>()
        var answer: WorkerOutcome<ProviderCast?> = WorkerOutcome.Success(VOICES)

        /** What happens before the provider answers. */
        var duringQuestion: suspend () -> Unit = {}

        val provider = object : MetadataProvider {
            override val id = ProviderId("wire")
            override val mediaKinds = setOf(MediaKind.MOVIE, MediaKind.TV)

            override suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> = error("Not used")

            override suspend fun fetch(remoteId: RemoteId): WorkerOutcome<ProviderRecord> = error("Not used")

            override suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> = error("Not used")

            override suspend fun findCast(
                remoteId: RemoteId,
                dubLanguage: String,
            ): WorkerOutcome<ProviderCast?> {
                asked += remoteId.canonical to dubLanguage
                duringQuestion()
                return answer
            }
        }

        val db by bindTestDatabase()
        val writer by bindForTest({ MetadataWriter(db, RefreshCadence(DatabaseSettingsLookup(db))) })
        val requests by bindForTest({ TitleCastDao(db) })
        val casts by bindForTest({
            AnimeCasts(requests, MetadataDao(db), TitleSearchDao(db), SettingsDao(db), ProviderChain(setOf(provider)), writer)
        })

        beforeTest {
            asked.clear()
            duringQuestion = {}
            answer = WorkerOutcome.Success(VOICES)
        }

        fun movie(
            id: Int = 1,
            isAnime: Boolean? = true,
        ) = ProviderRecord.Movie(
            remoteId = RemoteId.parseOrThrow("wire:movie:$id"),
            title = "Movie $id",
            isAnime = isAnime,
            credits = listOf(ProviderCredit("Actor", 42, ProviderCreditType.CAST, character = "Aki")),
        )

        suspend fun write(record: ProviderRecord): MetadataId =
            writer
                .write(record, ProviderId("wire"))
                .shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
                .value.metadataId

        suspend fun findNames(id: MetadataId) = TagsDao(db).findCastAndCrewForMetadata(id).first.map { it.person.name }

        /** Null when the title doesn't wait. */
        fun findDueAt(id: MetadataId): Instant? =
            db
                .select(TITLE_CAST_REQUEST.DUE_AT)
                .from(TITLE_CAST_REQUEST)
                .where(TITLE_CAST_REQUEST.METADATA_ID.eq(id))
                .fetchOne()
                ?.value1()

        suspend fun updateAll(now: Instant = Clock.System.now()) {
            do {
                val update = casts.updateNext(now)
            } while (update != null)
        }

        test("only anime are asked for, after they were saved and with every refresh") {
            val anime = write(movie())
            write(movie(2, isAnime = null))
            val show = write(ProviderRecord.TvShow(RemoteId.parseOrThrow("wire:tv:3"), title = "Show", isAnime = true))
            asked.shouldBeEmpty()
            findNames(anime) shouldContainExactly listOf("Actor")
            updateAll()
            asked shouldContainExactly listOf("wire:movie:1" to "en", "wire:tv:3" to "en")
            findNames(anime) shouldContainExactly listOf("Original", "Dub")
            findNames(show) shouldContainExactly listOf("Original", "Dub")
            updateAll(Clock.System.now() + 30.days)
            asked.size shouldBe 2
            write(movie())
            updateAll()
            asked.last() shouldBe ("wire:movie:1" to "en")
            asked.size shouldBe 3
        }

        test("titles are asked for as soon as a person says that they are anime") {
            val id = write(movie(isAnime = null))
            val search = TitleSearchDao(db)
            search.chooseAnime(id, true)
            updateAll()
            asked.size shouldBe 1
            findNames(id) shouldContainExactly listOf("Original", "Dub")
            search.chooseAnime(id, false)
            write(movie())
            updateAll()
            asked.size shouldBe 1
            // It has its usual cast again.
            findNames(id) shouldContainExactly listOf("Actor")
        }

        test("a title that isn't anime anymore gets no voice actors, whenever somebody says that") {
            val id = write(movie())
            val search = TitleSearchDao(db)
            search.chooseAnime(id, false)
            requests.request(id)
            updateAll()
            asked.shouldBeEmpty()
            search.chooseAnime(id, true)
            duringQuestion = { search.chooseAnime(id, false) }
            updateAll()
            asked.size shouldBe 1
            findNames(id) shouldContainExactly listOf("Actor")
            findDueAt(id).shouldBeNull()

            duringQuestion = {}
            search.chooseAnime(id, null)
            updateAll()
            findNames(id) shouldContainExactly listOf("Original", "Dub")
        }

        test("a title that is requested again during the question starts from the beginning") {
            val id = write(movie())
            val now = Clock.System.now()
            duringQuestion = {
                duringQuestion = {}
                requests.request(id, now)
            }
            answer = WorkerOutcome.Success(ProviderCast(emptyList(), isComplete = false))
            requests.request(id, now - 1.minutes)
            casts.updateNext(now).shouldNotBeNull().isChanged shouldBe false
            findDueAt(id) shouldBe now
            casts.updateNext(now)
            findDueAt(id) shouldBe now + 1.minutes
        }

        test("a title that is deleted during the question doesn't stop the others") {
            val id = write(movie())
            duringQuestion = { db.deleteFrom(METADATA).where(METADATA.ID.eq(id)).execute() }
            answer = WorkerOutcome.Success(ProviderCast(emptyList(), isComplete = false))
            casts.updateNext().shouldNotBeNull().isChanged shouldBe false
            casts.updateNext().shouldBeNull()
        }

        test("only another cast is a change") {
            val id = write(movie())
            casts.updateNext().shouldNotBeNull().run {
                metadataId shouldBe id
                isChanged shouldBe true
            }
            write(movie())
            casts.updateNext().shouldNotBeNull().isChanged shouldBe false
        }

        test("the dub is in the language of the server") {
            SettingsDao(db).createSettings(listOf(ServerSettings.Language))
            SettingsDao(db).save(mapOf(ServerSettings.Language.key to "\"de\""))
            write(movie())
            updateAll()
            asked shouldContainExactly listOf("wire:movie:1" to "de")
        }

        test("an incomplete cast is asked for again, with longer pauses and not forever") {
            answer = WorkerOutcome.Success(ProviderCast(emptyList(), isComplete = false))
            val id = write(movie())
            var now = Clock.System.now()
            for (pause in listOf(1.minutes, 15.minutes, 2.hours, 12.hours, 2.days)) {
                updateAll(now)
                findDueAt(id) shouldBe now + pause
                now += pause
            }
            findNames(id) shouldContainExactly listOf("Actor")
            asked.size shouldBe 5
            updateAll(now)
            asked.size shouldBe 6
            findDueAt(id).shouldBeNull()
            write(movie())
            answer = WorkerOutcome.Success(VOICES)
            updateAll()
            findNames(id) shouldContainExactly listOf("Original", "Dub")
        }

        test("a provider that isn't ready is not asked before the time it says") {
            val id = write(movie())
            val now = Clock.System.now()
            val retryAt = Instant.fromEpochMilliseconds((now + 3.hours).toEpochMilliseconds())
            answer = WorkerOutcome.Failure.NotReady("wire", retryAt.toEpochMilliseconds(), "Loading")
            updateAll(now)
            findDueAt(id) shouldBe retryAt
            // The next refresh starts again.
            write(movie())
            findDueAt(id).shouldNotBeNull() shouldBe minOf(findDueAt(id)!!, Clock.System.now())
        }

        test("an older service, an unknown title and an error change nothing") {
            val id = write(movie())
            updateAll()
            for (other in listOf(WorkerOutcome.Success(null), WorkerOutcome.Failure.ProviderFailure("wire", IllegalStateException()))) {
                answer = other
                write(movie())
                updateAll()
                findNames(id) shouldContainExactly listOf("Original", "Dub")
                findDueAt(id).shouldBeNull()
            }
        }
    })
