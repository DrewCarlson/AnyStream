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
import anystream.models.api.PolicyMissing
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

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
    modifiedAt = 1_000,
)

/** Nothing else is known about the file. */
private val LENGTH = video(codec = "unknown", pixFmt = null, transfer = null).copy(width = null, height = null, duration = 90.minutes)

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

        context("a file that the server hasn't downloaded") {
            val policy = policyOf(
                item(PolicyType.PICTURE, "1080p", "720p", missing = PolicyMissing.REPLACE_LATER),
                item(PolicyType.LANGUAGE, "original+server", "original", missing = PolicyMissing.REPLACE_LATER),
                item(PolicyType.GROUP, "FOX", missing = PolicyMissing.REPLACE_LATER),
                item(PolicyType.GROUP_BEFORE, "same", "other", missing = PolicyMissing.REPLACE_LATER),
                item(PolicyType.CODEC, "hevc", "h264", missing = PolicyMissing.REPLACE_LATER),
                item(PolicyType.HDR, "dv", "hdr10", "none", missing = PolicyMissing.REPLACE_LATER),
                item(PolicyType.SPEAKERS, "5.1", "stereo", missing = PolicyMissing.REPLACE_LATER),
                item(PolicyType.AUDIO, "atmos", "small", missing = PolicyMissing.REPLACE_LATER),
                item(PolicyType.SERVICE, "AMZN", missing = PolicyMissing.REPLACE_LATER),
                item(PolicyType.WORDS, "internal", missing = PolicyMissing.REPLACE_LATER),
                item(PolicyType.SUBTITLES, "eng", missing = PolicyMissing.REPLACE_LATER),
            )

            fun own(
                fileName: String = "Movie.2024.1080p.WEB-DL",
                origin: ReleaseOrigin = ReleaseOrigin.FILE_NAME,
                streams: List<StreamEncoding> = listOf(LENGTH),
                since: Instant? = now,
                profile: QualityProfile = policy,
                usualRuntime: Duration? = 90.minutes,
                ofVersion: WantedVersionId? = versionId,
                link: MediaLink = LINK,
            ): PresentFile {
                val release = MediaLinkReleaseRow(link.id, versionId, origin = origin, release = nameOf(fileName).encode())
                return ReplaceableFile(link, setOf(movieId), release, streams).toPresentFile(
                    versionId = ofVersion,
                    profile = profile,
                    originalLanguage = "fra",
                    isShow = true,
                    followed = FollowedGroup("FOX", now - 1.days),
                    ownFilesSince = since,
                    usualRuntime = usualRuntime,
                )
            }

            /** The items of which it can have the best choice. */
            fun PresentFile.possiblyBest() =
                score!!
                    .parts
                    .filter { it.possiblePlace == 0 }
                    .map { it.item.type }
                    .toSet()

            test("counts from when the title has allowed to replace it") {
                own("Movie.2024.720p.WEB-DL").run {
                    isBound shouldBe true
                    ownSince shouldBe now
                    comparedSince shouldBe now
                    importedAt.shouldBeNull()
                    policy.grading.isFinished(this, comparedSince, now + 29.days) shouldBe false
                    policy.grading.isFinished(this, comparedSince, now + 30.days) shouldBe true
                }
                val saved = policy.withPolicy(policy.policy!!, savedAt = now + 1.days)
                own("Movie.2024.720p.WEB-DL", profile = saved).run {
                    saved.grading.isFinished(this, comparedSince, now + 2.days) shouldBe
                        true
                }
            }

            test("belongs to nobody without that, a policy, its version or a known origin") {
                val files = listOf(
                    own(since = null),
                    own(profile = profile),
                    own(ofVersion = WantedVersionId("other")),
                    own(ofVersion = null),
                    own(origin = ReleaseOrigin.PRESENT),
                    own(streams = listOf(video().copy(duration = 100.minutes))),
                    // It can be another edition when nobody knows how long it is or should be.
                    own(streams = emptyList()),
                    own(streams = listOf(video())),
                    own(usualRuntime = null),
                    own("Movie.2024.3D.1080p.BluRay.x264"),
                    own(link = LINK.copy(exchangedAt = 1_000)),
                    own(link = LINK.copy(sizeBytes = null)),
                    own(link = LINK.copy(modifiedAt = null)),
                )
                for (file in files) {
                    file.isBound shouldBe false
                    file.ownSince.shouldBeNull()
                }
                own(streams = listOf(video().copy(duration = 98.minutes))).isBound shouldBe true
                own(
                    origin = ReleaseOrigin.IMPORTED,
                    streams = listOf(video().copy(duration = 100.minutes)),
                    link = LINK.copy(exchangedAt = 1_000),
                ).run {
                    isBound shouldBe true
                    ownSince.shouldBeNull()
                }
            }

            test("can have everything that its name doesn't mention") {
                val all = policy.policy!!
                    .items
                    .map { it.type }
                    .toSet()
                own().possiblyBest() shouldBe all
                // The name of a release would say it.
                val ofReleases = setOf(PolicyType.PICTURE, PolicyType.GROUP_BEFORE, PolicyType.CODEC, PolicyType.SPEAKERS) +
                    setOf(PolicyType.AUDIO, PolicyType.SERVICE, PolicyType.SUBTITLES)
                own(origin = ReleaseOrigin.IMPORTED, streams = emptyList()).possiblyBest() shouldBe ofReleases
                own(origin = ReleaseOrigin.RADARR).possiblyBest() shouldBe ofReleases - PolicyType.SUBTITLES
            }

            test("has what its name mentions, and can still have more") {
                own("Movie.2024.FRENCH.720p.AMZN.WEB-DL.DDP2.0.HDR10.x264-OWL").possiblyBest() shouldBe
                    setOf(
                        PolicyType.LANGUAGE,
                        PolicyType.GROUP_BEFORE,
                        PolicyType.HDR,
                        PolicyType.AUDIO,
                        PolicyType.SERVICE,
                        PolicyType.WORDS,
                        PolicyType.SUBTITLES,
                    )
            }

            test("has nothing else than what was measured in it") {
                val streams = listOf(video().copy(duration = 90.minutes), sound("fre", codec = "aac", channels = 2, profile = "LC"))
                own(streams = streams).possiblyBest() shouldBe
                    setOf(
                        PolicyType.PICTURE,
                        PolicyType.GROUP,
                        PolicyType.GROUP_BEFORE,
                        PolicyType.SERVICE,
                        PolicyType.WORDS,
                        PolicyType.SUBTITLES,
                    )
            }

            test("is most likely the untouched video of a disc when it's as large, whatever its name says") {
                val small = policyOf(
                    item(PolicyType.PICTURE, "2160p", "1080p", "sd", missing = PolicyMissing.REPLACE_LATER),
                    item(PolicyType.CODEC, "av1", "hevc", "h264", missing = PolicyMissing.REPLACE_LATER),
                )

                /** Whether an encode in AV1 with the same resolution can take its place. */
                fun isReplaced(
                    name: String,
                    codec: String,
                    megabits: Int,
                    height: Int = 1080,
                    origin: ReleaseOrigin = ReleaseOrigin.FILE_NAME,
                ): Boolean {
                    val file = own(
                        fileName = name,
                        origin = origin,
                        streams = listOf(video(codec, height).copy(duration = 90.minutes)),
                        profile = small,
                        link = LINK.copy(sizeBytes = megabits * 1_000_000L * 90 * 60 / 8),
                    )
                    val new = if (height < 720) "Movie.2024.DVDRip.AV1-NEW" else "Movie.2024.${height}p.WEB-DL.AV1-NEW"
                    val grade = small.grading.grade(subject(new, "fra", isShow = true))
                    val reasons = file.refusalsFor(Replacement(nameOf(new), grade, setOf(movieId)), small, now).map { it.reason }
                    if (reasons.isNotEmpty()) reasons shouldContainExactly listOf(RefusalReason.FILE_AS_GOOD)
                    return reasons.isEmpty()
                }
                isReplaced("Movie.2024.1080p.BluRay", "h264", megabits = 8) shouldBe true
                isReplaced("Movie.2024.1080p.BluRay", "h264", megabits = 30) shouldBe false
                isReplaced("Movie.2024.1080p.BluRay", "h264", megabits = 30, origin = ReleaseOrigin.RADARR) shouldBe false
                isReplaced("Movie.2024.1080p.BluRay", "vc1", megabits = 8) shouldBe false
                isReplaced("Movie.2024.2160p.BluRay", "hevc", megabits = 25, height = 2160) shouldBe true
                isReplaced("Movie.2024.2160p.BluRay", "hevc", megabits = 60, height = 2160) shouldBe false
                isReplaced("Movie.2024.DVD", "mpeg2video", megabits = 5, height = 480) shouldBe false
                isReplaced("Movie.2024.DVD", "h264", megabits = 2, height = 480) shouldBe true
                isReplaced("Movie.2024.1080p.WEB-DL", "h264", megabits = 30) shouldBe true
            }

            test("isn't replaced for something that nobody knows, and never by a mere correction") {
                fun refusalsOf(
                    old: String,
                    new: String,
                ): List<RefusalReason?> {
                    val grade = policy.grading.grade(subject(new, "fra", isShow = true, followedGroup = "FOX"))
                    return own(old).refusalsFor(Replacement(nameOf(new), grade, setOf(movieId)), policy, now).map { it.reason }
                }
                refusalsOf("Movie.2024.1080p.WEB-DL", "Movie.2024.1080p.WEB-DL.DUAL.DDP5.1.Atmos.HDR10.x265-FOX") shouldContain
                    RefusalReason.FILE_AS_GOOD
                refusalsOf("Movie.2024.1080p.WEB-DL.x264-FOX", "Movie.2024.REPACK.1080p.WEB-DL.x264-FOX") shouldContain
                    RefusalReason.FILE_AS_GOOD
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

        test("an upright video has the resolution of the same picture on its side") {
            val stored = file { it.copy(release = name.copy(quality = Quality(source = ReleaseSource.WEB_DL)).encode()) }
            val sizes = listOf((1080 to 1920) to Resolution.P1080, (720 to 1280) to Resolution.P720, (480 to 848) to Resolution.P480)
            for ((size, resolution) in sizes) {
                val present = ReplaceableFile(stored.link, stored.titleIds, stored.release, listOf(measured(size.first, size.second)))
                present
                    .toPresentFile(versionId, profile, "eng")
                    .release
                    ?.quality
                    ?.resolution shouldBe resolution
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
