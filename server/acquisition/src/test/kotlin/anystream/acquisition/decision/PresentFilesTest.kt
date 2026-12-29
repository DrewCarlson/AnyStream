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
package anystream.acquisition.decision

import anystream.acquisition.importing.encode
import anystream.acquisition.release.Quality
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Resolution
import anystream.db.ReplaceableFile
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MediaLinkType
import anystream.models.RefusalReason
import anystream.models.ReleaseOrigin
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingId
import anystream.models.StreamEncodingType
import anystream.models.WantedVersionId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

private val LINK = MediaLink(
    id = MediaLinkId("file"),
    metadataId = movieId,
    directoryId = DirectoryId("directory"),
    createdAt = now,
    updatedAt = now,
    mediaKind = MediaKind.MOVIE,
    type = MediaLinkType.LOCAL,
    filePath = "/movies/Movie (2024).mkv",
    descriptor = Descriptor.VIDEO,
    sizeBytes = 5 * GB,
)

class PresentFilesTest :
    FunSpec({
        val versionId = WantedVersionId("version")
        val name = ReleaseName(name = "Movie.2024.1080p.WEB-DL.x264-GROUP", quality = web1080, group = "GROUP")

        fun ofGroup(points: Int) =
            Preference(conditions = listOf(PreferenceCondition.OfGroup("GROUP")), effect = PreferenceEffect.PREFER, points = points)

        fun file(change: (MediaLinkReleaseRow) -> MediaLinkReleaseRow = { it }) =
            ReplaceableFile(
                link = LINK,
                titleIds = setOf(movieId),
                release = change(
                    MediaLinkReleaseRow(
                        mediaLinkId = LINK.id,
                        versionId = versionId,
                        origin = ReleaseOrigin.IMPORTED,
                        release = name.encode(),
                        tier = 3,
                        points = 500,
                    ),
                ),
            )

        test("quality and points are those of the present profile") {
            val prefers = profile.copy(preferences = listOf(ofGroup(30)))
            file().toPresentFile(versionId, prefers, "eng").run {
                tier shouldBe prefers.tierOf(web1080)
                points shouldBe 30
                isBound shouldBe true
            }
            file().toPresentFile(versionId, profile, "eng").points shouldBe 0
            file().toPresentFile(WantedVersionId("other"), profile, "eng").isBound shouldBe false
            file().toPresentFile(null, profile, "eng").isBound shouldBe false
            for (origin in ReleaseOrigin.entries - ReleaseOrigin.IMPORTED) {
                file { it.copy(origin = origin) }.toPresentFile(versionId, profile, "eng").isBound shouldBe false
            }
        }

        test("the size of the file counts") {
            val small = Preference(
                conditions = listOf(PreferenceCondition.OfSize(minimumBytes = 0, maximumBytes = 10 * GB)),
                effect = PreferenceEffect.PREFER,
                points = 40,
            )
            file().toPresentFile(versionId, profile.copy(preferences = listOf(small)), null).points shouldBe 40
        }

        test("without its release, the points of a file aren't known") {
            file { it.copy(origin = ReleaseOrigin.FILE_NAME) }.toPresentFile(versionId, profile, null).run {
                tier shouldBe profile.tierOf(web1080)
                points shouldBe null
            }
            file { it.copy(release = null) }.toPresentFile(versionId, profile, null).run {
                tier shouldBe 3
                points shouldBe null
            }
            ReplaceableFile(LINK, setOf(movieId), release = null).toPresentFile(versionId, profile, null, name).run {
                release shouldBe name
                points shouldBe null
                isBound shouldBe false
            }
        }

        test("only the tiers are compared when the points aren't known") {
            fun replace(quality: Quality) = Replacement(name.copy(quality = quality), profile.tierOf(quality), points = 500, setOf(movieId))
            val wants = profile.copy(targetPoints = 1_000)
            presentFile(quality = web720, points = null).refusalsFor(replace(web720), wants, now).map { it.reason } shouldContainExactly
                listOf(RefusalReason.FILE_AS_GOOD)
            presentFile(quality = web720, points = null).refusalsFor(replace(web1080), wants, now).shouldBeEmpty()
            wants.isTargetReached(profile.tierOf(web1080), points = null) shouldBe true
            wants.isTargetReached(profile.tierOf(web1080), points = 999) shouldBe false
            wants.isTargetReached(profile.tierOf(Quality(Resolution.P2160)), points = null) shouldBe false
        }

        fun measured(
            width: Int,
            height: Int,
        ) = StreamEncoding(
            id = StreamEncodingId("video"),
            codecName = "h264",
            width = width,
            height = height,
            type = StreamEncodingType.VIDEO,
            mediaLinkId = LINK.id,
            default = true,
        )

        fun ReplaceableFile.refusals(new: Quality): List<RefusalReason?> =
            toPresentFile(versionId, profile, "eng")
                .refusalsFor(Replacement(name.copy(quality = new), profile.tierOf(new), points = 500, setOf(movieId)), profile, now)
                .map { it.reason }

        test("what was measured in a file counts, as its name can say nothing or something wrong") {
            val uhd = measured(3840, 1600)
            for (quality in listOf(Quality(source = ReleaseSource.WEB_DL), web720)) {
                val stored = file { it.copy(release = name.copy(quality = quality).encode()) }
                val present = ReplaceableFile(stored.link, stored.titleIds, stored.release, listOf(uhd))
                present.toPresentFile(versionId, profile, "eng").release?.quality shouldBe quality.copy(resolution = Resolution.P2160)
                present.refusals(web1080) shouldContain RefusalReason.FILE_AS_GOOD
            }
        }

        test("a file whose resolution nobody knows stays, except when its source always has the same") {
            fun fileOf(quality: Quality) = file { it.copy(release = name.copy(quality = quality).encode()) }
            for (source in listOf(ReleaseSource.TV, ReleaseSource.WEB_RIP, ReleaseSource.WEB_DL, ReleaseSource.BLURAY)) {
                fileOf(Quality(source = source)).refusals(web1080) shouldContainExactly listOf(RefusalReason.FILE_SOURCE_UNKNOWN)
            }
            for (source in listOf(ReleaseSource.CAM, ReleaseSource.REGIONAL, ReleaseSource.DVD)) {
                fileOf(Quality(source = source)).refusals(web1080).shouldBeEmpty()
            }
        }

        test("the edition that only the library knows counts as well") {
            val stored = file { it.copy(release = name.copy(quality = web720).encode()) }
            stored.refusals(web1080).shouldBeEmpty()
            ReplaceableFile(LINK.copy(edition = "Director's Cut"), stored.titleIds, stored.release).refusals(web1080) shouldContainExactly
                listOf(RefusalReason.FILE_HAS_OTHER_EDITION)
        }
    })
