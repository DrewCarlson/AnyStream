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
package anystream.library.problems

import anystream.commands.WorkerOutcome
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MetadataDao
import anystream.db.ShowOrderDao
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.api.ProviderRecord
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.models.api.EpisodeOption
import anystream.models.api.EpisodeOptions
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.mockk
import org.jooq.DSLContext
import kotlin.time.Instant

private val CREATED_AT = Instant.parse("2024-01-01T00:00:00Z")
private const val SHOW = "wire:tv:1"

class EpisodeOptionQueriesTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val fs by bindFileSystem()
        val metadata by bindForTest({ MetadataDao(db) })
        val files by bindForTest({ MediaLinkDao(db) })
        val libraries by bindForTest({ LibraryDao(db) })
        val core by bindForTest({ mockk<CoreMetadataService>() })
        val queries by bindForTest({ EpisodeOptionQueries(db, libraries, files, metadata, ShowOrderDao(db), core, fs) })
        var folderId: DirectoryId? = null

        suspend fun addTitle(
            id: String,
            title: String,
            type: MediaType = MediaType.TV_SHOW,
            season: Int? = null,
            number: Int? = null,
        ) = metadata.insertMetadata(
            Metadata(
                id = MetadataId(id),
                rootId = MetadataId("show").takeIf { type != MediaType.TV_SHOW },
                title = title,
                overview = "",
                remoteId = if (type == MediaType.TV_SHOW) SHOW else "$SHOW-$season" + number?.let { "-$it" }.orEmpty(),
                parentIndex = season.takeIf { number != null },
                index = number ?: season,
                firstAvailableAt = CREATED_AT,
                createdAt = CREATED_AT,
                updatedAt = CREATED_AT,
                mediaKind = MediaKind.TV,
                mediaType = type,
            ),
        )

        suspend fun addEpisode(
            season: Int,
            number: Int,
            title: String,
        ) = addTitle("$season-$number", title, MediaType.TV_EPISODE, season, number)

        suspend fun addFile(
            name: String,
            vararg episodes: String,
        ): MediaLink {
            val folder = folderId ?: run {
                val library = libraries.insertLibrary(MediaKind.TV)
                val root = libraries.insertDirectory(null, library.id, "/tv")
                libraries.insertDirectory(root.id, library.id, "/tv/One Piece (1999)").id
            }
            folderId = folder
            val link = MediaLink(
                id = MediaLinkId(name),
                directoryId = folder,
                createdAt = CREATED_AT,
                updatedAt = CREATED_AT,
                mediaKind = MediaKind.TV,
                type = MediaLinkType.LOCAL,
                filePath = "/tv/One Piece (1999)/$name",
                descriptor = Descriptor.VIDEO,
            )
            files.insertLink(link)
            if (episodes.isNotEmpty()) {
                val ids = episodes.map(::MetadataId)
                files.updateMetadataIds(
                    MediaLinkMetadataUpdate(link.id, ids.first(), MetadataId("show"), additionalEpisodeIds = ids.drop(1)),
                )
            }
            return checkNotNull(files.findById(link.id))
        }

        suspend fun find(
            file: MediaLink,
            showId: String? = null,
        ): EpisodeOptions =
            queries
                .find(file, showId?.let(RemoteId::parseOrThrow))
                .shouldBeInstanceOf<WorkerOutcome.Success<EpisodeOptions>>()
                .value

        beforeTest { folderId = null }

        test("all episodes of the show are listed with the other files they have") {
            addTitle("show", "One Piece")
            addTitle("season-0", "Extras", MediaType.TV_SEASON, season = 0)
            addEpisode(0, 1, "Dream Special")
            addEpisode(1, 2, "The Great Swordsman")
            addEpisode(1, 1, "Romance Dawn")
            val both = addFile("S01E01-E02.mkv", "1-1", "1-2")
            val file = addFile("S01E02.mkv", "1-2")

            val options = find(file)

            options.showName shouldBe "One Piece"
            options.fileName shouldBe "S01E02.mkv"
            options.show.shouldNotBeNull().remoteId shouldBe SHOW
            options.seasons.map { it.name } shouldBe listOf("Season 1", "Extras")
            options.seasons.first().episodes shouldBe listOf(
                EpisodeOption("$SHOW-1-1", 1, 1, "Romance Dawn", CREATED_AT, null, listOf("S01E01-E02.mkv"), MetadataId("1-1")),
                EpisodeOption("$SHOW-1-2", 1, 2, "The Great Swordsman", CREATED_AT, null, listOf("S01E01-E02.mkv"), MetadataId("1-2")),
            )
            options.currentIds shouldBe listOf("$SHOW-1-2")
            options.suggestedIds.shouldBeEmpty()
            find(both).currentIds shouldBe listOf("$SHOW-1-1", "$SHOW-1-2")
            val matched = queries.findMatched(both.id).shouldNotBeNull()
            matched.showTitle shouldBe "One Piece"
            matched.episodes.map { it.title } shouldBe listOf("Romance Dawn", "The Great Swordsman")
        }

        test("the episode with the title of the file is suggested before the one with its number") {
            addTitle("show", "One Piece")
            addEpisode(1, 4, "Keegan-Michael Key 4")
            addEpisode(1, 5, "Keegan-Michael Key 5")
            addEpisode(1, 6, "The Great Swordsman")
            val file = addFile("S01E06 - Keegan-Michael Key 4.mkv", "1-5")

            val options = find(file)

            options.suggestedIds shouldBe listOf("$SHOW-1-4", "$SHOW-1-6")
            options.seasonNumber shouldBe 1
            options.episodeNumber shouldBe 6
        }

        test("the show of a file without an episode is known from the problem") {
            addTitle("show", "One Piece")
            addEpisode(1, 1, "Romance Dawn")
            val file = addFile("S01E09.mkv")
            find(file).show.shouldBeNull()

            db.execute(
                "INSERT INTO media_link_problem (media_link_id, stage, target, code, message, first_at, last_at, cause) " +
                    "VALUES (?, 'IDENTIFY', '', 'NEEDS_EPISODE', ?, 1, 1, 'SYSTEM')",
                file.id.value,
                "S1E9 not present in $SHOW metadata",
            )

            find(file).show.shouldNotBeNull().title shouldBe "One Piece"
            queries.findMatched(file.id).shouldBeNull()
            find(file).isExtra shouldBe false
            find(addFile("Making of-featurette.mkv")).isExtra shouldBe true
        }

        test("the episodes of a show that isn't in the library come from the provider") {
            val file = addFile("S01E02.mkv")
            val id = RemoteId.parseOrThrow("wire:tv:9")
            val season = RemoteId.parseOrThrow("wire:tv:9-1")
            coEvery { core.fetch(id) } returns WorkerOutcome.Success(
                ProviderRecord.TvShow(
                    remoteId = id,
                    title = "Other",
                    firstAirDate = CREATED_AT,
                    seasons = listOf(
                        ProviderRecord.TvSeason(
                            remoteId = season,
                            showRemoteId = id,
                            seasonNumber = 1,
                            title = "Season 1",
                            episodes = (1..2).map {
                                ProviderRecord.TvEpisode(RemoteId.parseOrThrow("wire:tv:9-1-$it"), id, 1, it, "Part $it")
                            },
                        ),
                    ),
                ),
            )

            val options = find(file, "wire:tv:9")

            options.show.shouldNotBeNull().run { title to year } shouldBe ("Other" to 2024)
            options.show?.metadataId.shouldBeNull()
            options.seasons
                .single()
                .episodes
                .map { it.title } shouldBe listOf("Part 1", "Part 2")
            options.suggestedIds shouldBe listOf("wire:tv:9-1-2")

            coEvery { core.fetch(id) } returns WorkerOutcome.Failure.ProviderFailure("wire")
            queries.find(file, id).shouldBeInstanceOf<WorkerOutcome.Failure>()
        }
    })
