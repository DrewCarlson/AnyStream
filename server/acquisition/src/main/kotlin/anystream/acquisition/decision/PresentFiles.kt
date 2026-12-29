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
import anystream.acquisition.importing.resolution
import anystream.acquisition.importing.withMeasured
import anystream.acquisition.release.ReleaseName
import anystream.db.ReplaceableFile
import anystream.models.MediaLink
import anystream.models.MediaLinkReleaseRow
import anystream.models.PresentFileVersion
import anystream.models.ReleaseOrigin
import anystream.models.WantedVersionId
import anystream.models.api.PresentFileInfo
import anystream.models.normalizeLanguage

/** Not the official code, but the metadata has it. */
private const val CANTONESE = "cn"

/**
 * With the quality and the points that the [profile] has for it now, which can have changed since the import.
 *
 * @param versionId the version that is searched or imported.
 * @param nameOfFile what the name of a file says that the server knows nothing else about.
 */
internal fun ReplaceableFile.toPresentFile(
    versionId: WantedVersionId?,
    profile: QualityProfile,
    originalLanguage: String?,
    nameOfFile: ReleaseName? = null,
): PresentFile {
    val stored = release?.release?.let(::decodeRelease)
    val read = stored ?: nameOfFile
    // A name can say nothing about the picture, and people can have corrected the edition in the library.
    val name = read?.copy(quality = read.quality.withMeasured(streams.resolution), edition = read.edition ?: link.edition)
    return PresentFile(
        id = link.id,
        items = titleIds,
        isBound = versionId != null && release?.versionId == versionId && isFromServer,
        release = name,
        tier = if (name == null) release?.tier else profile.tierOf(name.quality),
        points = name
            ?.takeIf { stored != null && release?.origin != ReleaseOrigin.FILE_NAME }
            ?.let { profile.countPoints(it, link.sizeBytes, originalLanguage) },
        importedAt = release?.importedAt,
        name = link.fileName,
        path = link.filePath,
        sizeBytes = link.sizeBytes,
        modifiedAt = link.modifiedAt,
    )
}

/**
 * Whether the server has put the file there itself. That is forgotten once a scan finds another file at its path, and all others
 * belong to somebody else.
 */
internal val ReplaceableFile.isFromServer: Boolean get() = release.isFromServer

internal val MediaLinkReleaseRow?.isFromServer: Boolean get() = this?.origin == ReleaseOrigin.IMPORTED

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
