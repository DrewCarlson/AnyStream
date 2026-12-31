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

import anystream.acquisition.importing.decodeRelease
import anystream.acquisition.importing.mainVideo
import anystream.acquisition.importing.resolution
import anystream.acquisition.importing.withMeasured
import anystream.acquisition.release.Quality
import anystream.acquisition.release.QualityModifier
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Resolution
import anystream.db.ReplaceableFile
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkReleaseRow
import anystream.models.PresentFileVersion
import anystream.models.ReleaseOrigin
import anystream.models.WantedTitleRow
import anystream.models.WantedVersionId
import anystream.models.api.PresentFileInfo
import anystream.models.normalizeLanguage
import kotlin.time.Duration
import kotlin.time.Instant

/** The credits and the speed of a television are less than that. */
private const val LONGER_THAN_USUAL = 1.1

/** The codecs of discs, which nobody uses for smaller files. */
private val DISC_CODECS = setOf("vc1", "mpeg2video")
private val DISC_SOURCES = setOf(ReleaseSource.BLURAY, ReleaseSource.DVD)

/** Hardly any encode of a Blu-ray has that much, in bits per second. */
private const val REMUX_BITRATE = 20_000_000L
private const val REMUX_BITRATE_2160P = 40_000_000L

/** Files whose name is all that is known about them, and those of the programs that were there before. */
private val OWN_ORIGINS = setOf(ReleaseOrigin.FILE_NAME, ReleaseOrigin.RADARR, ReleaseOrigin.SONARR)

/** Not the official code, but the metadata has it. */
private const val CANTONESE = "cn"

/**
 * With the quality and the points that the [profile] has for it now, which can have changed since the import.
 *
 * @param versionId the version that is searched or imported.
 * @param nameOfFile what the name of a file says that the server knows nothing else about.
 * @param followed whose releases its season has.
 * @param replaceRequestedAt when a person has asked for one of the [followed] group instead. Without a group it means nothing.
 * @param ownFilesSince see [WantedTitleRow.ownFilesSince]. Only for a profile with a policy.
 * @param usualRuntime what a file of the same edition has. When nobody knows it, files of others stay.
 */
internal fun ReplaceableFile.toPresentFile(
    versionId: WantedVersionId?,
    profile: QualityProfile,
    originalLanguage: String?,
    nameOfFile: ReleaseName? = null,
    isShow: Boolean = link.mediaKind == MediaKind.TV,
    followed: FollowedGroup? = null,
    replaceRequestedAt: Instant? = null,
    ownFilesSince: Instant? = null,
    usualRuntime: Duration? = null,
): PresentFile {
    val requestedAt = replaceRequestedAt?.takeIf { followed != null }
    val duration = streams.mainVideo?.duration
    // A longer one most likely is another edition, although neither its name nor the library says so.
    val hasUsualLength = duration != null && usualRuntime != null && duration <= usualRuntime * LONGER_THAN_USUAL
    val stored = release?.release?.let(::decodeRelease)
    val read = stored ?: nameOfFile
    val ownSince = ownFilesSince?.takeIf {
        profile.policy != null && !isFromServer && hasUsualLength && read?.is3d != true && link.canBeReplacedAsOwn &&
            release.isReplaceableIn(versionId, it)
    }
    val measured = read?.quality?.withMeasured(streams.resolution)
    val quality = if (ownSince != null && measured != null && isMostLikelyRemux(measured)) {
        measured.copy(modifier = QualityModifier.REMUX)
    } else {
        measured
    }
    // A name can say nothing about the picture, and people can have corrected the edition in the library.
    val name = read?.copy(quality = quality ?: read.quality, edition = read.edition ?: link.edition)
    val followedGroup = followed?.nameFor(name?.group, findComparedSince(release?.importedAt, requestedAt))
    val isStated = stored != null && release?.origin != ReleaseOrigin.FILE_NAME
    val subject = name?.let {
        PreferenceSubject(
            release = it,
            sizeBytes = link.sizeBytes,
            originalLanguage = originalLanguage,
            runtime = duration,
            streams = streams,
            isShow = isShow,
            followedGroup = followedGroup,
            isNameIncomplete = ownSince != null && release?.origin == ReleaseOrigin.FILE_NAME,
        )
    }
    val grade = subject?.let(profile.grading::grade)
    return PresentFile(
        id = link.id,
        items = titleIds,
        isBound = release.isReplaceableIn(versionId, ownSince),
        release = name,
        tier = if (grade == null) release?.tier else grade.tier,
        // What was measured says enough for a policy.
        points = grade?.points?.takeIf { isStated || grade.score != null },
        importedAt = release?.importedAt,
        name = link.fileName,
        path = link.filePath,
        sizeBytes = link.sizeBytes,
        modifiedAt = link.modifiedAt,
        score = grade?.score,
        replaceRequestedAt = requestedAt,
        followedGroup = followedGroup,
        ownSince = ownSince,
        chosenBy = chosenBy,
    )
}

/** People often only write "BluRay" into the name of a file that has the untouched video of the disc. */
private fun ReplaceableFile.isMostLikelyRemux(quality: Quality): Boolean {
    if (quality.source !in DISC_SOURCES || quality.modifier != QualityModifier.NONE) return false
    val video = streams.mainVideo ?: return false
    if (video.codecName in DISC_CODECS) return true
    val seconds = video.duration?.inWholeSeconds?.takeIf { it > 0 } ?: return false
    val bitrate = (link.sizeBytes ?: return false) * 8 / seconds
    return bitrate >= if (quality.resolution == Resolution.P2160) REMUX_BITRATE_2160P else REMUX_BITRATE
}

/**
 * Whether the server has put the file there itself. That is forgotten once a scan finds another file at its path, and all others
 * belong to somebody else.
 */
internal val ReplaceableFile.isFromServer: Boolean get() = release.isFromServer

internal val MediaLinkReleaseRow?.isFromServer: Boolean get() = this?.origin == ReleaseOrigin.IMPORTED

/**
 * Since when files of this title are replaced that the server hasn't downloaded, null when they aren't. Always read it again before
 * a file goes, as a person can have turned it off since.
 */
internal val WantedTitleRow.ownFilesSince: Instant? get() = replacesOwnFilesAt.takeIf { replacesOwnFiles == true }

/**
 * Whether a file with this release may be replaced in the version without asking anybody. Files that nobody has stored anything about
 * never are, and neither are those of a download that can still be there.
 */
internal fun MediaLinkReleaseRow?.isReplaceableIn(
    versionId: WantedVersionId?,
    ownFilesSince: Instant?,
): Boolean =
    this != null && versionId != null && this.versionId == versionId &&
        (isFromServer || (ownFilesSince != null && origin in OWN_ORIGINS))

/**
 * Not when somebody has chosen the file instead of one from the server, or when nobody could tell at the import whether it's still
 * the same one.
 */
internal val MediaLink.canBeReplacedAsOwn: Boolean get() = exchangedAt == null && sizeBytes != null && modifiedAt != null

internal val MediaLink.fileName: String get() = filePath.orEmpty().replace('\\', '/').substringAfterLast('/')

/** Whether it's still the very file. Never without its size or time, as it can be any then. */
internal fun PresentFileVersion.isSameAs(link: MediaLink): Boolean =
    id == link.id && path != null && path == link.filePath && hasVersion(link.sizeBytes, link.modifiedAt)

internal fun PresentFileVersion.isSameAs(file: PresentFile): Boolean =
    id == file.id && path != null && path == file.path && hasVersion(file.sizeBytes, file.modifiedAt)

private fun PresentFileVersion.hasVersion(
    size: Long?,
    time: Long?,
): Boolean = sizeBytes != null && modifiedAt != null && sizeBytes == size && modifiedAt == time

/** The same for a file that a person was shown. */
internal fun PresentFileInfo.isSameAs(link: MediaLink): Boolean =
    id == link.id && name == link.fileName && hasVersion(link.sizeBytes, link.modifiedAt)

internal fun PresentFileInfo.isSameAs(file: PresentFile): Boolean =
    id == file.id && name == file.name && hasVersion(file.sizeBytes, file.modifiedAt)

private fun PresentFileInfo.hasVersion(
    size: Long?,
    time: Long?,
): Boolean = sizeBytes != null && modifiedAt != null && sizeBytes == size && modifiedAt == time

/** Of a file or download, for which it doesn't matter anymore what its site has said. */
internal fun QualityProfile.countPoints(
    release: ReleaseName,
    sizeBytes: Long?,
    originalLanguage: String?,
): Int = checkPreferences(PreferenceSubject(release, sizeBytes, originalLanguage = originalLanguage)).points

/** An ISO 639-2/T code, null when the metadata doesn't know it. */
internal fun toLanguage(code: String?): String? = normalizeLanguage(if (code == CANTONESE) "zh" else code)
