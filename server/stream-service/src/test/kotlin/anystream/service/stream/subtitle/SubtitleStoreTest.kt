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
package anystream.service.stream.subtitle

import anystream.db.DownloadedSubtitleDao
import anystream.db.MediaLinkDao
import anystream.db.RenamedTitle
import anystream.db.TestLibrary
import anystream.db.bindTestDatabase
import anystream.models.ContentAccess
import anystream.models.api.OnlineSubtitle
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldBeSingleton
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText

class SubtitleStoreTest :
    FunSpec({
        val db by bindTestDatabase()
        val content = "1\n00:00:01,000 --> 00:00:02,000\nHi\n"
        val subtitle = OnlineSubtitle("test", "1", "eng", release = " Movie ", isHearingImpaired = true)

        test("subtitles stay with a file that is renamed, and their files are deleted with it") {
            val directory = tempdir().toPath()
            val store =
                SubtitleStore(DownloadedSubtitleDao(db), directory, SubtitleExtractor(tempdir().toPath()) { error("Nothing to extract") })
            val library = TestLibrary(db)
            val movie = library.addMovie("movie")
            val links = MediaLinkDao(db)
            val old = links.findByMetadataId(movie, ContentAccess.All).single().id

            store.add(old, subtitle, "nonsense".encodeToByteArray()) shouldBe null
            directory.resolve("downloaded-subtitles").listDirectoryEntries().shouldBeEmpty()

            val stored = store.add(old, subtitle, content.encodeToByteArray()).shouldNotBeNull()
            store.add(old, subtitle, "other".encodeToByteArray()) shouldBe stored
            stored.title shouldBe "Movie"

            val new = library.addFile(movie)
            links.mergeInto(old, new, RenamedTitle.KEEP) shouldBe true
            store.findTracks(new).toList().shouldBeSingleton { (track, file) ->
                track shouldBe stored.toTrack()
                file.readText() shouldBe content
            }
            store.deleteForgotten()
            val file = store.findFile(stored)
            file.exists() shouldBe true

            links.deleteById(new)
            store.deleteForgotten()
            file.exists() shouldBe false
        }

        test("a subtitle without its file can't be chosen, and is downloaded again") {
            val store =
                SubtitleStore(
                    DownloadedSubtitleDao(db),
                    tempdir().toPath(),
                    SubtitleExtractor(tempdir().toPath()) { error("Nothing to extract") },
                )
            val video = TestLibrary(db).run { addFile(addMovie("movie", hasFile = false)) }
            val stored = store.add(video, subtitle, content.encodeToByteArray()).shouldNotBeNull()
            store.findFile(stored).deleteExisting()
            store.findTracks(video).keys.shouldBeEmpty()
            store.findStored(video, subtitle) shouldBe null
            store.add(video, subtitle, content.encodeToByteArray()).shouldNotBeNull()
            store.find(video).size shouldBe 1
            store.delete(video, "unknown") shouldBe false
            store.delete(video, store.find(video).single().id) shouldBe true
            store.find(video).shouldBeEmpty()
        }
    })
