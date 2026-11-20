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
        ) = ProviderRecord.Movie(
            remoteId = RemoteId.parseOrThrow("wire:movie:$id"),
            title = "Movie $id",
            credits = credits,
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
    })
