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

import anystream.db.tables.references.SEARCHABLE_CONTENT
import anystream.db.util.fetchCountAsync
import anystream.models.*
import anystream.util.ObjectId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import org.jooq.DSLContext
import org.jooq.ExecuteContext
import org.jooq.ExecuteListener
import org.jooq.Query
import org.jooq.impl.DSL
import kotlin.time.Clock

class SearchableContentDaoTest :
    FunSpec({

        val db: DSLContext by bindTestDatabase()
        val metadataDao by bindForTest({ MetadataDao(db) })
        val library by bindForTest({ TestLibrary(db) })
        val searchDao by bindForTest({ SearchableContentDao(db) })

        fun createMetadata(
            title: String,
            mediaType: MediaType = MediaType.MOVIE,
            mediaKind: MediaKind = MediaKind.MOVIE,
            id: String = ObjectId.next(),
        ): Metadata {
            val now = Clock.System.now()
            return Metadata(
                id = MetadataId(id),
                title = title,
                mediaType = mediaType,
                mediaKind = mediaKind,
                createdAt = now,
                updatedAt = now,
            )
        }

        /** With a file to play. */
        suspend fun insertPlayable(metadata: Metadata) {
            metadataDao.insertMetadata(metadata)
            library.addFile(metadata.id)
        }

        suspend fun search(
            query: String,
            type: MediaType = MediaType.MOVIE,
            limit: Int = 10,
        ) = searchDao.search(query, type, limit, ContentAccess.All)

        test("search returns empty for no matches") {
            search("nonexistent").shouldBeEmpty()
        }

        test("search finds metadata by title") {
            val movie = createMetadata("The Matrix")
            insertPlayable(movie)

            val results = search("Matrix")
            results.shouldHaveSize(1)
            results.first() shouldBe movie.id
        }

        test("search finds multiple matching records") {
            val movie1 = createMetadata("Star Wars A New Hope")
            val movie2 = createMetadata("Star Wars Empire Strikes Back")
            val movie3 = createMetadata("The Matrix")
            insertPlayable(movie1)
            insertPlayable(movie2)
            insertPlayable(movie3)

            val results = search("Star Wars")
            results.shouldHaveSize(2)
            results.shouldContainExactlyInAnyOrder(movie1.id, movie2.id)
        }

        test("search with MediaType filter") {
            val movie = createMetadata("Breaking Bad Movie", mediaType = MediaType.MOVIE, mediaKind = MediaKind.MOVIE)
            val show = createMetadata("Breaking Bad", mediaType = MediaType.TV_SHOW, mediaKind = MediaKind.TV)
            insertPlayable(movie)
            insertPlayable(show)

            val movieResults = search("Breaking Bad", MediaType.MOVIE)
            movieResults.shouldHaveSize(1)
            movieResults.first() shouldBe movie.id

            val tvResults = search("Breaking Bad", MediaType.TV_SHOW)
            tvResults.shouldHaveSize(1)
            tvResults.first() shouldBe show.id
        }

        test("search with MediaType filter returns empty for no matches") {
            val movie = createMetadata("Some Movie")
            insertPlayable(movie)

            search("Some Movie", MediaType.TV_SHOW).shouldBeEmpty()
        }

        test("search with MediaType and limit") {
            val movies = (1..5).map { i ->
                createMetadata("Action Movie $i", mediaType = MediaType.MOVIE)
            }
            movies.forEach { metadataDao.insertMetadata(it) }
            movies.take(4).forEach { library.addFile(it.id) }

            val results = search("Action Movie", MediaType.MOVIE, limit = 3)
            results.shouldHaveSize(3)
        }

        test("search with limit returns all when fewer than limit") {
            val movie = createMetadata("Unique Title")
            metadataDao.insertMetadata(movie)
            search("Unique Title", MediaType.MOVIE, limit = 10).shouldBeEmpty()
            library.addFile(movie.id)

            val results = search("Unique Title", MediaType.MOVIE, limit = 10)
            results.shouldHaveSize(1)
            results.first() shouldBe movie.id
        }

        test("the index reflects metadata deletion via trigger") {
            suspend fun indexed() = db.fetchCountAsync(SEARCHABLE_CONTENT)

            val movie = createMetadata("Deletable Movie")
            metadataDao.insertMetadata(movie)
            indexed() shouldBe 1

            metadataDao.deleteById(movie.id)
            indexed() shouldBe 0
        }

        test("only the files of the matches are searched") {
            val queries = mutableListOf<Query>()
            val listener = object : ExecuteListener {
                override fun executeStart(ctx: ExecuteContext) {
                    ctx.query()?.let(queries::add)
                }
            }
            val recorded = SearchableContentDao(DSL.using(db.configuration().derive(listener)))
            val types = listOf(MediaType.MOVIE, MediaType.TV_EPISODE, MediaType.MUSIC_ARTIST, MediaType.MUSIC_TRACK, MediaType.BOOK)
            types.forEach { recorded.search("test*", it, limit = 10, access = ContentAccess.All) }
            recorded.searchPeople("test*", limit = 10, access = ContentAccess.All)
            queries.forEach { query ->
                val plan = db.fetch("EXPLAIN QUERY PLAN " + db.renderInlined(query)).getValues("detail", String::class.java)
                plan.filter { "media_link" in it }.shouldNotBeEmpty().forEach { it shouldNotContain "SCAN" }
            }
        }

        test("artists and tracks are found when they have a file") {
            val album = library.addAlbum("Blue", artist = "Some Band")
            search("some", MediaType.MUSIC_ARTIST) shouldBe listOf(MetadataId("Some Band"))
            search("blue", MediaType.MUSIC_TRACK) shouldBe listOf(MetadataId("Blue-1"))
            search("blue", MediaType.MUSIC_ALBUM) shouldBe listOf(album)
            db.execute("UPDATE media_link SET missing_since = 1")
            listOf(MediaType.MUSIC_ARTIST, MediaType.MUSIC_TRACK, MediaType.MUSIC_ALBUM).forEach { type ->
                (search("some", type) + search("blue", type)).shouldBeEmpty()
            }
        }

        test("search with prefix matching") {
            val movie = createMetadata("Interstellar")
            insertPlayable(movie)

            // FTS5 supports prefix queries with *
            val results = search("Inter*")
            results.shouldHaveSize(1)
            results.first() shouldBe movie.id
        }
    })
