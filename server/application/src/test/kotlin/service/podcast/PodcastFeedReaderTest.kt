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
package anystream.service.podcast

import anystream.db.PodcastChapter
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private fun read(channel: String) =
    readPodcastFeed(
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <rss version="2.0"
            xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"
            xmlns:atom="http://www.w3.org/2005/Atom"
            xmlns:content="http://purl.org/rss/1.0/modules/content/"
            xmlns:podcast="https://podcastindex.org/namespace/1.0"
            xmlns:psc="http://podlove.org/simple-chapters">
          <channel>$channel</channel>
        </rss>
        """.trimIndent().encodeToByteArray(),
    )

private fun readEpisode(item: String) = read("<title>Podcast</title><item>$item</item>")?.episodes?.singleOrNull()

private const val AUDIO = """<enclosure url="https://podcast.test/1.mp3" type="audio/mpeg" length="1000"/>"""

class PodcastFeedReaderTest :
    FunSpec({
        test("a text of open tags is read quickly") {
            withTimeout(10.seconds) {
                runInterruptible(
                    Dispatchers.IO,
                ) { read("<title>Podcast</title><description><![CDATA[${"<".repeat(1_000_000)}]]></description>") }
            }.shouldNotBeNull()
        }

        test("a podcast is read with its episodes") {
            val feed = read(
                """
                <atom:link href="https://podcast.test/feed.xml" rel="self"/>
                <title>Tea &amp; Trains</title>
                <link>https://podcast.test</link>
                <description><![CDATA[<p>All about <b>tea</b>.</p><p>And trains&nbsp;&#8211; of course.</p>]]></description>
                <itunes:author>Somebody</itunes:author>
                <itunes:image href="https://podcast.test/cover.jpg"/>
                <itunes:explicit>false</itunes:explicit>
                <item>
                  <title>First</title>
                  <itunes:title>Not this</itunes:title>
                  <guid isPermaLink="false">one</guid>
                  <pubDate>Tue, 03 Jun 2025 11:05:30 +0200</pubDate>
                  <itunes:duration>1:02:03</itunes:duration>
                  <itunes:explicit>yes</itunes:explicit>
                  <enclosure url="https://podcast.test/1.m4a?a=1&amp;b=2" type="audio/x-m4a" length="1234"/>
                </item>
                <item>
                  <title>Second</title>
                  <pubDate>Wed, 04 Jun 2025 11:05:30 GMT</pubDate>
                  $AUDIO
                </item>
                <item><title>Only a text</title></item>
                """,
            ).shouldNotBeNull()
            feed.title shouldBe "Tea & Trains"
            feed.author shouldBe "Somebody"
            feed.siteUrl shouldBe "https://podcast.test"
            feed.imageUrl shouldBe "https://podcast.test/cover.jpg"
            feed.description shouldBe "All about tea.\nAnd trains – of course."
            feed.isExplicit shouldBe false
            feed.episodes.map { it.title } shouldBe listOf("Second", "First")
            feed.episodes.first().guid shouldBe "https://podcast.test/1.mp3"
            feed.episodes.last().run {
                guid shouldBe "one"
                audioUrl shouldBe "https://podcast.test/1.m4a?a=1&b=2"
                mimeType shouldBe "audio/mp4"
                publishedAt shouldBe Instant.parse("2025-06-03T09:05:30Z")
                duration shouldBe 62.minutes + 3.seconds
                sizeBytes shouldBe 1234
                isExplicit shouldBe true
            }
        }

        test("something else isn't a podcast") {
            readPodcastFeed("<html><body>Hello</body></html>".encodeToByteArray()).shouldBeNull()
            readPodcastFeed("not xml".encodeToByteArray()).shouldBeNull()
            read("<description>Without a title</description>").shouldBeNull()
        }

        test("a feed can't refer to files of the server") {
            val feed =
                """
                <!DOCTYPE rss [<!ENTITY secret SYSTEM "file:///etc/passwd">]>
                <rss version="2.0"><channel><title>&secret;</title></channel></rss>
                """.trimIndent()
            readPodcastFeed(feed.encodeToByteArray()).shouldBeNull()
        }

        test("only addresses of websites are used") {
            readEpisode("""<enclosure url="file:///etc/passwd" type="audio/mpeg"/>""").shouldBeNull()
            readEpisode("""<enclosure url="/1.mp3" type="audio/mpeg"/>""").shouldBeNull()
            read("""<title>Podcast</title><link>javascript:alert(1)</link>""")?.siteUrl.shouldBeNull()
        }

        test("the type of audio is found by its name when the feed doesn't tell it") {
            fun type(attributes: String) = readEpisode("<enclosure $attributes/>")?.mimeType
            type("""url="https://podcast.test/1.mp3?x=y" type="application/octet-stream"""") shouldBe "audio/mpeg"
            type("""url="https://podcast.test/1.opus"""") shouldBe "audio/ogg"
            type("""url="https://podcast.test/1.mp3" type="audio/mp3"""") shouldBe "audio/mpeg"
            type("""url="https://podcast.test/1.pdf" type="application/pdf"""").shouldBeNull()
        }

        test("chapters are read from the feed or a file") {
            val inFeed = """
                <psc:chapters version="1.2">
                  <psc:chapter start="00:01:30.500" title="Second"/>
                  <psc:chapter start="0" title="First"/>
                </psc:chapters>
            """
            readEpisode(AUDIO + inFeed)?.chapters shouldBe listOf(PodcastChapter("First", 0), PodcastChapter("Second", 90_500))
            val asFile = """<podcast:chapters url="https://podcast.test/1.json" type="application/json+chapters"/>"""
            readEpisode(AUDIO + asFile).shouldNotBeNull().run {
                chapters.shouldBeEmpty()
                chaptersUrl shouldBe "https://podcast.test/1.json"
            }
            val file = """{"version":"1.2","chapters":[{"startTime":0,"title":"First"},{"startTime":9,"toc":false},{"startTime":12.5}]}"""
            readChaptersFile(file.encodeToByteArray()) shouldBe listOf(PodcastChapter("First", 0), PodcastChapter(null, 12_500))
            readChaptersFile("[]".encodeToByteArray()).shouldBeNull()
        }

        test("dates are read in the forms that feeds have") {
            val expected = Instant.parse("2025-06-03T09:05:00Z")
            listOf(
                "Tue, 03 Jun 2025 09:05:00 GMT",
                "3 Jun 2025 09:05 +0000",
                "Tue, 03 Jun 2025 05:05:00 EDT",
                "Tue,  3 jun 2025 11:05:00 +02:00",
                "2025-06-03T11:05:00+02:00",
            ).forEach { parseFeedDate(it) shouldBe expected }
            listOf("", "yesterday", "32 Jun 2025 09:05:00 GMT").forEach { parseFeedDate(it).shouldBeNull() }
        }

        test("durations are read in the forms that feeds have") {
            listOf("1:02:03", "62:03", "3723", " 3723.0 ").forEach { parseFeedTime(it) shouldBe 62.minutes + 3.seconds }
            listOf("", "1:2:3:4", "-5", "long").forEach { parseFeedTime(it).shouldBeNull() }
        }

        test("addresses are completed") {
            parseFeedAddress(" podcast.test/feed ") shouldBe "https://podcast.test/feed"
            parseFeedAddress("http://podcast.test/feed") shouldBe "http://podcast.test/feed"
            parseFeedAddress("feed://podcast.test/feed") shouldBe "https://podcast.test/feed"
            parseFeedAddress("feed:https://podcast.test/feed") shouldBe "https://podcast.test/feed"
            listOf("", "file:///etc/passwd", "a feed", "https://").forEach { parseFeedAddress(it).shouldBeNull() }
        }

        test("a list of podcasts is written and read again") {
            val feeds = listOf(OpmlFeed("https://podcast.test/?a=1&b=2", "Tea & \"Trains\""), OpmlFeed("https://other.test/feed", "Other"))
            readOpml(writeOpml(feeds).encodeToByteArray()) shouldBe feeds
        }

        test("lists of other apps have folders") {
            val opml =
                """
                <opml version="1.0"><body>
                  <outline text="Folder"><outline type="rss" text="One" xmlUrl="https://podcast.test/1"/></outline>
                  <outline text="Again" xmlUrl="https://podcast.test/1"/>
                  <outline xmlUrl="https://podcast.test/2"/>
                  <outline text="Bad" xmlUrl="file:///etc/passwd"/>
                </body></opml>
                """.trimIndent()
            readOpml(opml.encodeToByteArray()) shouldBe
                listOf(OpmlFeed("https://podcast.test/1", "One"), OpmlFeed("https://podcast.test/2", "https://podcast.test/2"))
            readOpml("<rss/>".encodeToByteArray()).shouldBeNull()
        }
    })
