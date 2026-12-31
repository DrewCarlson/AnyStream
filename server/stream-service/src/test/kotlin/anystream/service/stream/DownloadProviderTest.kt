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
package anystream.service.stream

import anystream.db.AudiobookDao
import anystream.db.DownloadedSubtitleDao
import anystream.db.MarkerDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.PlaybackStatesDao
import anystream.db.SettingsDao
import anystream.db.TagsDao
import anystream.db.TestLibrary
import anystream.db.TitleSearchDao
import anystream.db.UserAccessDao
import anystream.db.UserLimitsDao
import anystream.db.ViewingTimeDao
import anystream.db.WatchedMediaDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.models.Descriptor
import anystream.models.MediaLinkId
import anystream.models.MediaMarker
import anystream.models.MediaMarkerType
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.OnlineSubtitle
import anystream.service.stream.subtitle.SubtitleExtractor
import anystream.service.stream.subtitle.SubtitleStore
import anystream.service.stream.viewing.ViewingTimes
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeUnique
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import org.jooq.ExecuteContext
import org.jooq.ExecuteListener
import org.jooq.impl.DSL
import org.jooq.impl.DefaultExecuteListenerProvider
import java.nio.file.FileSystems
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

class DownloadProviderTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })

        test("a device with many files needs as few queries as one with two, and gets the revision of each") {
            val queryCount = AtomicInteger()
            val counter = object : ExecuteListener {
                override fun executeStart(ctx: ExecuteContext) {
                    queryCount.incrementAndGet()
                }
            }
            val counted = DSL.using(db.configuration().derive(DefaultExecuteListenerProvider(counter)))
            val fs = FileSystems.getDefault()
            val folder = tempdir().toPath()
            val extractor = SubtitleExtractor(tempdir().toPath()) { error("Nothing to extract") }
            val subtitles = SubtitleStore(DownloadedSubtitleDao(counted), tempdir().toPath(), extractor)
            val markers = MarkerDao(counted)
            val links = MediaLinkDao(counted)
            val queries = StreamServiceQueriesJooq(
                counted,
                mockk(),
                PlaybackStatesDao(counted),
                WatchedMediaDao(counted),
                MetadataDao(counted),
                links,
                markers,
                mockk(),
                TitleSearchDao(counted),
                SettingsDao(counted),
                UserAccessDao(counted),
                UserLimitsDao(counted),
                subtitles,
                mockk(),
                mockk(),
                AudiobookDao(counted, TagsDao(counted), links),
                ViewingTimes(ViewingTimeDao(counted)),
                PreRollVideos(SettingsDao(counted), fs),
            )
            val downloads = DownloadProvider(queries, mockk(), mockk(), extractor, fs)
            val user = library.addUser("user")

            suspend fun check(ids: List<MediaLinkId>) = downloads.check(user, setOf(Permission.ViewCollection), ids).map { it.extras }

            /** Its version is the one of a file that exists. */
            fun prepare(id: MediaLinkId): MediaLinkId {
                val file = folder.resolve("$id.mkv").apply { writeText("video") }
                db.execute("UPDATE media_link SET file_path = ? WHERE id = ?", file.toString(), id.value)
                return id
            }

            suspend fun addMovie(id: String) = prepare(library.addFile(library.addMovie(id, hasFile = false)))
            val plain = addMovie("plain")
            val marked = addMovie("marked")
            val version = folder.resolve("$marked.mkv").fileVersion()
            markers.saveScan(marked, version, detectorVersion = 1, fingerprint = null)
            markers.saveMarkers(marked, MetadataId("marked"), listOf(MediaMarker(MediaMarkerType.INTRO, 1.minutes, 2.minutes)))
            val outdated = addMovie("outdated")
            markers.saveScan(outdated, "other", detectorVersion = 1, fingerprint = null)
            markers.saveMarkers(outdated, MetadataId("outdated"), listOf(MediaMarker(MediaMarkerType.INTRO, 1.minutes, 2.minutes)))
            val subtitled = addMovie("subtitled")
            library.addFile(MetadataId("subtitled"), descriptor = Descriptor.SUBTITLE)
            val downloaded = addMovie("downloaded")
            val text = "1\n00:00:01,000 --> 00:00:02,000\nHi\n".encodeToByteArray()
            subtitles.add(downloaded, OnlineSubtitle("test", "1", "eng"), text).shouldNotBeNull()
            val extra = prepare(library.addExtra(MetadataId("plain")))
            val extraSubtitle = library.addExtra(MetadataId("plain"))
            db.execute("UPDATE media_link SET descriptor = ? WHERE id = ?", Descriptor.SUBTITLE.ordinal, extraSubtitle.value)

            val all = listOf(plain, marked, outdated, subtitled, downloaded, extra)
            queryCount.set(0)
            // Titles and their extras are read separately.
            check(listOf(plain, extra))
            val fewest = queryCount.getAndSet(0)
            val revisions = check(all)
            queryCount.get() shouldBe fewest

            revisions shouldNotContain null
            revisions[2] shouldBe revisions[0]
            (revisions - revisions[2]).shouldBeUnique()
            all.map { check(listOf(it)).single() } shouldBe revisions
        }
    })
