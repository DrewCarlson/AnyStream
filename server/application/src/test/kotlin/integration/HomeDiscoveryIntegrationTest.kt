/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.integration

import anystream.db.TagsDao
import anystream.db.TestLibrary
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_RATING
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.TagType
import anystream.models.api.DiscoveryRow
import anystream.models.api.HomeLayout
import anystream.models.api.HomeResponse
import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType
import anystream.models.api.RandomTitle
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType

private fun DiscoveryRow.ids() = items.map { it.metadataId?.value }

private fun HomeResponse.rows(type: HomeRowType) = discovery.filter { it.id == type.id }

class HomeDiscoveryIntegrationTest :
    FunSpec({
        suspend fun IntegrationTestScope.home(session: String) = client.get("/api/home") { withSession(session) }.body<HomeResponse>()

        suspend fun IntegrationTestScope.markWatched(
            session: String,
            id: String,
        ) {
            client.put("/api/media/$id/watched") { withSession(session) }.status shouldBe HttpStatusCode.NoContent
        }

        suspend fun IntegrationTestScope.addGenre(
            name: String,
            vararg titles: String,
        ) {
            val tags = TagsDao(db)
            val id = tags.insertTag(name, TagType.GENRE, null)
            titles.forEach { tags.insertMetadataGenreLink(MetadataId(it), id) }
        }

        /** @param rating from 0 to 100. */
        fun IntegrationTestScope.rate(
            id: String,
            rating: Int,
            votes: Int,
        ) {
            db
                .update(METADATA)
                .set(METADATA.TMDB_RATING, rating)
                .where(METADATA.ID.eq(MetadataId(id)))
                .execute()
            db
                .insertInto(METADATA_RATING)
                .set(METADATA_RATING.METADATA_ID, MetadataId(id))
                .set(METADATA_RATING.SOURCE, "tmdb")
                .set(METADATA_RATING.VALUE, rating / 10.0)
                .set(METADATA_RATING.VOTES, votes)
                .execute()
        }

        test("similar titles and favorites of a genre are those that the user hasn't started") {
            integrationTest {
                val session = signupAdmin()
                val library = TestLibrary(db)
                val names = (1..5).map { "similar$it" }
                (names + listOf("seen", "seen-too", "started", "other")).forEach { library.addMovie(it) }
                listOf("missing", "gone").forEach { library.addMovie(it, hasFile = false) }
                library.addShow("show", mapOf(1 to 2))
                library.addShow("begun", mapOf(1 to 2))
                val related = names + listOf("seen", "seen-too", "started", "missing", "gone", "show", "begun")
                addGenre("Heist", *related.toTypedArray())
                addGenre("Comedy", *related.toTypedArray())
                home(session).rows(HomeRowType.BECAUSE_YOU_WATCHED).shouldBeEmpty()

                rate("similar1", 100, votes = 1)
                rate("similar2", 80, votes = 5000)
                rate("similar3", 70, votes = 5000)
                rate("similar4", 50, votes = 5000)
                markWatched(session, "seen-too")
                markWatched(session, "begun-s1e1")
                markWatched(session, "seen")
                // Nothing leads to a title whose file is gone.
                markWatched(session, "gone")
                library.addPosition(currentUserId(session), MetadataId("started"))

                val home = home(session)
                val because = home.rows(HomeRowType.BECAUSE_YOU_WATCHED).single()
                because.title shouldBe "Because You Watched seen"
                because.ids().sortedBy { it } shouldContainExactly listOf("show") + names
                because.items
                    .first { it.movie != null }
                    .mediaLinkId
                    .shouldNotBeNull()
                home.userStates.keys shouldContainAll because.items.mapNotNull { it.metadataId }
                // Everything was suggested once already.
                home.rows(HomeRowType.GENRE_FAVORITES).shouldBeEmpty()

                val hidden = HomeRow(HomeRowType.BECAUSE_YOU_WATCHED.id, isHidden = true)
                client
                    .put("/api/home/layout") {
                        withSession(session)
                        contentType(ContentType.Application.Json)
                        setBody(HomeLayout(listOf(hidden)))
                    }.status shouldBe HttpStatusCode.OK
                val favorites = home(session).rows(HomeRowType.GENRE_FAVORITES).single()
                favorites.title shouldBe "Comedy You Haven't Seen"
                // One enthusiastic vote is less than many, but not worse than a bad rating.
                favorites.ids() shouldContainExactly listOf("similar2", "similar3", "similar1", "similar4")

                // What was watched since is gone, although the rows are kept for a while.
                markWatched(session, "similar3")
                home(session).discovery.flatMap(DiscoveryRow::ids) shouldNotContain "similar3"
            }
        }

        test("shows are not finished while episodes are unwatched and nothing continues them") {
            integrationTest {
                val session = signupAdmin()
                val library = TestLibrary(db)
                library.addShow("next", mapOf(1 to 3))
                library.addShow("dismissed", mapOf(1 to 3))
                library.addShow("finished", mapOf(0 to 1, 1 to 2))
                library.addShow("gap", mapOf(1 to 3))
                library.addShow("untouched", mapOf(1 to 1))
                library.addShow("no-files", mapOf(1 to 3), hasFile = { _, episode -> episode == 1 })
                listOf("next-s1e1", "dismissed-s1e1", "finished-s1", "no-files-s1e1", "gap-s1e3").forEach { markWatched(session, it) }
                home(session).rows(HomeRowType.UNFINISHED_SHOWS).single().ids() shouldContainExactly listOf("gap")

                client.delete("/api/media/dismissed/progress") { withSession(session) }.status shouldBe HttpStatusCode.NoContent
                val home = home(session)
                home.rows(HomeRowType.UNFINISHED_SHOWS).single().ids() shouldContainExactly listOf("gap", "dismissed")
                home.nextUp.map { it.show.id.value } shouldContainExactly listOf("next")
                home.userStates[MetadataId("gap")]?.unwatchedCount shouldBe 2
            }
        }

        test("limited users only get what they can see, also after a change of their limits") {
            integrationTest {
                val admin = signupAdmin()
                val library = TestLibrary(db)
                val young = (1..4).map { "young$it" }
                young.forEach { library.addMovie(it, minAge = 6) }
                (1..4).forEach { library.addMovie("adult$it", minAge = 18) }
                val all = young + (1..4).map { "adult$it" }
                addGenre("Heist", *all.toTypedArray())
                addGenre("Comedy", *all.toTypedArray())
                all.forEach { rate(it, 80, 100) }
                val session = signupInvited(admin, "limited", ContentAccess(maxAge = 12))
                markWatched(session, "young1")

                val home = home(session)
                home.discovery.flatMap(DiscoveryRow::ids).sortedBy { it } shouldContainExactly young.drop(1)
                repeat(10) {
                    val random = client.get("/api/home/random") { withSession(session) }.body<RandomTitle>()
                    (random.metadataId?.value in young.drop(1)) shouldBe true
                }
                db
                    .update(METADATA)
                    .set(METADATA.MIN_AGE, 18)
                    .where(METADATA.ID.eq(MetadataId("young2")))
                    .execute()
                home(session).discovery.flatMap(DiscoveryRow::ids) shouldNotContain "young2"
            }
        }

        test("a random title fits to the library and its filters, and is ready to play") {
            integrationTest {
                val session = signupAdmin()
                val library = TestLibrary(db)

                suspend fun random(parameters: String = "") =
                    client.get("/api/home/random$parameters") { withSession(session) }.body<RandomTitle>()
                random() shouldBe RandomTitle()
                library.addMovie("missing", hasFile = false)
                random() shouldBe RandomTitle()

                library.addMovie("seen")
                library.addMovie("new")
                library.addShow("show", mapOf(1 to 2))
                markWatched(session, "seen")
                markWatched(session, "show-s1e1")
                List(40) { random().title }.toSet() shouldBe setOf("new", "show")
                val movies = "?libraryId=${library.libraryId(MediaKind.MOVIE)}"
                random(movies).run {
                    title shouldBe "new"
                    mediaLinkId.shouldNotBeNull()
                }
                random("$movies&watched=true").title shouldBe "seen"
                random("$movies&genre=unknown") shouldBe RandomTitle()
                val next = random("?libraryId=${library.libraryId(MediaKind.TV)}")
                next.metadataId shouldBe MetadataId("show")
                home(session)
                    .nextUp
                    .single()
                    .upNext.mediaLinkId shouldBe next.mediaLinkId
                client.get("/api/home/random?libraryId=unknown") { withSession(session) }.status shouldBe HttpStatusCode.NotFound
            }
        }

        test("the rows are ordered and hidden by every user, and unknown ones are ignored") {
            integrationTest {
                val session = signupAdmin()
                TestLibrary(db).addMovie("movie")
                val usual = HomeRowType.entries.map(HomeRowType::id)

                suspend fun save(body: Any) =
                    client.put("/api/home/layout") {
                        withSession(session)
                        contentType(ContentType.Application.Json)
                        setBody(body)
                    }

                suspend fun layout() = client.get("/api/home/layout") { withSession(session) }.body<HomeLayout>().rows
                layout().map(HomeRow::id) shouldContainExactly usual
                home(session)
                    .recentlyAdded.movies.size shouldBe 1

                val movies = HomeRow(HomeRowType.RECENTLY_ADDED_MOVIES.id, isHidden = true)
                val unfinished = HomeRow(HomeRowType.UNFINISHED_SHOWS.id)
                val wanted = HomeLayout(listOf(unfinished, movies, HomeRow("from the future"), unfinished))
                save(wanted).body<HomeLayout>().rows shouldBe layout()
                // The others keep their place behind the one that they usually follow.
                layout().map(HomeRow::id) shouldContainExactly listOf(
                    "continue-watching",
                    "watchlist",
                    "unfinished-shows",
                    "recently-added-movies",
                    "recently-added-tv",
                    "recently-added-music",
                    "continue-reading",
                    "recently-added-books",
                    "because-you-watched",
                    "genre-favorites",
                )
                home(session).run {
                    layout.single(HomeRow::isHidden).title shouldBe "Recently Added Movies"
                    recentlyAdded.movies.size shouldBe 0
                }
                save("nonsense").status shouldBe HttpStatusCode.UnprocessableEntity
                layout().count(HomeRow::isHidden) shouldBe 1

                val other = signupInvited(session, "other", ContentAccess.All)
                home(other).layout.none(HomeRow::isHidden) shouldBe true
            }
        }
    })
