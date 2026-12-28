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

/** How the program writes the qualities that it guesses into names. Releases write them in another way. */
private val OWN_GUESS = Regex("""\b(?:HDTV-(?:480|720|1080|2160)p|SDTV|Raw-HD|DVD)\b""")
private val OWN_BLURAY = Regex("""\bBluray-\d{3,4}p\b""")
private val NO_WORD = Regex("""[\W_]+""")
private val SOURCE_WORD = Regex("""\b(?:web|web-?(?:dl|rip)|dvd|blu-?ray|bd|remux|[hs]dtv|tv)\b""", RegexOption.IGNORE_CASE)

@Serializable
class ArrFileQuality(
    val quality: ArrQuality,
    val revision: ArrRevision = ArrRevision(),
)

@Serializable
class ArrRevision(
    val version: Int = 1,
    val real: Int = 0,
    val isRepack: Boolean = false,
)

/** What the program knows about a file. */
class ArrFileInfo(
    /** Of the release, when the program has kept it. */
    val sceneName: String?,
    /** Names of the download that the file came from. */
    val downloadNames: List<String>,
    /** The names of the file and its folder before the program renamed them. Empty when it doesn't know them. */
    val originalNames: List<String> = emptyList(),
    val fileName: String,
    val quality: ArrFileQuality?,
    val edition: String?,
    val releaseGroup: String?,
    /** Of the movie or the show, and of the episodes in the file. A word in them can look like a source. */
    val titles: List<String> = emptyList(),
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
 *
 * @param values say which sources the program can have guessed.
 */
fun ArrFileInfo.readRelease(
    parser: ReleaseParser,
    values: ArrValues,
): ImportedRelease {
    val titles = listOfNotNull(sceneName) + downloadNames
    val isPresentNameNeeded = originalNames.isEmpty() && (titles.isEmpty() || !values.checksOwnNames)
    val fileNames = if (isPresentNameNeeded) listOf(fileName) else originalNames
    val names = titles.map { withoutTitleWords(it, parser.parse(it) ?: parser.parseFile(it), parser) } +
        fileNames.map { withoutTitleWords(it, parser.parseFile(it), parser) }
    val stated = names
        .filterIndexed { index, name ->
            val file = fileNames.getOrNull(index - titles.size)
            val isOwnGuess = file != null && values.checksOwnNames && isOwnGuess(file, name.quality.source, isPresentNameNeeded)
            name.quality.source != null && !isOwnGuess
        }.firstOrNull()
    val name = stated ?: names.first()
    val known = quality?.quality?.id?.let(values::findQuality)
    val revision = quality?.revision?.let { Revision(it.version, it.real, it.isRepack) } ?: Revision()
    return ImportedRelease(
        title = titles.getOrNull(names.indexOf(name)) ?: titles.firstOrNull(),
        release = name.copy(
            quality = when {
                known == null -> {
                    if (stated == null && name.quality.source != null) Quality(name.quality.resolution) else name.quality
                }

                stated == null -> {
                    if (canBeGuessed(known, values)) Quality(known.resolution ?: name.quality.resolution) else known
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

/** The source that is left when the titles aren't there, as "A Tangled Web" says nothing about it. */
private fun ArrFileInfo.withoutTitleWords(
    text: String,
    name: ReleaseName,
    parser: ReleaseParser,
): ReleaseName {
    val misleading = titles.filter(SOURCE_WORD::containsMatchIn)
    if (misleading.isEmpty() || name.quality.source == null) return name
    val rest = misleading.fold(text) { left, title ->
        val words = title.split(NO_WORD).filter { it.isNotEmpty() }
        Regex(words.joinToString("""[\W_]+""", """\b""", """\b""") { Regex.escape(it) }, RegexOption.IGNORE_CASE).replace(left, " ")
    }
    return name.copy(quality = parser.parseFile(rest).quality.copy(resolution = name.quality.resolution))
}

/** Whether the program can have made it up from the resolution, the extension or a word in a title. */
private fun ArrFileInfo.canBeGuessed(
    quality: Quality,
    values: ArrValues,
): Boolean =
    quality.source in values.guessedSources ||
        (quality.source == ReleaseSource.BLURAY && quality.modifier == QualityModifier.NONE && isTransportStream(fileName)) ||
        titles.any(SOURCE_WORD::containsMatchIn)

/** Whether the program has only written its guess into the name of the [file]. */
private fun isOwnGuess(
    file: String,
    source: ReleaseSource?,
    isPresentName: Boolean,
): Boolean =
    (isPresentName && (source == ReleaseSource.TV || source == ReleaseSource.DVD)) ||
        OWN_GUESS.containsMatchIn(file) ||
        (isTransportStream(file) && OWN_BLURAY.containsMatchIn(file))

private fun isTransportStream(file: String): Boolean = file.endsWith(".m2ts", ignoreCase = true)

/** @param originalLanguage an ISO 639-2/T code. */
fun ImportedRelease.toRow(
    mediaLinkId: MediaLinkId,
    versionId: WantedVersionId,
    origin: ReleaseOrigin,
    profile: QualityProfile,
    originalLanguage: String?,
    sizeBytes: Long,
    importedAt: Instant?,
): MediaLinkReleaseRow =
    MediaLinkReleaseRow(
        mediaLinkId = mediaLinkId,
        versionId = versionId,
        releaseTitle = title,
        origin = origin,
        release = json.encodeToString(release),
        tier = profile.tierOf(release.quality),
        points = profile.countPoints(release, sizeBytes, originalLanguage),
        importedAt = importedAt,
    )
