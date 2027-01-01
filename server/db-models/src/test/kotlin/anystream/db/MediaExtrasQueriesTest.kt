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
package anystream.db

import anystream.data.MetadataDbQueries
import anystream.data.UserMediaStateQueries
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.LIBRARY
import anystream.db.tables.references.METADATA_COLLECTION
import anystream.db.tables.references.METADATA_COLLECTION_ITEM
import anystream.db.tables.references.METADATA_NETWORK
import anystream.db.tables.references.METADATA_RATING
import anystream.db.tables.references.METADATA_RECOMMENDATION
import anystream.models.*
import anystream.util.ObjectId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

class MediaExtrasQueriesTest :
    FunSpec({
        val db by bindTestDatabase()
        val metadataDao by bindForTest({ MetadataDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val tagsDao by bindForTest({ TagsDao(db) })
        val watchedMediaDao by bindForTest({ WatchedMediaDao(db) })
        val queries by bindForTest({
            val playbackStatesDao = PlaybackStatesDao(db)
            val userStates = UserMediaStateQueries(db, metadataDao, playbackStatesDao, watchedMediaDao)
            MetadataDbQueries(db, metadataDao, tagsDao, mediaLinkDao, playbackStatesDao, watchedMediaDao, userStates)
        })
        val now = Clock.System.now()

        suspend fun addFile(
            id: MetadataId,
            rootId: MetadataId = id,
        ) {
            db
                .insertInto(LIBRARY)
                .set(LIBRARY.ID, LibraryId("library"))
                .set(LIBRARY.NAME, "Library")
                .set(LIBRARY.MEDIA_KIND, MediaKind.MOVIE)
                .onConflictDoNothing()
                .execute()
            db
                .insertInto(DIRECTORY)
                .set(DIRECTORY.ID, DirectoryId("directory"))
                .set(DIRECTORY.LIBRARY_ID, LibraryId("library"))
                .set(DIRECTORY.FILE_PATH, "/library")
                .onConflict(DIRECTORY.ID)
                .doNothing()
                .execute()
            mediaLinkDao.insertLink(
                MediaLink(
                    id = MediaLinkId(ObjectId.next()),
                    directoryId = DirectoryId("directory"),
                    filePath = "/library/${id.value}.mkv",
                    descriptor = Descriptor.VIDEO,
                    mediaKind = MediaKind.MOVIE,
                    type = MediaLinkType.LOCAL,
                    createdAt = now,
                    updatedAt = now,
                    metadataId = id,
                    rootMetadataId = rootId,
                ),
            )
        }

        suspend fun add(
            name: String,
            type: MediaType = MediaType.MOVIE,
            withFile: Boolean = true,
            change: Metadata.() -> Metadata = { this },
        ): MetadataId {
            val id = MetadataId(name)
            metadataDao.insertMetadata(
                Metadata(
                    id = id,
                    remoteId = "wire:${if (type == MediaType.MOVIE) "movie" else "tv"}:$name",
                    title = name,
                    runtime = 90.minutes,
                    createdAt = now,
                    updatedAt = now,
                    mediaKind = if (type == MediaType.MOVIE) MediaKind.MOVIE else MediaKind.TV,
                    mediaType = type,
                ).change(),
            )
            if (withFile) addFile(id)
            return id
        }

        fun recommend(
            id: MetadataId,
            vararg remoteIds: String,
        ) = remoteIds.forEachIndexed { index, remoteId ->
            db
                .insertInto(METADATA_RECOMMENDATION)
                .set(METADATA_RECOMMENDATION.METADATA_ID, id)
                .set(METADATA_RECOMMENDATION.REMOTE_ID, remoteId)
                .set(METADATA_RECOMMENDATION.POSITION, index)
                .execute()
        }

        suspend fun relatedTo(id: MetadataId) =
            queries
                .findMovieById(id, ContentAccess.All)
                .shouldNotBeNull()
                .extras.related.movies
                .map { it.title }

        test("movie contains its own extras") {
            val id = add("movie") {
                copy(originalTitle = "Film", tagline = "Tagline", trailerId = "Rq9eM4ZXRgs")
            }
            db
                .insertInto(METADATA_RATING)
                .set(METADATA_RATING.METADATA_ID, id)
                .set(METADATA_RATING.SOURCE, "imdb")
                .set(METADATA_RATING.VALUE, 7.8)
                .set(METADATA_RATING.VOTES, 12)
                .execute()
            val response = queries.findMovieById(id, ContentAccess.All).shouldNotBeNull()
            response.movie.tagline shouldBe "Tagline"
            response.extras shouldBe MediaExtras(
                originalTitle = "Film",
                ratings = listOf(Rating("imdb", 7.8, 12)),
                trailerId = "Rq9eM4ZXRgs",
            )
        }

        test("an original title that equals the title is left out, and a missing runtime is no error") {
            val id = add("movie") { copy(originalTitle = "Movie", runtime = null) }
            queries
                .findMovieById(id, ContentAccess.All)
                .shouldNotBeNull()
                .extras.originalTitle
                .shouldBeNull()
        }

        test("recommendations are the ones with a file, in order, also when added later") {
            val id = add("movie")
            add("second")
            add("no-file", withFile = false)
            add("first")
            recommend(id, "wire:movie:first", "wire:movie:no-file", "wire:movie:second", "wire:movie:later")
            relatedTo(id).shouldContainExactly("first", "second")
            add("later")
            relatedTo(id).shouldContainExactly("first", "second", "later")
        }

        test("collection contains its movies by release and they aren't related titles as well") {
            val id = add("two") { copy(firstAvailableAt = now - 10.days) }
            add("one") { copy(firstAvailableAt = now - 20.days) }
            add("three", withFile = false)
            add("other")
            recommend(id, "wire:movie:one", "wire:movie:other")
            db
                .insertInto(METADATA_COLLECTION)
                .set(METADATA_COLLECTION.ID, CollectionId("collection"))
                .set(METADATA_COLLECTION.REMOTE_ID, "wire:collection:1")
                .set(METADATA_COLLECTION.NAME, "Collection")
                .execute()
            listOf("one", "two", "three").forEach { name ->
                db
                    .insertInto(METADATA_COLLECTION_ITEM)
                    .set(METADATA_COLLECTION_ITEM.COLLECTION_ID, CollectionId("collection"))
                    .set(METADATA_COLLECTION_ITEM.REMOTE_ID, "wire:movie:$name")
                    .execute()
            }
            val collection = queries
                .findMovieById(id, ContentAccess.All)
                .shouldNotBeNull()
                .extras.collection
                .shouldNotBeNull()
            collection.id shouldBe CollectionId("collection")
            collection.name shouldBe "Collection"
            collection.movies.map { it.title }.shouldContainExactly("one", "two")
            relatedTo(id).shouldContainExactly("other")
        }

        test("a movie in several collections shows the first one by name, like its folder") {
            val id = add("movie")
            listOf("Z", "A").forEach { name ->
                db
                    .insertInto(METADATA_COLLECTION)
                    .set(METADATA_COLLECTION.ID, CollectionId("collection-$name"))
                    .set(METADATA_COLLECTION.REMOTE_ID, "wire:collection:$name")
                    .set(METADATA_COLLECTION.NAME, name)
                    .execute()
                db
                    .insertInto(METADATA_COLLECTION_ITEM)
                    .set(METADATA_COLLECTION_ITEM.COLLECTION_ID, CollectionId("collection-$name"))
                    .set(METADATA_COLLECTION_ITEM.REMOTE_ID, "wire:movie:movie")
                    .execute()
            }
            queries
                .findMovieById(id, ContentAccess.All)
                .shouldNotBeNull()
                .extras.collection
                ?.name shouldBe "A"
            LibraryImportDao(db).findCollectionName(id) shouldBe "A"
        }

        test("without recommendations titles with shared people and genres are related") {
            val id = add("movie")
            val director = tagsDao.insertTag("Director", TagType.PERSON, 1)
            val extra = tagsDao.insertTag("Extra", TagType.PERSON, 2)
            val genres = listOf("Drama", "Crime", "Comedy").map { tagsDao.insertTag(it, TagType.GENRE, null) }
            genres.forEach { tagsDao.insertMetadataGenreLink(id, it) }

            suspend fun credit(
                title: MetadataId,
                person: TagId,
                order: Int? = null,
            ) = tagsDao.insertCredits(
                listOf(
                    MetadataCredit(
                        personId = person,
                        metadataId = title,
                        type = if (order == null) CreditType.CREW else CreditType.CAST,
                        character = order?.let { "" },
                        order = order,
                        job = CreditJob.DIRECTOR.takeIf { order == null },
                    ),
                ),
            )
            credit(id, director)
            credit(id, extra, order = 50)

            val sameGenres = add("same-genres")
            genres.forEach { tagsDao.insertMetadataGenreLink(sameGenres, it) }
            credit(add("same-director"), director)
            credit(add("same-extra"), extra, order = 50)
            tagsDao.insertMetadataGenreLink(add("one-genre"), genres.first())
            val show = add("show", MediaType.TV_SHOW)
            genres.forEach { tagsDao.insertMetadataGenreLink(show, it) }

            relatedTo(id).shouldContainExactly("same-genres", "same-director")
        }

        test("show contains status, network and related shows") {
            val id = add("show", MediaType.TV_SHOW) {
                copy(showStatus = ShowStatus.UPCOMING, network = "Max", firstAvailableAt = now - 1.days)
            }
            add("other", MediaType.TV_SHOW)
            recommend(id, "wire:tv:other")
            db
                .insertInto(METADATA_NETWORK)
                .columns(METADATA_NETWORK.METADATA_ID, METADATA_NETWORK.POSITION, METADATA_NETWORK.NAME, METADATA_NETWORK.TMDB_ID)
                .values(id, 1, "Other", 2)
                .values(id, 0, "Max", 1)
                .execute()
            val extras = queries.findShowById(id, ContentAccess.All).shouldNotBeNull().extras
            extras.showStatus shouldBe ShowStatus.CONTINUING
            extras.network shouldBe "Max"
            extras.networks shouldBe listOf(TvNetwork("Max", 1), TvNetwork("Other", 2))
            extras.collection.shouldBeNull()
            extras.related.tvShows
                .map { it.name }
                .shouldContainExactly("other")
        }

        test("specials are only a season of a show when one of them has a file") {
            val show = add("show", MediaType.TV_SHOW, withFile = false)
            val specials = add("specials", MediaType.TV_SEASON, withFile = false) { copy(index = 0, parentId = show, rootId = show) }
            val special = add("special", MediaType.TV_EPISODE, withFile = false) {
                copy(index = 1, parentIndex = 0, parentId = specials, rootId = show)
            }
            queries
                .findShowById(show, ContentAccess.All)
                .shouldNotBeNull()
                .seasons
                .shouldBeEmpty()
            addFile(special, show)
            queries
                .findShowById(show, ContentAccess.All)
                .shouldNotBeNull()
                .seasons
                .map { it.id }
                .shouldContainExactly(specials)
        }
    })
