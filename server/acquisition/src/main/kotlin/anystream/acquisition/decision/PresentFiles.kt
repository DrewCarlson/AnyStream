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
import anystream.models.ReleaseOrigin
import anystream.models.WantedVersionId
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
        isBound = versionId != null && release?.versionId == versionId,
        release = name,
        tier = if (name == null) release?.tier else profile.tierOf(name.quality),
        points = name
            ?.takeIf { stored != null && release?.origin != ReleaseOrigin.FILE_NAME }
            ?.let { profile.countPoints(it, link.sizeBytes, originalLanguage) },
        importedAt = release?.importedAt,
        name = link.filePath
            .orEmpty()
            .replace('\\', '/')
            .substringAfterLast('/'),
    )
}

/** Of a file or download, for which it doesn't matter anymore what its site has said. */
internal fun QualityProfile.countPoints(
    release: ReleaseName,
    sizeBytes: Long?,
    originalLanguage: String?,
): Int = checkPreferences(PreferenceSubject(release, sizeBytes, originalLanguage = originalLanguage)).points

/** An ISO 639-2/T code, null when the metadata doesn't know it. */
internal fun toLanguage(code: String?): String? = normalizeLanguage(if (code == CANTONESE) "zh" else code)
