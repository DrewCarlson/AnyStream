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

import anystream.db.EpisodeNumber
import anystream.db.MetadataDao
import anystream.db.ShowOrderDao
import anystream.models.MediaLink
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.api.OnlineSubtitle
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk

class SubtitleServiceTest :
    FunSpec({
        val exact = OnlineSubtitle("test", "exact", "eng", isExactMatch = true)
        val similar = OnlineSubtitle("test", "similar", "eng")

        fun title(
            type: MediaType,
            showId: MetadataId? = null,
        ) = mockk<Metadata>(relaxed = true) {
            every { mediaType } returns type
            every { rootId } returns showId
            every { firstAvailableAt } returns null
        }

        /** What is found for a file of [metadata]. */
        suspend fun findSubtitles(
            metadata: Metadata,
            number: EpisodeNumber?,
            onlyCertain: Boolean,
        ): List<OnlineSubtitle> {
            val service = SubtitleService(
                providers = mockk { coEvery { search(any()) } returns listOf(similar, exact) },
                store = mockk(),
                metadataDao = mockk<MetadataDao> {
                    coEvery { find(MetadataId("title")) } returns metadata
                    coEvery { find(MetadataId("show")) } returns title(MediaType.TV_SHOW)
                },
                showOrderDao = mockk<ShowOrderDao> { coEvery { findDefaultNumber(any()) } returns number },
                trackPreferencesDao = mockk(),
                streamService = mockk(),
                fs = mockk(),
            )
            val file = mockk<MediaLink>(relaxed = true) {
                every { metadataId } returns MetadataId("title")
                every { filePath } returns null
            }
            return service.search(file, "eng", onlyCertain)
        }

        test("an episode without a number only gets what was made for its file when nobody checks it") {
            val episode = title(MediaType.TV_EPISODE, MetadataId("show"))
            findSubtitles(episode, number = null, onlyCertain = true) shouldBe listOf(exact)
            findSubtitles(episode, number = null, onlyCertain = false) shouldBe listOf(similar, exact)
            findSubtitles(episode, EpisodeNumber(1, 2), onlyCertain = true) shouldBe listOf(similar, exact)
        }

        test("nothing is left out for movies") {
            findSubtitles(title(MediaType.MOVIE), number = null, onlyCertain = true) shouldBe listOf(similar, exact)
        }
    })
