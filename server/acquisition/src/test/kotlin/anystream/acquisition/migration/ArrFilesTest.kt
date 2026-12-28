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
package anystream.acquisition.migration

import anystream.acquisition.release.Quality
import anystream.acquisition.release.ReleaseParser
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Resolution
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

private const val WEB_1080 = 3
private const val BLURAY_1080 = 7
private const val HDTV_1080 = 9

class ArrFilesTest :
    FunSpec({
        fun read(
            fileName: String,
            quality: Int? = WEB_1080,
            sceneName: String? = null,
            downloadNames: List<String> = emptyList(),
            originalNames: List<String> = emptyList(),
            edition: String? = null,
            group: String? = null,
            revision: Int = 1,
        ): ImportedRelease =
            ArrFileInfo(
                sceneName = sceneName,
                downloadNames = downloadNames,
                originalNames = originalNames,
                fileName = fileName,
                quality = quality?.let { ArrFileQuality(ArrQuality(it), ArrRevision(revision)) },
                edition = edition,
                releaseGroup = group,
            ).readRelease(ReleaseParser(), ArrValues.RADARR)

        test("a source that no name states isn't known, whatever Radarr says") {
            read("Alien (1979).mkv").run {
                title.shouldBeNull()
                release.quality shouldBe Quality(Resolution.P1080)
            }
            read("Alien (1979).mkv", downloadNames = listOf("Alien 1979 1080p")).run {
                title shouldBe "Alien 1979 1080p"
                release.quality shouldBe Quality(Resolution.P1080)
            }
        }

        test("the first name with a source counts") {
            read(
                fileName = "Alien (1979) HDTV-720p.mkv",
                sceneName = "Alien.1979",
                downloadNames = listOf("Alien.1979.1080p.WEB-DL.x264-GROUP"),
            ).run {
                title shouldBe "Alien.1979.1080p.WEB-DL.x264-GROUP"
                release.quality shouldBe Quality(Resolution.P1080, ReleaseSource.WEB_DL)
                release.group shouldBe "GROUP"
            }
            read("Alien (1979) Bluray-1080p.mkv", quality = BLURAY_1080).run {
                title.shouldBeNull()
                release.quality shouldBe Quality(Resolution.P1080, ReleaseSource.BLURAY)
            }
        }

        test("a source that Radarr has guessed and written into the name isn't known") {
            val renamed = "Casper (1995) {tmdb-8839} [HDTV-1080p][h264].mp4"
            read(renamed, HDTV_1080, originalNames = listOf("Casper (1995).mp4", "Casper (1995)")).run {
                title.shouldBeNull()
                release.quality shouldBe Quality(Resolution.P1080)
            }
            read(renamed, HDTV_1080, sceneName = "Casper 1995", originalNames = listOf("Casper (1995).mp4")).release.quality shouldBe
                Quality(Resolution.P1080)
        }

        test("an original name can state the source, also the one of its folder") {
            val release = "Alien.1979.1080p.WEB-DL.x264-GROUP"
            for (names in listOf(listOf("$release.mkv", "Alien"), listOf("a1b2c3.mkv", release))) {
                read("Alien (1979).mkv", originalNames = names).release.run {
                    quality shouldBe Quality(Resolution.P1080, ReleaseSource.WEB_DL)
                    group shouldBe "GROUP"
                }
            }
        }

        test("a source that Radarr has guessed doesn't replace the one in the name") {
            // Radarr doesn't know these words.
            for ((word, source) in listOf("BluRayRip" to ReleaseSource.BLURAY, "WebCap" to ReleaseSource.WEB_RIP)) {
                read("Alien (1979) [HDTV-1080p].mkv", HDTV_1080, originalNames = listOf("Alien 1979 $word.mkv")).release.quality shouldBe
                    Quality(Resolution.P1080, source)
            }
        }

        test("a source that a person has corrected wins over the name") {
            read("Alien.mkv", quality = BLURAY_1080, sceneName = "Alien.1979.1080p.WEB-DL.x264-GROUP").release.quality shouldBe
                Quality(Resolution.P1080, ReleaseSource.BLURAY)
        }

        test("Radarr fills in what the name doesn't say") {
            val release = read(
                "Alien.1979.1080p.BluRay.mkv",
                BLURAY_1080,
                edition = "Director's Cut",
                group = "GROUP",
                revision = 2,
            ).release
            release.edition shouldBe "Director's Cut"
            release.group shouldBe "GROUP"
            release.revision.version shouldBe 2
        }

        test("without a quality of Radarr, only the name counts") {
            read("Alien.1979.720p.HDTV.x264-GROUP.mkv", quality = null).release.quality shouldBe Quality(Resolution.P720, ReleaseSource.TV)
            read("Alien.1979.720p.HDTV.x264-GROUP.mkv", quality = 0).release.quality shouldBe Quality(Resolution.P720, ReleaseSource.TV)
        }
    })
