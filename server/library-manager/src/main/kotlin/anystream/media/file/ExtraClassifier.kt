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
package anystream.media.file

import anystream.data.ExtraSuffix
import anystream.data.parseExtraSuffix
import anystream.models.ExtraType
import anystream.models.MediaKind
import java.nio.file.Path
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension

/**
 * What the name of a video and its folders tell besides the title.
 *
 * @property extraType null for movies and episodes.
 * @property edition the cut, two files with another one are not the same movie.
 * @property versionLabel what else the file name says about the version, but not its quality.
 */
internal data class FileLabels(
    val extraType: String? = null,
    val edition: String? = null,
    val versionLabel: String? = null,
)

/** Tells bonus files like trailers from movies and episodes, and versions of the same movie from each other. */
internal object ExtraClassifier {
    private val tvParser = TvFileNameParser()

    /** @param root the library folder that contains the [file]. */
    fun classify(
        file: Path,
        root: Path,
        mediaKind: MediaKind,
    ): FileLabels {
        if (mediaKind != MediaKind.MOVIE && mediaKind != MediaKind.TV) return FileLabels()
        return findExtraType(file, root, mediaKind)?.let { FileLabels(extraType = it.name) } ?: classifyTitle(file, root, mediaKind)
    }

    /** What the name tells about a [file] that is known to be a movie or episode. */
    fun classifyTitle(
        file: Path,
        root: Path,
        mediaKind: MediaKind,
    ): FileLabels {
        if (mediaKind != MediaKind.MOVIE && mediaKind != MediaKind.TV) return FileLabels()
        val name = file.nameWithoutExtension
        // Only a tag, other words in the folder can be about one of several files.
        val edition = taggedEdition(name) ?: taggedEdition(
            file.parent.name
                .takeIf { file.parent != root }
                .orEmpty(),
        )
        if (mediaKind == MediaKind.TV) return FileLabels(edition = edition)
        val text = textBehindYear(name)
        val foundEdition = edition ?: findEdition(text)
        return FileLabels(edition = foundEdition, versionLabel = if (foundEdition == null) versionLabel(text) else null)
    }

    /** Whether the file name itself says that it is an extra, wherever the file is. */
    fun isNamedAsExtra(
        file: Path,
        mediaKind: MediaKind,
    ): Boolean = suffixOf(file, mediaKind) != null

    /** Other names can still be titles, like "The-Interview", but no title ends with "-trailer". */
    fun isTrailer(
        file: Path,
        mediaKind: MediaKind,
    ): Boolean = suffixOf(file, mediaKind).let { it?.type == ExtraType.TRAILER && it.name.isNotBlank() }

    /** What is in front of "-trailer" and the like, empty for other names. */
    fun nameWithoutSuffix(
        file: Path,
        mediaKind: MediaKind,
    ): String = suffixOf(file, mediaKind)?.name?.trim().orEmpty()

    private fun suffixOf(
        file: Path,
        mediaKind: MediaKind,
    ): ExtraSuffix? {
        val name = file.nameWithoutExtension
        val suffix = parseExtraSuffix(name) ?: return null
        val isPartOfTitle = if (mediaKind == MediaKind.TV) {
            endsEpisodeTitle(name, suffix)
        } else {
            // Like "The Interview (2014)/The-Interview.mkv".
            file.parent?.name?.let { name.normalizedTitle() == parseReleaseName(it).title.normalizedTitle() } == true
        }
        return suffix.takeUnless { isPartOfTitle }
    }

    /**
     * Whether the end of an episode like "dark-s01e03-the-interview" belongs to its title, unlike in "Dark S01E03-interview",
     * "Dark.S01E03.1080p-sample" and "Dark - S01E03 - Past and Present-interview".
     */
    private fun endsEpisodeTitle(
        name: String,
        suffix: ExtraSuffix,
    ): Boolean {
        val behindEpisode = tvParser.textBehindFileEpisode(name) ?: return false
        val between = behindEpisode.dropLast(name.length - suffix.name.length)
        val words = between.lowercase().split(' ', '.', '_', '-').filter(String::isNotEmpty)
        val isBehindTitle = ' ' in between && name[suffix.name.length] == '-'
        return words.isNotEmpty() && words.none(::isQuality) && !isBehindTitle
    }

    /** The folder with the movie or episodes that the extra [file] belongs to, or with their folders. */
    fun parentFolder(
        file: Path,
        root: Path,
    ): Path = findExtrasFolder(file, root)?.parent ?: file.parent

    private fun findExtraType(
        file: Path,
        root: Path,
        mediaKind: MediaKind,
    ): ExtraType? {
        val suffix = suffixOf(file, mediaKind)
        // Without a folder of its own, nothing tells what a file called "trailer" belongs to.
        if (suffix != null && (suffix.name.isNotBlank() || file.parent != root)) return suffix.type
        if (mediaKind == MediaKind.TV && file.parent != root && isThemeSong(file)) return ExtraType.OTHER
        val extrasFolder = findExtrasFolder(file, root) ?: return null
        val folders = file.foldersBelow(root)
        val isTitle = when (mediaKind) {
            MediaKind.TV -> tvParser.parseEpisode(file, folders) != null
            else -> isMovieInCategory(file, folders.takeWhile { it != extrasFolder }, extrasFolder.parent)
        }
        return if (isTitle) null else folders.firstNotNullOf { extrasFolderType(it.name) }
    }

    /** Openings and endings without credits, which come with many shows. With a number they can be special episodes. */
    private fun isThemeSong(file: Path): Boolean =
        file.nameWithoutExtension.let { THEME_SONG.containsMatchIn(it) && tvParser.parseFile(it) == null }

    /** The folder next to the movie or episodes. One at the top is a category, or a show called "Extras". */
    private fun findExtrasFolder(
        file: Path,
        root: Path,
    ): Path? = file.foldersBelow(root).dropLast(1).lastOrNull { extrasFolderType(it.name) != null }

    /** Like "Animation/Shorts/Bao (2018).mkv", where nothing else is a movie. */
    private fun isMovieInCategory(
        file: Path,
        folders: List<Path>,
        parent: Path,
    ): Boolean {
        val parentName = parseReleaseName(parent.name)
        if (parentName.year != null) return false
        return (listOf(file.nameWithoutExtension) + folders.map { it.name })
            .map(::parseReleaseName)
            .any { it.year != null && !it.title.normalizedTitle().startsWith(parentName.title.normalizedTitle()) }
    }
}

private val THEME_SONG = Regex(
    """(?<![\p{L}\d])(?:nc[\s._-]?(?:op|ed)\d*|(?:creditless|textless|clean)[\s._-]+(?:op|ed|opening|ending|intro|outro)\d*|""" +
        """(?:opening|ending|end|closing|main|title)[\s._-]+(?:theme|song|credits)|theme[\s._-]+song)(?![\p{L}\d])""",
    RegexOption.IGNORE_CASE,
)
private val EDITION_TAG = Regex("""\{edition-([^{}]+)\}""", RegexOption.IGNORE_CASE)

/** Without apostrophes, in the order in which several are named. */
private val EDITIONS = listOf(
    "directors (?:cut|edition)" to "Director's Cut",
    "extended(?: (?:cut|edition|version))?" to "Extended Cut",
    "theatrical(?: (?:cut|edition|version|release))?" to "Theatrical Cut",
    "final cut" to "Final Cut",
    "ultimate (?:cut|edition)" to "Ultimate Cut",
    "special edition" to "Special Edition",
    "collectors edition" to "Collector's Edition",
    "(?:\\d+th )?anniversary edition" to "Anniversary Edition",
    "unrated(?: (?:cut|edition|version))?" to "Unrated",
    "uncut" to "Uncut",
    "redux" to "Redux",
    "imax(?: (?:enhanced|edition))?" to "IMAX",
).map { (pattern, name) -> Regex("""\b(?:$pattern)\b""") to name }

private val APOSTROPHE = Regex("""['’`´]""")
private val PUNCTUATION = Regex("""[^\p{L}\p{N}]+""")
private val LABEL = Regex("""^(?:\s*\[[^]]*]|\s*\([^)]*\))*\s+-\s+(.+)$""")

private fun taggedEdition(name: String): String? {
    val text = EDITION_TAG.find(name)?.run { groupValues[1].trim() }?.ifEmpty { null } ?: return null
    val words = text.toWords()
    return EDITIONS.firstOrNull { (pattern) -> pattern.matches(words) }?.second ?: text
}

private fun findEdition(text: String): String? {
    val words = text.toWords()
    return EDITIONS.filter { (pattern) -> words.contains(pattern) }.joinToString(" · ") { it.second }.ifEmpty { null }
}

private fun versionLabel(text: String): String? =
    LABEL
        .find(text)
        ?.run { groupValues[1] }
        ?.split(' ')
        ?.filter(String::isNotEmpty)
        ?.takeWhile { !isQuality(it.lowercase()) }
        ?.joinToString(" ")
        ?.trim(' ', '-')
        ?.ifEmpty { null }

private fun String.toWords(): String = lowercase().replace(APOSTROPHE, "").replace(PUNCTUATION, " ").trim()
