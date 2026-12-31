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
import anystream.db.TagsDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.METADATA_CREDIT
import anystream.db.tables.references.TAG
import anystream.metadata.core.api.*
import anystream.models.MetadataId
import anystream.models.RemoteId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

class MetadataCreditsWriterTest :
    FunSpec({
        val db by bindTestDatabase()
        val writer by bindForTest({ MetadataWriter(db, RefreshCadence(DatabaseSettingsLookup(db))) })
        val tags by bindForTest({ TagsDao(db) })
        val provider = ProviderId("wire")
        val actor = ProviderCredit(
            "Actor",
            42,
            ProviderCreditType.CAST,
            character = "Lead",
            order = 1,
            profileImageUrl = "https://images/actor.jpg",
        )

        fun movie(
            id: Int = 1,
            credits: List<ProviderCredit> = listOf(actor),
            isAnime: Boolean? = null,
        ) = ProviderRecord.Movie(
            remoteId = RemoteId.parseOrThrow("wire:movie:$id"),
            title = "Movie $id",
            credits = credits,
            isAnime = isAnime,
        )

        suspend fun write(record: ProviderRecord) =
            writer
                .write(record, provider)
                .shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
                .value.metadataId

        test("refresh replaces credits without duplicating people and preserves other titles") {
            val first = write(movie())
            val second = write(movie(2))
            repeat(3) { write(movie()) }
            db.fetchCount(TAG) shouldBe 1
            db.fetchCount(METADATA_CREDIT) shouldBe 2
            tags
                .findCastAndCrewForMetadata(first)
                .first
                .single()
                .person.name shouldBe "Actor"
            db
                .select(TAG.PROFILE_IMAGE_URL)
                .from(TAG)
                .fetchSingle()
                .value1() shouldBe "https://images/actor.jpg"
            write(movie(credits = listOf(actor.copy(character = "New role", order = null, profileImageUrl = null))))
            tags
                .findCastAndCrewForMetadata(first)
                .first
                .single()
                .character shouldBe "New role"
            tags
                .findCastAndCrewForMetadata(second)
                .first
                .single()
                .character shouldBe "Lead"
            db
                .select(TAG.PROFILE_IMAGE_URL)
                .from(TAG)
                .fetchSingle()
                .value1() shouldBe "https://images/actor.jpg"
            write(movie(credits = emptyList()))
            tags.findCastAndCrewForMetadata(first).first shouldHaveSize 0
            tags.findCastAndCrewForMetadata(second).first shouldHaveSize 1
        }

        test("cast defaults, duplicate credits and unsupported crew jobs are safe") {
            val id = write(
                movie(
                    credits = listOf(
                        actor.copy(character = null, order = null),
                        actor.copy(character = null, order = null),
                        ProviderCredit("Director", 43, ProviderCreditType.CREW, job = "Director"),
                        ProviderCredit("Other crew", 44, ProviderCreditType.CREW, job = "Unrepresented department"),
                    ),
                ),
            )
            val (cast, crew) = tags.findCastAndCrewForMetadata(id)
            cast shouldHaveSize 1
            cast.single().character shouldBe ""
            cast.single().order shouldBe 0
            crew shouldHaveSize 1
            crew.single().person.name shouldBe "Director"
            db.fetchCount(TAG) shouldBe 2
        }

        test("show and episode credits are both saved and reuse people") {
            val episode = ProviderRecord.TvEpisode(
                remoteId = RemoteId.parseOrThrow("wire:tv:1-1-1"),
                showRemoteId = RemoteId.parseOrThrow("wire:tv:1"),
                seasonNumber = 1,
                episodeNumber = 1,
                title = "Pilot",
                credits = listOf(actor),
            )
            val season = ProviderRecord.TvSeason(
                remoteId = RemoteId.parseOrThrow("wire:tv:1-1"),
                showRemoteId = RemoteId.parseOrThrow("wire:tv:1"),
                seasonNumber = 1,
                episodes = listOf(episode),
            )
            val show = ProviderRecord.TvShow(
                remoteId = RemoteId.parseOrThrow("wire:tv:1"),
                title = "Show",
                credits = listOf(actor),
                seasons = listOf(season),
            )
            val mutation = writer
                .write(
                    show,
                    provider,
                ).shouldBeInstanceOf<WorkerOutcome.Success<MetadataMutation>>()
                .value as MetadataMutation.TvShow
            tags.findCastAndCrewForMetadata(mutation.metadataId).first shouldHaveSize 1
            tags.findCastAndCrewForMetadata(mutation.episodeIds.single()).first shouldHaveSize 1
            tags.findCastAndCrewForMetadata(listOf(mutation.metadataId, mutation.episodeIds.single())).first shouldHaveSize 1
            write(show)
            db.fetchCount(TAG) shouldBe 1
            db.fetchCount(METADATA_CREDIT) shouldBe 2
        }

        fun voice(
            name: String,
            language: String?,
            anilistId: Int?,
            tmdbId: Int? = null,
            characterIds: List<Int> = listOf(7),
        ) = ProviderCredit(
            personName = name,
            personTmdbId = tmdbId,
            type = ProviderCreditType.CAST,
            character = "Aki",
            order = 0,
            personAnilistId = anilistId,
            language = language,
            characterIds = characterIds,
        )

        suspend fun writeCast(
            metadataId: MetadataId,
            vararg cast: ProviderCredit,
            isComplete: Boolean = true,
            id: Int = 1,
        ) = writer.writeCast(RemoteId.parseOrThrow("wire:movie:$id"), metadataId, ProviderCast(cast.toList(), isComplete))

        suspend fun findCast(metadataId: MetadataId) = tags.findCastAndCrewForMetadata(metadataId).first

        val director = ProviderCredit("Director", 43, ProviderCreditType.CREW, job = "Director")

        test("voice actors replace the cast but not the crew, with the original first") {
            val id = write(movie(credits = listOf(actor, director), isAnime = true))
            writeCast(id, voice("Zoe Original", "ja", 1, tmdbId = 42), voice("Anna Dub", "en", 2, characterIds = listOf(7, 8)))
            findCast(id).map { listOf(it.person.name, it.person.tmdbId, it.language, it.characterIds, it.order) } shouldBe listOf(
                listOf("Zoe Original", 42, "ja", listOf("7"), 0),
                listOf("Anna Dub", null, "en", listOf("7", "8"), 0),
            )
            tags
                .findCastAndCrewForMetadata(id)
                .second
                .single()
                .person.name shouldBe "Director"
        }

        test("a refresh keeps the voice actors and replaces the crew") {
            val id = write(movie(credits = listOf(actor, director), isAnime = true))
            writeCast(id, voice("Original", "ja", 1), voice("Dub", "en", 2))
            write(movie(credits = listOf(actor, director.copy(personName = "Another", personTmdbId = 44)), isAnime = true))
            findCast(id).map { it.person.name } shouldBe listOf("Original", "Dub")
            tags.findCastAndCrewForMetadata(id).second.map { it.person.name } shouldBe listOf("Another")
        }

        test("an incomplete answer with less than the present cast changes nothing") {
            val id = write(movie(isAnime = true))
            writeCast(id, actor.copy(personName = "Without a language"))
            findCast(id).map { it.person.name } shouldBe listOf("Actor")
            writeCast(id, voice("Original", "ja", 1), voice("Dub", "en", 2))
            writeCast(id, actor, isComplete = false)
            writeCast(id)
            writeCast(id, voice("Original", "ja", 1), isComplete = false)
            findCast(id).map { it.person.name } shouldBe listOf("Original", "Dub")
            writeCast(id, voice("Original", "ja", 1))
            findCast(id).map { it.person.name } shouldBe listOf("Original")
        }

        test("a complete cast without voice actors takes them away, as they were those of another title") {
            val id = write(movie(isAnime = true))
            writeCast(id, voice("Wrong", "ja", 1))
            writeCast(id, actor) shouldBe true
            findCast(id).single().person.name shouldBe "Actor"
            writeCast(id, actor) shouldBe false
        }

        test("only anime have voice actors") {
            val id = write(movie(isAnime = true))
            writeCast(id, voice("Original", "ja", 1)) shouldBe true
            write(movie())
            findCast(id).single().person.name shouldBe "Actor"
            writeCast(id, voice("Original", "ja", 1)) shouldBe false
            findCast(id).single().person.name shouldBe "Actor"
        }

        test("names and photos of TMDB stay when another title only knows the other id") {
            val first = write(movie(isAnime = true))
            val second = write(movie(2, isAnime = true))
            val known = voice("Haru Sano", "ja", 5, tmdbId = 99)
            writeCast(first, known)
            val other = voice("Haruu Sano", "ja", 5).copy(profileImageUrl = "https://anilist/5.jpg")

            fun findImage() =
                db
                    .select(TAG.PROFILE_IMAGE_URL)
                    .from(TAG)
                    .where(TAG.TMDB_ID.eq(99))
                    .fetchSingle()
                    .value1()
            writeCast(second, other, id = 2)
            findCast(second).single().person.name shouldBe "Haru Sano"
            // Better than none.
            findImage() shouldBe "https://anilist/5.jpg"
            writeCast(first, known.copy(profileImageUrl = "https://tmdb/99.jpg"))
            writeCast(second, other, id = 2)
            findCast(second).single().person.name shouldBe "Haru Sano"
            findImage() shouldBe "https://tmdb/99.jpg"
        }

        test("two people who turn out to be the same become one") {
            val first = write(movie(isAnime = true))
            val second = write(movie(2, isAnime = true))
            writeCast(first, voice("Haru", "ja", 5))
            write(movie(3, credits = listOf(actor.copy(personName = "Haru", personTmdbId = 99))))
            writeCast(second, voice("Haru", "ja", 5, tmdbId = 99), id = 2)
            findCast(first).single().person shouldBe findCast(second).single().person
            db.fetchCount(TAG, TAG.NAME.eq("Haru")) shouldBe 1
            // The same in one cast, in which only one of them has both ids.
            writeCast(first, voice("Dana", "en", 6))
            writeCast(second, voice("Dana", "en", 6), voice("Dana", "en", 6, tmdbId = 100).copy(character = "Ren"), id = 2)
            (findCast(first) + findCast(second)).map { it.person.id }.distinct() shouldHaveSize 1
            findCast(second).map { it.character } shouldBe listOf("Aki", "Ren")
        }

        test("an id that was given to the wrong person goes to the right one") {
            val first = write(movie(isAnime = true))
            val second = write(movie(2, isAnime = true))
            writeCast(first, voice("Wrong", "ja", 5, tmdbId = 99))
            writeCast(second, voice("Right", "ja", 5, tmdbId = 100), id = 2)
            findCast(first).single().person.tmdbId shouldBe 99
            writeCast(first, voice("Right", "ja", 5))
            findCast(first).single().person.tmdbId shouldBe 100
        }

        test("people without a TMDB id are the same in all titles, and nobody else") {
            val namesake = ProviderCredit("Same Name", type = ProviderCreditType.CAST, character = "Somebody")
            val first = write(movie(credits = listOf(namesake, actor.copy(personName = "Same Name"))))
            val second = write(movie(2, isAnime = true))
            val third = write(movie(3, isAnime = true))
            // The number is that of the actor at TMDB.
            writeCast(second, voice("Same Name", "en", 42), voice("Same Name", "ja", 43), id = 2)
            writeCast(third, voice("Same Name", "en", 42), id = 3)
            val people = findCast(first).map { it.person.id } + findCast(second).map { it.person.id }
            people.distinct() shouldHaveSize 4
            findCast(third).single().person.id shouldBe findCast(second).first().person.id
            write(movie(4, credits = listOf(namesake))).let { findCast(it).single().person.id } shouldBe
                findCast(first).single { it.character == "Somebody" }.person.id
        }

        test("somebody gets the TMDB id later, and is found by the other one from then on") {
            val first = write(movie(isAnime = true))
            writeCast(first, voice("Dub", "en", 5))
            val person = findCast(first).single().person
            person.tmdbId shouldBe null
            val second = write(movie(2, isAnime = true))
            writeCast(second, voice("Dub", "en", 5, tmdbId = 99), id = 2)
            findCast(second).single().person shouldBe person.copy(tmdbId = 99)
            writeCast(first, voice("Dub", "en", 5))
            findCast(first).single().person shouldBe person.copy(tmdbId = 99)
            // Refreshes of others don't say it.
            write(movie(3, credits = listOf(actor.copy(personTmdbId = 99))))
            writeCast(second, voice("Dub", "en", 5), id = 2)
            findCast(second).single().person.id shouldBe person.id
        }
    })
