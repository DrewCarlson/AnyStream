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
package anystream.acquisition.release

import anystream.acquisition.download.ClientFile
import anystream.models.AcquisitionReason
import anystream.models.DownloadProtocol
import anystream.models.MetadataId

/** What a file of a download is, going by its name, folder and size. */
enum class FileKind {
    VIDEO,

    /** A short part of the video. */
    SAMPLE,

    /** Bonus material, trailers and the openings of anime. */
    EXTRA,
    SUBTITLE,
    AUDIO,
    IMAGE,

    /** Descriptions and lists. */
    TEXT,
    ARCHIVE,

    /** Checksums and what is needed to repair a download from Usenet. */
    REPAIR,

    /** Part of a disc or an image of one. */
    DISC,

    /** A copy that the client had begun, and then loaded again. */
    ABANDONED,

    /** A program, script or shortcut, or something that pretends not to be one. */
    DANGEROUS,
    OTHER,
}

/** What is wrong with a file, or with the whole list when it isn't about one of them. */
enum class FileProblem(
    val reason: AcquisitionReason,
) {
    PROGRAM(AcquisitionReason.DANGEROUS_FILE),

    /** Like `Title.mkv.exe`. */
    HIDDEN_PROGRAM(AcquisitionReason.DANGEROUS_FILE),

    /** Leads out of the folder of the download. */
    UNSAFE_PATH(AcquisitionReason.DANGEROUS_FILE),
    PASSWORD(AcquisitionReason.NEEDS_PASSWORD),
    ARCHIVE_IN_TORRENT(AcquisitionReason.ARCHIVE),

    /** Still there after the client unpacked everything. */
    NESTED_ARCHIVE(AcquisitionReason.ARCHIVE),

    /** One that no client unpacks. */
    UNUSUAL_ARCHIVE(AcquisitionReason.ARCHIVE),
    DISC(AcquisitionReason.DISC_IMAGE),
    MOVIE_IN_PARTS(AcquisitionReason.WRONG_CONTENT),

    /** Only one movie was expected. */
    SEVERAL_MOVIES(AcquisitionReason.FILES_UNCLEAR),
    NO_VIDEO(AcquisitionReason.NO_VIDEO),
    SAMPLE(AcquisitionReason.SAMPLE),
    TOO_SMALL(AcquisitionReason.SAMPLE),
    OTHER_CONTENT(AcquisitionReason.WRONG_CONTENT),
    UNCLEAR_EPISODE(AcquisitionReason.FILES_UNCLEAR),

    /** Another, larger file has the same episode. */
    DUPLICATE(AcquisitionReason.FILES_UNCLEAR),
}

class CheckedFile(
    val file: ClientFile,
    val kind: FileKind,
    /** Null when it's fine, or of no interest. */
    val problem: FileProblem? = null,
    /** Which of the expected episodes it has. */
    val episodes: List<MetadataId> = emptyList(),
    /** Others of the show that it has as well, or instead. The latter only when its own name says so for certain. */
    val otherEpisodes: List<MetadataId> = emptyList(),
) {
    /** Whether it can go into the library. */
    val isUsable: Boolean get() = kind == FileKind.VIDEO && problem == null
}

class FileListResult(
    /** In the order of the client. */
    val files: List<CheckedFile>,
    /** Why the release is refused, null when it isn't. */
    val problem: FileProblem?,
    /** Whether there are only archives, so that the content has to be checked again once it's unpacked. */
    val isPacked: Boolean = false,
    /** Expected episodes that no file has. */
    val missingEpisodes: Set<MetadataId> = emptySet(),
) {
    val isAccepted: Boolean get() = problem == null

    /** The files that explain the [problem]. */
    val causes: List<CheckedFile> get() = files.filter { problem != null && it.problem == problem }
}

/** What a download should have. */
class ExpectedContent(
    val protocol: DownloadProtocol,
    /** Null for movies. */
    val episodes: ExpectedEpisodes? = null,
    /** Of the movie or of one episode. */
    val runtimeMinutes: Int? = null,
    /** Below it, a video can't be a real one. */
    val minimumMegabytesPerMinute: Double = MINIMUM_MEGABYTES_PER_MINUTE,
    /** Whether the client is done, and has unpacked what it can. */
    val isFinished: Boolean = false,
)

class ExpectedEpisodes(
    /** Everything that the release says to have. */
    val ids: Set<MetadataId>,
    val numbers: EpisodeNumbers,
    /** Names of files often leave out the season, which the release has. */
    val release: ReleaseName? = null,
    /** See [TitleMatcher.findSeason]. */
    val namedSeason: Int? = null,
)

/** Even old series in poor quality have more. */
private const val MINIMUM_MEGABYTES_PER_MINUTE = 1.0
private const val MEGABYTE = 1_000_000L

/** Without a known runtime. */
private const val MINIMUM_VIDEO_BYTES = 10 * MEGABYTE

/** Samples are smaller than this, and much smaller than the video. */
private const val MAX_SAMPLE_BYTES = 400 * MEGABYTE
private const val SAMPLE_SHARE = 0.4

/** Archives that are a smaller share of a download with a video only have subtitles or pictures. */
private const val ARCHIVE_SHARE = 0.1

/** Videos that are smaller, compared with the largest one, aren't the movie that was expected. */
private const val MAIN_VIDEO_SHARE = 0.4

/** More are in a season and not in one file. */
private const val MAX_EPISODES_IN_FILE = 4

private val VIDEO_EXTENSIONS =
    setOf("mkv", "mp4", "avi", "m4v", "mov", "wmv", "m2ts", "mts", "ts", "mpg", "mpeg", "webm", "flv", "ogm", "divx", "vob")

/** Endings of programs that no name of a release has by chance. */
private val CLEAR_PROGRAM_EXTENSIONS = setOf("exe", "bat", "cmd", "pif", "lnk", "msi", "vbs", "jar", "ps1")
private val SUBTITLE_EXTENSIONS = setOf("srt", "ass", "ssa", "vtt", "sub", "idx", "sup", "smi")
private val AUDIO_EXTENSIONS = setOf("mka", "ac3", "eac3", "dts", "flac", "mp3", "aac", "m4a", "ogg", "opus", "wav", "thd")
private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "tbn")
private val TEXT_EXTENSIONS = setOf("nfo", "txt", "md", "html", "htm", "url", "xml", "json", "log", "diz", "pdf", "rtf")
private val REPAIR_EXTENSIONS = setOf("par2", "sfv", "srr", "srs", "md5", "sha1", "nzb", "torrent")

/** What Windows, macOS or Linux run on a click, and packages that install something. */
private val PROGRAM_EXTENSIONS = setOf(
    "exe",
    "scr",
    "com",
    "bat",
    "cmd",
    "pif",
    "lnk",
    "msi",
    "msp",
    "msix",
    "appx",
    "cpl",
    "hta",
    "jar",
    "reg",
    "inf",
    "scf",
    "ps1",
    "psm1",
    "vb",
    "vbs",
    "vbe",
    "js",
    "jse",
    "ws",
    "wsf",
    "wsh",
    "gadget",
    "application",
    "chm",
    "dll",
    "sys",
    "sh",
    "bash",
    "command",
    "app",
    "dmg",
    "pkg",
    "deb",
    "rpm",
    "run",
    "appimage",
    "apk",
    "ipa",
    "py",
    "pl",
    "msc",
    "mst",
    "msu",
    "wsc",
    "sct",
    "jnlp",
    "msixbundle",
    "appxbundle",
    "appinstaller",
    "appref-ms",
    "settingcontent-ms",
    "xll",
    "docm",
    "xlsm",
    "desktop",
    "csh",
    "zsh",
    "scpt",
    "workflow",
    "flatpakref",
    "vhd",
    "vhdx",
)
private val ARCHIVE_EXTENSIONS = setOf("rar", "zip", "7z", "tar", "gz", "bz2", "xz", "tgz")
private val UNUSUAL_ARCHIVE_EXTENSIONS = setOf("zipx", "ace", "arj", "lzh", "lha", "cab", "z", "zst", "sit", "sitx", "uue")
private val DISC_IMAGE_EXTENSIONS = setOf("iso", "img", "nrg", "mdf", "mds", "cue", "bin")
private val DISC_FILE_EXTENSIONS = setOf("ifo", "bup", "bdmv", "mpls", "clpi")
private val DISC_FOLDERS = setOf("bdmv", "video_ts", "hvdvd_ts", "certificate")

/** `Name.r00` and `Name.7z.001`. */
private val ARCHIVE_PART = Regex("""(?i)\.(?:r\d{2,3}|s\d{2}|(?:7z|zip|rar)\.\d{3}|\d{3})$""")

/** Characters that turn or hide the end of a name. */
private val HIDING_CHARACTER = Regex("""[\u200B-\u200F\u202A-\u202E\u2060-\u2069\uFEFF\p{Cntrl}]""")
private val SAMPLE = anyCase("""<A>sample<Z>""")
private val PASSWORD_NOTE = anyCase("""<A>(?:password|passwort|passw|unlock|how ?to ?(?:open|unpack|extract|play))<Z>""")
private val EXTRAS_FOLDER = anyCase(
    """^(?:extras?|featurettes?|bonus(?: .*)?|trailers?|interviews?|behind the scenes|deleted scenes|shorts|scenes|""" +
        """other|special features|proof|screens?|nc|ncop|nced|menus?|creditless.*)$""",
)
private val EXTRA_NAME = anyCase(
    """<L>-(?:trailer|teaser|featurette|deleted(?: scenes?)?|behind ?the ?scenes|interview|making ?of)[ \d]*$|""" +
        """^(?:trailer|teaser)<Z>|<A>(?:ncop|nced|creditless) ?\d*[a-z]?(?:v\d)?<Z>""",
)

/** For the only video, whose title can start with such a word. */
private val ONLY_EXTRA_NAME = anyCase(
    """<L> ?- ?(?:trailer|teaser|featurette|deleted scenes?|behind ?the ?scenes|interview|making ?of)[ \d]*$|^(?:trailer|teaser)[ \d]*$""",
)

/** The number of a file that has only a part of the movie. */
private val MOVIE_PART = anyCase("""<A>(?:cd|dis[ck]|dvd|part|pt|teil) ?(?:\d|[a-d])<Z>""")
private val LAST_CHARACTER = Regex("""^(.*?)[ -]?([1-9]|[a-d])$""")
private val PLAIN_NUMBER = Regex("""^(?:e|ep|episode)? ?(\d{1,3})(?:v\d)?(?=$|[ .-])""", RegexOption.IGNORE_CASE)
private val SEASON_FOLDER = anyCase("""^(?:season|staffel|saison|temporada|stagione|s) ?(\d{1,2})<Z>|<A>s(\d{1,2})<Z>""")

/**
 * Checks the files of a download, before the data is loaded and again when it's finished. A name can still lie, so that the
 * content of the videos has to be examined afterwards.
 */
class FileListCheck(
    private val parser: ReleaseParser,
) {
    fun check(
        files: List<ClientFile>,
        expected: ExpectedContent,
    ): FileListResult {
        val abandoned = if (expected.protocol == DownloadProtocol.USENET && expected.isFinished) findAbandoned(files) else emptySet()
        val largest = files.filter { it.extension in VIDEO_EXTENSIONS && !it.isNamedSample }.maxOfOrNull { it.sizeBytes } ?: 0
        val kinds = files.map { file ->
            val kind = kindOf(file, largest)
            CheckedFile(file, if (kind == FileKind.VIDEO && file in abandoned) FileKind.ABANDONED else kind, problemOf(file))
        }
        val videos = kinds.filter { it.kind == FileKind.VIDEO }
        val archives = kinds.filter { it.kind == FileKind.ARCHIVE }
        val isPacked = archives.isNotEmpty() && archives.sumOf { it.file.sizeBytes } >= files.sumOf { it.sizeBytes } * ARCHIVE_SHARE

        val problem = when {
            kinds.any { it.kind == FileKind.DANGEROUS } -> kinds.first { it.kind == FileKind.DANGEROUS }.problem

            // A note about a password only means something when there is something to open.
            videos.isEmpty() && files.any { PASSWORD_NOTE.containsMatchIn(spacedText(it.name)) } -> FileProblem.PASSWORD

            isPacked -> archiveProblem(archives, expected)

            kinds.any { it.kind == FileKind.DISC } -> FileProblem.DISC

            videos.isEmpty() && kinds.any { it.kind == FileKind.SAMPLE } -> FileProblem.SAMPLE

            videos.isEmpty() -> FileProblem.NO_VIDEO

            else -> null
        }
        if (problem != null || (isPacked && videos.isEmpty())) {
            return FileListResult(kinds.map { it.withCause(problem) }, problem, isPacked = problem == null)
        }
        return if (expected.episodes == null) checkMovie(kinds, expected) else checkEpisodes(kinds, expected, expected.episodes)
    }

    /**
     * Whether the release is to blame for the problem of [result]. Anime often has names for its seasons, whose episodes start with
     * 1 again, so that a file without a season can still be the right one.
     */
    fun isSure(result: FileListResult): Boolean =
        when (result.problem) {
            FileProblem.OTHER_CONTENT -> result.causes.all { isSureOfEpisode(it) }
            else -> result.problem?.reason != AcquisitionReason.FILES_UNCLEAR
        }

    fun isSureOfEpisode(file: CheckedFile): Boolean =
        when (parser.parseFile(file.file.name).episodes) {
            null, is ReleaseEpisodes.Numbers, is ReleaseEpisodes.AirDate -> true
            else -> false
        }

    /**
     * SABnzbd starts again with `Movie.1.mkv` when it was killed while it loaded `Movie.mkv`, and keeps both. The first one has its
     * full size already, but only a part of its content.
     */
    private fun findAbandoned(files: List<ClientFile>): Set<ClientFile> {
        val byPath = files.associateBy { it.path }
        return files.flatMapTo(mutableSetOf()) { file ->
            val (name, number, ending) = SECOND_ATTEMPT.matchEntire(file.path)?.destructured ?: return@flatMapTo emptyList()
            val earlier = listOf("$name$ending") + (1..<number.toInt()).map { "$name.$it$ending" }
            earlier.mapNotNull(byPath::get).filter { it.sizeBytes == file.sizeBytes }
        }
    }

    private fun archiveProblem(
        archives: List<CheckedFile>,
        expected: ExpectedContent,
    ): FileProblem? =
        when {
            archives.any { it.file.extension in UNUSUAL_ARCHIVE_EXTENSIONS } -> FileProblem.UNUSUAL_ARCHIVE
            expected.protocol == DownloadProtocol.TORRENT -> FileProblem.ARCHIVE_IN_TORRENT
            expected.isFinished -> FileProblem.NESTED_ARCHIVE
            else -> null
        }

    private fun CheckedFile.withCause(cause: FileProblem?): CheckedFile {
        val isCause = when (cause) {
            FileProblem.UNUSUAL_ARCHIVE -> file.extension in UNUSUAL_ARCHIVE_EXTENSIONS
            FileProblem.ARCHIVE_IN_TORRENT, FileProblem.NESTED_ARCHIVE -> kind == FileKind.ARCHIVE
            FileProblem.PASSWORD -> PASSWORD_NOTE.containsMatchIn(spacedText(file.name))
            FileProblem.DISC -> kind == FileKind.DISC
            FileProblem.SAMPLE -> kind == FileKind.SAMPLE
            else -> false
        }
        return if (isCause) CheckedFile(file, kind, cause) else this
    }

    private fun kindOf(
        file: ClientFile,
        largestVideo: Long,
    ): FileKind {
        val extension = file.extension
        val folders = file.folders
        return when {
            problemOf(file) != null -> {
                FileKind.DANGEROUS
            }

            extension in DISC_IMAGE_EXTENSIONS || extension in DISC_FILE_EXTENSIONS || extension == "vob" ||
                folders.any { it.lowercase() in DISC_FOLDERS } -> {
                FileKind.DISC
            }

            extension in VIDEO_EXTENSIONS -> {
                when {
                    file.isNamedSample && isSampleSize(file.sizeBytes, largestVideo) -> FileKind.SAMPLE
                    file.isExtra && file.sizeBytes < largestVideo -> FileKind.EXTRA
                    else -> FileKind.VIDEO
                }
            }

            extension in SUBTITLE_EXTENSIONS -> {
                FileKind.SUBTITLE
            }

            extension in ARCHIVE_EXTENSIONS || extension in UNUSUAL_ARCHIVE_EXTENSIONS || ARCHIVE_PART.containsMatchIn(file.name) -> {
                FileKind.ARCHIVE
            }

            extension in REPAIR_EXTENSIONS -> {
                FileKind.REPAIR
            }

            extension in AUDIO_EXTENSIONS -> {
                FileKind.AUDIO
            }

            extension in IMAGE_EXTENSIONS -> {
                FileKind.IMAGE
            }

            extension in TEXT_EXTENSIONS -> {
                FileKind.TEXT
            }

            else -> {
                FileKind.OTHER
            }
        }
    }

    /** Movies can be called "Sample" as well. */
    private fun isSampleSize(
        size: Long,
        largestVideo: Long,
    ): Boolean = size < MAX_SAMPLE_BYTES && (largestVideo == 0L || size < largestVideo * SAMPLE_SHARE)

    /** Problems that no other file can change. */
    private fun problemOf(file: ClientFile): FileProblem? {
        val path = file.path.replace('\\', '/')
        val segments = path.split('/')
        val isOutside = path.startsWith('/') || segments.any { it == ".." } || (path.getOrNull(1) == ':' && path[0].isLetter())
        val isProgram = file.extension in PROGRAM_EXTENSIONS && !isAddress(file)
        // An app of macOS is a folder.
        val isInProgram = file.folders.any { it.endsWith(".app", ignoreCase = true) }
        val nameBefore = file.name
            .trimEnd(' ', '.')
            .substringBeforeLast('.')
            .trimEnd(' ', '.')
        val seemsHarmless = nameBefore.substringAfterLast('.', "").lowercase().let { it in VIDEO_EXTENSIONS || it in SUBTITLE_EXTENSIONS }
        return when {
            isOutside -> FileProblem.UNSAFE_PATH
            isProgram && (seemsHarmless || HIDING_CHARACTER.containsMatchIn(file.name)) -> FileProblem.HIDDEN_PROGRAM
            isProgram || isInProgram -> FileProblem.PROGRAM
            else -> null
        }
    }

    /** Some add an empty file named after their site, like `www.example.com`. */
    private fun isAddress(file: ClientFile): Boolean =
        file.extension == "com" &&
            file.sizeBytes < 1000 &&
            file.name.count { it == '.' } >= 2 &&
            file.name.startsWith("www.", ignoreCase = true)

    private fun ExpectedContent.isTooSmall(
        file: ClientFile,
        episodeCount: Int = 1,
    ): Boolean {
        val minimum = runtimeMinutes?.let { (it * minimumMegabytesPerMinute * MEGABYTE).toLong() * episodeCount } ?: MINIMUM_VIDEO_BYTES
        return file.sizeBytes < minimum
    }

    private fun checkMovie(
        files: List<CheckedFile>,
        expected: ExpectedContent,
    ): FileListResult {
        val videos = files.filter { it.kind == FileKind.VIDEO }
        val largest = videos.maxOf { it.file.sizeBytes }
        val main = videos.filter { it.file.sizeBytes >= largest * MAIN_VIDEO_SHARE }
        val problem = when {
            areParts(main.map { it.file }) -> FileProblem.MOVIE_IN_PARTS
            main.all { expected.isTooSmall(it.file) } -> FileProblem.TOO_SMALL
            main.size > 1 -> FileProblem.SEVERAL_MOVIES
            isEpisode(main.single().file) || isBonusMaterial(main.single().file) -> FileProblem.OTHER_CONTENT
            else -> null
        }
        val checked = files.map { file ->
            when {
                file.kind != FileKind.VIDEO -> {
                    file
                }

                file in main -> {
                    CheckedFile(file.file, file.kind, problem)
                }

                file.file.isNamedSample || isBonusMaterial(file.file) || expected.isTooSmall(file.file) -> {
                    CheckedFile(file.file, FileKind.EXTRA)
                }

                // It can be another movie, which nobody should delete.
                else -> {
                    CheckedFile(file.file, file.kind, FileProblem.SEVERAL_MOVIES)
                }
            }
        }
        return FileListResult(checked, problem)
    }

    private fun isEpisode(file: ClientFile): Boolean =
        parser.parseFile(file.name).run { episodes is ReleaseEpisodes.Numbers && ReleasePart.EPISODES !in unclear }

    private fun isBonusMaterial(file: ClientFile): Boolean =
        ONLY_EXTRA_NAME.containsMatchIn(spacedText(file.name.substringBeforeLast('.'))) || parser.parseFile(file.name).isBonusMaterial

    /** Whether the names only differ by the number of a part. */
    private fun areParts(files: List<ClientFile>): Boolean {
        if (files.size < 2) return false
        val names = files.map { spacedText(it.name.substringBeforeLast('.')).trim().lowercase() }
        if (names.all { MOVIE_PART.containsMatchIn(it) } && names.map { it.replace(MOVIE_PART, "") }.distinct().size == 1) return true
        val matches = names.map { LAST_CHARACTER.find(it) ?: return false }
        return matches.map { it.groupValues[1] }.distinct().size == 1 && matches.map { it.groupValues[2] }.distinct().size == files.size
    }

    private fun checkEpisodes(
        files: List<CheckedFile>,
        expected: ExpectedContent,
        episodes: ExpectedEpisodes,
    ): FileListResult {
        val videos = files.filter { it.kind == FileKind.VIDEO }
        // The largest first, so that smaller ones with the same episodes are the duplicates.
        val checked = HashMap<CheckedFile, CheckedFile>()
        val found = mutableSetOf<MetadataId>()
        for (video in videos.sortedByDescending { it.file.sizeBytes }) {
            val result = checkEpisode(video, expected, episodes, isOnly = videos.size == 1, found)
            if (result.problem == null) found += result.episodes
            checked[video] = result
        }
        val results = files.map { checked[it] ?: it }
        // A single wrong file of a season is left out, but there has to be a right one.
        val problem = if (results.any { it.isUsable }) null else mainProblem(checked.values.mapNotNull { it.problem })
        return FileListResult(results, problem, missingEpisodes = episodes.ids - found)
    }

    private fun checkEpisode(
        video: CheckedFile,
        expected: ExpectedContent,
        episodes: ExpectedEpisodes,
        isOnly: Boolean,
        found: Set<MetadataId>,
    ): CheckedFile {
        val content = findEpisodes(video.file, episodes, isOnly)
        val ids = (content as? FileContent.Known)?.ids.orEmpty()
        val problem = when {
            expected.isTooSmall(video.file, maxOf(1, ids.size)) -> FileProblem.TOO_SMALL
            content == FileContent.Unclear -> FileProblem.UNCLEAR_EPISODE
            ids.none { it in episodes.ids } -> FileProblem.OTHER_CONTENT
            ids.any { it in found } -> FileProblem.DUPLICATE
            else -> null
        }
        val others = when (problem) {
            null -> ids
            FileProblem.OTHER_CONTENT -> findStatedEpisodes(video.file, episodes)
            else -> emptyList()
        }
        return CheckedFile(video.file, video.kind, problem, ids.filter { it in episodes.ids }, others.filter { it !in episodes.ids })
    }

    /** What the name of a file says without any help of its folder or release, empty when that isn't certain. */
    internal fun findStatedEpisodes(
        file: ClientFile,
        expected: ExpectedEpisodes,
    ): List<MetadataId> {
        val name = parser.parseFile(file.name)
        val hasNumber = name.episodes is ReleaseEpisodes.Numbers || name.episodes is ReleaseEpisodes.AirDate
        if (!hasNumber || ReleasePart.EPISODES in name.unclear) return emptyList()
        return (expected.numbers.match(name, expected.namedSeason) as? EpisodeMatch.Certain)?.episodes.orEmpty()
    }

    /** The episodes that a file of a library can have, going by its name and folder. */
    internal fun findPossibleEpisodes(
        file: ClientFile,
        expected: ExpectedEpisodes,
    ): EpisodeMatch = expected.numbers.match(readFile(file, expected), expected.namedSeason)

    /** Whether it's a trailer, a sample or the like, and never an episode. */
    internal fun isBonusFile(file: ClientFile): Boolean = file.isExtra || file.isNamedSample

    private sealed interface FileContent {
        class Known(
            val ids: List<MetadataId>,
        ) : FileContent

        data object Unclear : FileContent
    }

    private fun findEpisodes(
        file: ClientFile,
        expected: ExpectedEpisodes,
        isOnly: Boolean,
    ): FileContent {
        val name = readFile(file, expected)
        return when (val match = expected.numbers.match(name, expected.namedSeason)) {
            is EpisodeMatch.Certain -> {
                // A file with the name of a season says nothing about its episode.
                if (name.isSeason) unknownContent(expected, isOnly) else FileContent.Known(match.episodes)
            }

            // What the release was chosen for decides.
            is EpisodeMatch.Uncertain -> {
                match.possible
                    .filter { choice -> choice.episodes.isNotEmpty() && choice.episodes.all { it in expected.ids } }
                    .map { it.episodes }
                    .distinct()
                    .singleOrNull()
                    ?.takeUnless { name.isSeason }
                    ?.let(FileContent::Known)
                    ?: if (name.isSeason) unknownContent(expected, isOnly) else FileContent.Unclear
            }

            // The server doesn't know an episode with this number.
            EpisodeMatch.None -> {
                if (name.episodes == null || name.isSeason) unknownContent(expected, isOnly) else FileContent.Unclear
            }
        }
    }

    private val ReleaseName.isSeason: Boolean
        get() = episodes is ReleaseEpisodes.Seasons || episodes is ReleaseEpisodes.CompleteSeries

    /** The only video of a release is what the release says. */
    private fun unknownContent(
        expected: ExpectedEpisodes,
        isOnly: Boolean,
    ): FileContent =
        if (isOnly && expected.ids.size in 1..MAX_EPISODES_IN_FILE) FileContent.Known(expected.ids.toList()) else FileContent.Unclear

    /** Reads the name, and takes the season from the folder or the release when only the number of the episode is stated. */
    private fun readFile(
        file: ClientFile,
        expected: ExpectedEpisodes,
    ): ReleaseName {
        val name = parser.parseFile(file.name)
        val season = file.folders.lastOrNull()?.let(::seasonOfFolder) ?: expected.release?.singleSeason
        val number = when (val episodes = name.episodes) {
            null -> {
                PLAIN_NUMBER
                    .find(spacedText(file.name.substringBeforeLast('.')))
                    ?.groupValues
                    ?.get(1)
                    ?.toInt()
                    ?.let { listOf(it) }
            }

            is ReleaseEpisodes.Absolute -> {
                episodes.episodes
            }

            else -> {
                null
            }
        } ?: return name
        // Without a season it's counted through all of them, or there is only one.
        if (season == null) return name.copy(episodes = ReleaseEpisodes.Absolute(number))
        val numbered = name.copy(episodes = ReleaseEpisodes.Numbers(season, number))
        // "Season 2" can also have the numbers 13 to 24.
        val isKnown = expected.numbers.match(numbered) != EpisodeMatch.None
        return if (isKnown) numbered else name.copy(episodes = ReleaseEpisodes.Absolute(number))
    }

    private fun seasonOfFolder(folder: String): Int? =
        SEASON_FOLDER
            .find(spacedText(folder))
            ?.groupValues
            ?.drop(1)
            ?.firstOrNull(String::isNotEmpty)
            ?.toInt()

    private val ReleaseName.singleSeason: Int?
        get() = when (val episodes = this.episodes) {
            is ReleaseEpisodes.Seasons -> episodes.seasons.singleOrNull()
            is ReleaseEpisodes.Numbers -> episodes.season
            else -> null
        }

    private fun mainProblem(problems: List<FileProblem>): FileProblem {
        val unclear = problems.firstOrNull { it.reason == AcquisitionReason.FILES_UNCLEAR }
        // With an unclear one, a person can still find the right file.
        return unclear ?: problems.firstOrNull { it == FileProblem.OTHER_CONTENT } ?: problems.first()
    }
}

private val SECOND_ATTEMPT = Regex("""(.+)\.(\d{1,2})(\.[^./]+)""")

/** Without what qBittorrent adds to files that aren't complete. */
private val ClientFile.name: String get() = path.replace('\\', '/').substringAfterLast('/').removeSuffix(".!qB")
private val ClientFile.folders: List<String> get() = path.replace('\\', '/').split('/').dropLast(1)

/** Windows ignores spaces and dots at the end of a name. */
private val ClientFile.extension: String
    get() = name
        .trimEnd(' ', '.')
        .substringAfterLast('.', "")
        .replace(HIDING_CHARACTER, "")
        .trim()
        .lowercase()

private val ClientFile.isNamedSample: Boolean
    get() = SAMPLE.containsMatchIn(spacedText(name)) || folders.any { SAMPLE.matches(it) || it.equals("samples", ignoreCase = true) }

private val ClientFile.isExtra: Boolean
    get() = folders.any { EXTRAS_FOLDER.matches(spacedText(it)) } || EXTRA_NAME.containsMatchIn(spacedText(name.substringBeforeLast('.')))

/** Whether the name of a release of a movie or show is the one of a program, like `Movie.2024.mkv.exe`. */
internal fun isNameOfProgram(name: String): Boolean {
    val words = name.trimEnd(' ', '.').lowercase().split('.')
    val ending = words.last()
    return ending in CLEAR_PROGRAM_EXTENSIONS || (ending in PROGRAM_EXTENSIONS && words.getOrNull(words.size - 2) in VIDEO_EXTENSIONS)
}
