/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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

import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val URL = "https://podcast.test/feed.xml"

class PodcastDaoTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val dao by bindForTest({ PodcastDao(db) })
        val now = Clock.System.now()
        var user = UserId("")

        beforeTest { user = library.addUser("user") }

        fun episode(
            name: String,
            age: Duration,
            duration: Duration? = 60.minutes,
            isExplicit: Boolean = false,
            sizeBytes: Long? = null,
        ) = PodcastFeedEpisode(
            guid = name,
            title = name,
            audioUrl = "https://podcast.test/$name.mp3",
            mimeType = "audio/mpeg",
            publishedAt = now - age,
            duration = duration,
            isExplicit = isExplicit,
            sizeBytes = sizeBytes,
        )

        suspend fun subscribe(vararg episodes: PodcastFeedEpisode): MetadataId {
            val id = dao.subscribe(user, URL, "Podcast").shouldNotBeNull()
            dao.saveFeed(id, PodcastFeed("Podcast", episodes = episodes.toList()), etag = "tag", lastModified = null)
            return id
        }

        suspend fun read(
            id: MetadataId,
            userId: UserId = user,
            access: ContentAccess = ContentAccess.All,
        ) = dao.find(userId, id, access)

        suspend fun next() = dao.findNextEpisodes(user, ContentAccess.All, limit = 10).map { it.title }

        test("episodes are listed with the newest first, and are new after the user has subscribed") {
            val id = subscribe(episode("old", 9.days), episode("later", (-1).hours), episode("recent", 1.days))
            val podcast = read(id).shouldNotBeNull()
            podcast.episodes.map { it.title to it.isNew } shouldBe listOf("later" to true, "recent" to false, "old" to false)
            podcast.podcast.newCount shouldBe 1
            dao.findAll(user, ContentAccess.All).single().newCount shouldBe 1
            next() shouldBe listOf("later")
        }

        test("each user has a position in an episode") {
            val id = subscribe(episode("first", 2.days), episode("second", 1.days))
            val other = library.addUser("other")
            dao.subscribe(other, URL, "Podcast") shouldBe id
            val episode = read(id)!!.episodes.last().id

            suspend fun progress(userId: UserId = user) = dao.findAsBook(userId, episode, ContentAccess.All)?.book?.progress

            // Only listening for a moment doesn't start it.
            dao.savePosition(user, episode, 2.seconds, 60.minutes)
            progress().shouldBeNull()
            dao.savePosition(user, episode, 20.minutes, 60.minutes)
            progress()?.position shouldBe 20.minutes
            progress()?.isFinished shouldBe false
            progress(other).shouldBeNull()
            next() shouldBe listOf("first")

            dao.savePosition(user, episode, 59.minutes + 30.seconds, 60.minutes)
            progress()?.isFinished shouldBe true
            next().shouldBeEmpty()
            dao.setPlayed(user, episode, isPlayed = false)
            progress().shouldBeNull()
            dao.setPlayed(user, episode, isPlayed = true)
            progress()?.isFinished shouldBe true
        }

        test("a feed that is read again keeps the episodes and their positions") {
            val id = subscribe(episode("first", 2.days))
            val episode = read(id)!!.episodes.single().id
            dao.savePosition(user, episode, 20.minutes, 60.minutes)
            val changed = episode("first", 2.days).copy(title = "Better title")
            dao.saveFeed(id, PodcastFeed("Renamed", episodes = listOf(changed, episode("second", 1.days))), null, null)
            read(id)!!.run {
                podcast.title shouldBe "Renamed"
                episodes.map { it.title } shouldBe listOf("second", "Better title")
                episodes.last().id shouldBe episode
                episodes.last().progress?.position shouldBe 20.minutes
            }
        }

        test("an episode without a length can be played") {
            val id = subscribe(
                episode("sized", 1.days, duration = null, sizeBytes = 9_600_000),
                episode("unknown", 2.days, duration = null),
            )
            val (sized, unknown) = read(id)!!.episodes
            sized.duration shouldBe Duration.ZERO
            dao.findAsBook(user, sized.id, ContentAccess.All)?.book?.duration shouldBe 10.minutes
            dao
                .findAsBook(user, unknown.id, ContentAccess.All)
                ?.parts
                ?.single()
                ?.duration shouldBe 1.hours
        }

        test("chapters end where the next one starts") {
            val chapters = listOf(PodcastChapter("Start", 0), PodcastChapter(null, 600_000), PodcastChapter("Too late", 99_000_000))
            val id = subscribe(episode("first", 1.days).copy(chapters = chapters))
            val book = dao.findAsBook(user, read(id)!!.episodes.single().id, ContentAccess.All).shouldNotBeNull()
            book.chapters.map { Triple(it.title, it.start, it.duration) } shouldBe
                listOf(Triple("Start", Duration.ZERO, 10.minutes), Triple(null, 10.minutes, 50.minutes))
        }

        test("the speed belongs to the podcast") {
            val id = subscribe(episode("first", 1.days), episode("second", 2.days))
            val (first, second) = read(id)!!.episodes
            dao.saveSpeed(user, first.id, 1.5f)
            dao.findAsBook(user, second.id, ContentAccess.All)?.speed shouldBe 1.5f
        }

        test("only subscribers see a podcast, and the last one takes it with them") {
            val id = subscribe(episode("first", 1.days))
            val episode = read(id)!!.episodes.single().id
            val other = library.addUser("other")
            read(id, other).shouldBeNull()
            dao.findAsBook(other, episode, ContentAccess.All).shouldBeNull()
            dao.unsubscribe(other, id) shouldBe false

            dao.subscribe(other, URL, "Podcast")
            dao.unsubscribe(user, id) shouldBe true
            dao.deleteAbandoned()
            read(id).shouldBeNull()
            read(id, other).shouldNotBeNull().podcast.title shouldBe "Podcast"
            dao.unsubscribe(other, id) shouldBe true
            dao.deleteAbandoned()
            dao.findSources().shouldBeEmpty()
        }

        test("age limits hide podcasts") {
            val id = subscribe(episode("first", 1.days), episode("explicit", 2.days, isExplicit = true))
            read(id, access = ContentAccess(maxAge = 12)).shouldBeNull()
            read(id, access = ContentAccess(maxAge = 12, allowsUnrated = true))!!.episodes.map { it.title } shouldBe listOf("first")
            read(id, access = ContentAccess(maxAge = 18, allowsUnrated = true))!!.episodes.size shouldBe 2

            dao.saveFeed(id, PodcastFeed("Podcast", isExplicit = true, imageUrl = "https://podcast.test/a.jpg"), null, null)
            val limited = ContentAccess(maxAge = 12, allowsUnrated = true)
            read(id, access = limited).shouldBeNull()
            dao.findImageUrl(id, listOf(limited)).shouldBeNull()
            dao.findImageUrl(id, listOf(limited, ContentAccess.All)) shouldBe "https://podcast.test/a.jpg"
        }

        test("failures are counted until the feed can be read again") {
            val id = subscribe()
            dao.saveFailure(id)
            dao.saveFailure(id)
            dao.findSource(URL)?.failures shouldBe 2
            read(id)!!.hasFailed shouldBe true
            dao.saveUnchanged(id)
            dao.findSource(URL).shouldNotBeNull().run {
                failures shouldBe 0
                etag shouldBe "tag"
            }
        }
    })
