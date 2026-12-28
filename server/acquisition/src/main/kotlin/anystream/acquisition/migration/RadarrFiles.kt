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

import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.countPoints
import anystream.acquisition.release.Quality
import anystream.acquisition.release.QualityModifier
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.ReleaseParser
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Revision
import anystream.json
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.ReleaseOrigin
import anystream.models.WantedVersionId
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlin.time.Instant

@Serializable
class RadarrFileQuality(
    val quality: RadarrQuality,
    val revision: RadarrRevision = RadarrRevision(),
)

@Serializable
class RadarrRevision(
    val version: Int = 1,
    val real: Int = 0,
    val isRepack: Boolean = false,
)

/** What the program knows about a file. */
class RadarrFileInfo(
    /** Of the release, when the program has kept it. */
    val sceneName: String?,
    /** Names of the download that the file came from. */
    val downloadNames: List<String>,
    /** The names of the file and its folder before the program renamed them. Empty when it doesn't know them. */
    val originalNames: List<String> = emptyList(),
    val fileName: String,
    val quality: RadarrFileQuality?,
    val edition: String?,
    val releaseGroup: String?,
)

/** @property title of the release, null when only the name of the file is known. */
class ImportedRelease(
    val title: String?,
    val release: ReleaseName,
)

/**
 * The source is only known when a name states it. Without one, the program has guessed it from the extension or the resolution, and
 * a file must not be replaced because of a guess. The program also writes its guess into the present name, so that one only counts when no
 * original name is known.
 */
fun RadarrFileInfo.readRelease(parser: ReleaseParser): ImportedRelease {
    val titles = listOfNotNull(sceneName) + downloadNames
    val names = titles.map { parser.parse(it) ?: parser.parseFile(it) } + originalNames.ifEmpty { listOf(fileName) }.map(parser::parseFile)
    val stated = names.find { it.quality.source != null }
    val name = stated ?: names.first()
    val known = quality?.quality?.exact
    val revision = quality?.revision?.let { Revision(it.version, it.real, it.isRepack) } ?: Revision()
    return ImportedRelease(
        title = titles.getOrNull(names.indexOf(name)) ?: titles.firstOrNull(),
        release = name.copy(
            quality = when {
                known == null -> {
                    name.quality
                }

                stated == null -> {
                    Quality(known.resolution ?: name.quality.resolution)
                }

                // TV is also what the program guesses for names that it doesn't understand.
                known.source == ReleaseSource.TV && known.modifier == QualityModifier.NONE && name.quality.source != ReleaseSource.TV -> {
                    name.quality.copy(resolution = known.resolution ?: name.quality.resolution)
                }

                // A person can have corrected what the name says.
                else -> {
                    known.copy(resolution = known.resolution ?: name.quality.resolution)
                }
            },
            revision = maxOf(name.revision, revision),
            edition = name.edition ?: edition?.ifBlank { null },
            group = name.group ?: releaseGroup?.ifBlank { null },
        ),
    )
}

/** @param originalLanguage an ISO 639-2/T code. */
fun ImportedRelease.toRow(
    mediaLinkId: MediaLinkId,
    versionId: WantedVersionId,
    profile: QualityProfile,
    originalLanguage: String?,
    sizeBytes: Long,
    importedAt: Instant?,
): MediaLinkReleaseRow =
    MediaLinkReleaseRow(
        mediaLinkId = mediaLinkId,
        versionId = versionId,
        releaseTitle = title,
        origin = ReleaseOrigin.RADARR,
        release = json.encodeToString(release),
        tier = profile.tierOf(release.quality),
        points = profile.countPoints(release, sizeBytes, originalLanguage),
        importedAt = importedAt,
    )
