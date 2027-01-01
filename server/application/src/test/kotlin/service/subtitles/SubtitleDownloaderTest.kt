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
package anystream.service.subtitles

import anystream.db.DownloadedSubtitleDao
import anystream.db.MediaLinkDao
import anystream.db.SettingsDao
import anystream.db.TestLibrary
import anystream.db.bindTestDatabase
import anystream.models.ContentAccess
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.api.OnlineSubtitle
import anystream.service.stream.StreamService
import anystream.settings.ServerSettings
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.ints.shouldBeExactly
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk

class SubtitleDownloaderTest :
    FunSpec({
        val db by bindTestDatabase()

        class Fixture(
            var languages: String = "en, German",
        ) {
            val library = TestLibrary(db)
            val searches = mutableListOf<Pair<MediaLinkId, String>>()
            val downloads = mutableListOf<Pair<MediaLinkId, String>>()
            var limit = Int.MAX_VALUE
            val streamService = mockk<StreamService> { coEvery { hasSubtitles(any(), any()) } returns false }
            private val service = mockk<SubtitleService> {
                // Nobody checks what is downloaded.
                coEvery { search(any(), any(), onlyCertain = true) } answers {
                    val language = arg<String>(1)
                    searches.add(arg<MediaLink>(0).id to language)
                    listOf(
                        OnlineSubtitle("test", "machine", language, isMachineTranslated = true),
                        OnlineSubtitle("test", "good", language),
                    )
                }
                coEvery { download(any(), any()) } answers {
                    if (downloads.size == limit) throw SubtitleProviderException("The limit is reached", isLimit = true)
                    val subtitle = arg<OnlineSubtitle>(1)
                    downloads.add(MediaLinkId(arg<Any>(0).toString()) to subtitle.fileId + "-" + subtitle.language)
                    mockk()
                }
            }
            val downloader = SubtitleDownloader(
                service = service,
                store = mockk(relaxed = true),
                dao = DownloadedSubtitleDao(db),
                settings = mockk<SettingsDao> {
                    coEvery { get(ServerSettings.SubtitleLanguages) } answers
                        { checkNotNull(ServerSettings.SubtitleLanguages.read(languages)) }
                },
                streamService = streamService,
            )

            suspend fun addVideo(
                id: String,
                state: String = "READY",
                createdAt: String? = null,
            ): MediaLinkId {
                val video = MediaLinkDao(db).findByMetadataId(library.addMovie(id), ContentAccess.All).single().id
                db.execute("UPDATE media_link SET lifecycle_state = ? WHERE id = ?", state, video.value)
                createdAt?.let { db.execute("UPDATE media_link SET created_at = ? WHERE id = ?", it, video.value) }
                return video
            }
        }

        test("new videos get the best subtitle of each language once") {
            val fixture = Fixture()
            val video = fixture.addVideo("new")
            fixture.addVideo("old", createdAt = "2020-01-01T00:00:00Z")
            fixture.addVideo("unknown", state = "NEW")
            fixture.downloader.tick()
            fixture.downloads shouldContainExactlyInAnyOrder listOf(video to "good-eng", video to "good-deu")
            fixture.searches.clear()
            fixture.downloader.tick()
            fixture.searches.shouldBeEmpty()
        }

        test("nothing is searched when it is turned off or there are subtitles") {
            val fixture = Fixture(languages = "")
            fixture.addVideo("new")
            fixture.downloader.tick()
            fixture.languages = "en"
            coEvery { fixture.streamService.hasSubtitles(any(), any()) } returns true
            fixture.downloader.tick()
            fixture.searches.shouldBeEmpty()
            // The file isn't read again.
            fixture.downloader.tick()
            coVerify(exactly = 1) { fixture.streamService.hasSubtitles(any(), any()) }
        }

        test("the limit of the provider ends the search until the next time") {
            val fixture = Fixture(languages = "en")
            val videos = listOf(fixture.addVideo("one"), fixture.addVideo("two"), fixture.addVideo("three"))
            fixture.limit = 1
            var downloaded = 0
            shouldThrow<SubtitleProviderException> { fixture.downloader.tick { downloaded++ } }
            downloaded shouldBeExactly 1
            fixture.searches.size shouldBeExactly 2
            fixture.limit = 10
            fixture.downloader.tick()
            fixture.downloads.map { it.first } shouldContainExactlyInAnyOrder videos
        }
    })
