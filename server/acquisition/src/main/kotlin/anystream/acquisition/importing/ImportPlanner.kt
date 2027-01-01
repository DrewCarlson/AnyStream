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
package anystream.acquisition.importing

import anystream.acquisition.download.ClientFile
import anystream.acquisition.download.withoutTags
import anystream.acquisition.release.CheckedFile
import anystream.acquisition.release.EpisodeMatch
import anystream.acquisition.release.ExpectedContent
import anystream.acquisition.release.ExpectedEpisodes
import anystream.acquisition.release.FileKind
import anystream.acquisition.release.FileListCheck
import anystream.acquisition.release.FileListResult
import anystream.acquisition.release.FileProblem
import anystream.acquisition.release.ReleaseEpisodes
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.ReleaseParser
import anystream.di.ServerScope
import anystream.json
import anystream.models.AcquisitionFileKind
import anystream.models.AcquisitionFileRow
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionStart
import anystream.models.ChosenBy
import anystream.models.ImportStep
import anystream.models.MediaKind
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.SerializationException
import kotlin.time.Clock

/** What the scanner of the library adds. Others would never appear. */
internal val VIDEO_EXTENSIONS =
    setOf("webm", "mpg", "mpeg", "mov", "mkv", "avi", "mp4", "mts", "m2ts", "ts", "wmv", "m4v")
private val SUBTITLE_EXTENSIONS = setOf("srt", "vtt", "ass", "ssa", "sub")

/** Nobody would miss these. */
private val UNNEEDED_KINDS = setOf(FileKind.IMAGE, FileKind.TEXT, FileKind.REPAIR, FileKind.ABANDONED)
private val UNNEEDED_REASONS = setOf(AcquisitionReason.SAMPLE, AcquisitionReason.EXTRA)

/** The steps in which nothing was written yet. */
internal val UNSTARTED_STEPS = setOf(ImportStep.PLANNED, ImportStep.SKIPPED)

/** The file and its record are in the library. */
internal val PRESENT_STEPS = setOf(ImportStep.REGISTERED, ImportStep.REPLACING, ImportStep.DONE)

/** What a person can accept by trying again. */
internal val ACCEPTABLE_REASONS =
    setOf(AcquisitionReason.WRONG_QUALITY, AcquisitionReason.WRONG_LANGUAGE, AcquisitionReason.NO_SOUND, AcquisitionReason.SAMPLE)

private val STARTS_BY_PERSON =
    setOf(AcquisitionStart.USER, AcquisitionStart.SEARCH_RESULT, AcquisitionStart.ASSIGNED, AcquisitionStart.UNLINKED)

internal val AcquisitionRow.isChosenByPerson: Boolean get() = startedBy in STARTS_BY_PERSON

/** Whether only that person can tell if its files are right. For a result of a search, the next one is tried instead. */
internal val AcquisitionRow.isJudgedByPerson: Boolean get() = isChosenByPerson && startedBy != AcquisitionStart.SEARCH_RESULT

class ImportPlan(
    /** Without those that are in the library already. */
    val files: List<AcquisitionFileRow>,
    /** Nothing is imported because of it. */
    val problem: AcquisitionReason? = null,
    /** The name of the file that causes the [problem]. */
    val problemDetail: String? = null,
)

/** Finds out which file is which episode. What a person has chosen counts more than any name. */
@SingleIn(ServerScope::class)
@Inject
class ImportPlanner(
    clock: Clock,
) {
    private val parser = ReleaseParser(clock)
    private val check = FileListCheck(parser)

    /** What the name of the release says, also when it was stored by a newer version. */
    fun readRelease(acquisition: AcquisitionRow): ReleaseName =
        acquisition.release?.let(::decodeRelease) ?: parser.parse(acquisition.releaseTitle) ?: ReleaseName(acquisition.releaseTitle)

    /**
     * @param items what the download is for: the movie, or episodes.
     * @param known the files of an earlier plan. Those that were imported and the choices of a person stay.
     */
    fun plan(
        acquisition: AcquisitionRow,
        title: ImportTitle,
        items: Set<MetadataId>,
        files: List<ClientFile>,
        known: List<AcquisitionFileRow>,
    ): ImportPlan {
        val started = known.filter { it.step !in UNSTARTED_STEPS }
        val startedIndexes = started.map { it.fileIndex }.toSet()
        // The client doesn't have files anymore that were moved.
        val all = files.filter { it.index !in startedIndexes } + started.map { ClientFile(it.fileIndex, it.sourcePath, it.sizeBytes) }
        val result = check.check(all, expect(acquisition, title, items))
        val choices = known.filter { it.isAssigned && it.step in UNSTARTED_STEPS }.associateBy { it.fileIndex }

        val problem = result.problem
        val isUntouched = choices.isEmpty() && started.isEmpty()
        if (problem != null && (isUntouched || problem.reason == AcquisitionReason.DANGEROUS_FILE)) {
            val rows = result.files.map { it.toRow(acquisition, choices[it.file.index]) }
            return ImportPlan(
                rows,
                if (check.isSure(result)) problem.reason else AcquisitionReason.FILES_UNCLEAR,
                result.causes
                    .firstOrNull()
                    ?.file
                    ?.path
                    ?.shownName,
            )
        }

        val isAutomatic = acquisition.chosenBy == ChosenBy.SERVER || acquisition.chosenBy == ChosenBy.SEARCH_NOW
        val videos = planVideos(acquisition, title, result, started, choices, isAutomatic, items)
        val planned = videos.filter { it.step == ImportStep.PLANNED } + started.filter { it.kind == AcquisitionFileKind.VIDEO }
        val subtitles = planSubtitles(acquisition, title, result, planned, startedIndexes, choices).map { row ->
            val isLeftOut = isAutomatic && !row.isAssigned && row.step == ImportStep.SKIPPED && isOfOtherEpisode(row, title, items, videos)
            if (isLeftOut && isPack(acquisition)) row.copy(problem = AcquisitionReason.NOT_NEEDED) else row
        }
        val others = result.files.filter { it.kind != FileKind.SUBTITLE && !it.isVideo && it.file.index !in startedIndexes }
        val rows = videos + subtitles + others.map { it.toRow(acquisition, choice = null) }
        return ImportPlan(rows.map { it.keepAccepted(known) }.sortedBy { it.fileIndex })
    }

    /**
     * Whether the files that were left out have a video that could be the right one, so that the release isn't to blame for the
     * rest. The server itself only leaves out other episodes.
     */
    fun hasOtherVideo(
        acquisition: AcquisitionRow,
        title: ImportTitle,
        items: Set<MetadataId>,
        files: List<ClientFile>,
        unwantedFiles: List<ClientFile>,
    ): Boolean {
        val left = unwantedFiles.map { it.path }.toSet()
        val result = check.check(files + unwantedFiles, expect(acquisition, title, items))
        return result.files.any { it.file.path in left && it.kind == FileKind.VIDEO && it.problem != FileProblem.OTHER_CONTENT }
    }

    private fun expect(
        acquisition: AcquisitionRow,
        title: ImportTitle,
        items: Set<MetadataId>,
    ): ExpectedContent {
        val numbers = title.numbers
        val runtimes = items.mapNotNull { title.findEpisode(it)?.runtime }
        return ExpectedContent(
            protocol = acquisition.protocol,
            episodes = numbers?.let { ExpectedEpisodes(items, it, readRelease(acquisition)) },
            // The shortest one, as a season has longer episodes too.
            runtimeMinutes = (runtimes.minOrNull() ?: title.runtime)?.inWholeMinutes?.toInt()?.takeIf { it > 0 },
            isFinished = true,
        )
    }

    private fun planVideos(
        acquisition: AcquisitionRow,
        title: ImportTitle,
        result: FileListResult,
        started: List<AcquisitionFileRow>,
        choices: Map<Int, AcquisitionFileRow>,
        isAutomatic: Boolean,
        items: Set<MetadataId>,
    ): List<AcquisitionFileRow> {
        val isPack = isPack(acquisition)
        val taken = (started + choices.values)
            .filter { it.kind == AcquisitionFileKind.VIDEO }
            .flatMap { it.metadataIds }
            .toSet()
        val startedIndexes = started.map { it.fileIndex }.toSet()
        return result.files.filter { it.isVideo && it.file.index !in startedIndexes }.map { file ->
            val choice = choices[file.file.index]
            val found = when {
                choice != null -> choice.metadataIds
                !file.isUsable -> emptyList()
                title.kind == MediaKind.MOVIE -> listOf(title.id)
                else -> file.episodes
            }
            val row = file.toRow(acquisition, choice)
            val skipped = row.copy(metadataIds = emptyList(), step = ImportStep.SKIPPED)
            when {
                // What it has is only known to be there when the other file has all of it.
                file.problem == FileProblem.DUPLICATE && choice == null -> skipped.copy(metadataIds = file.episodes)

                // A pack was chosen for some of its episodes, and this one is certainly another.
                isAutomatic && isPack && choice == null && file.isOfOthers(items) -> skipped.copy(problem = AcquisitionReason.NOT_NEEDED)

                found.isEmpty() -> skipped

                // It would come into the library together with an episode that was left out, for example because it was deleted.
                isAutomatic && choice == null && file.otherEpisodes.isNotEmpty() -> skipped.copy(problem = AcquisitionReason.WRONG_CONTENT)

                choice == null && found.any { it in taken } -> skipped.copy(problem = AcquisitionReason.FILES_UNCLEAR)

                file.file.path.fileExtension !in VIDEO_EXTENSIONS -> skipped.copy(problem = AcquisitionReason.BROKEN_FILE)

                else -> row.copy(metadataIds = title.sort(found), step = ImportStep.PLANNED)
            }
        }
    }

    private fun planSubtitles(
        acquisition: AcquisitionRow,
        title: ImportTitle,
        result: FileListResult,
        videos: List<AcquisitionFileRow>,
        startedIndexes: Set<Int>,
        choices: Map<Int, AcquisitionFileRow>,
    ): List<AcquisitionFileRow> {
        val subtitles = result.files.filter { it.kind == FileKind.SUBTITLE && it.file.index !in startedIndexes }
        // These are pictures in two files, of which the library only knows one.
        val pictures = subtitles.filter { it.file.path.fileExtension == "idx" }.map { it.file.path.substringBeforeLast('.') }.toSet()
        return subtitles.map { file ->
            val row = file.toRow(acquisition, choices[file.file.index])
            val path = file.file.path
            val video = findVideo(row, title, videos)
            val isUsable = path.fileExtension in SUBTITLE_EXTENSIONS && path.substringBeforeLast('.') !in pictures
            val skipped = row.copy(metadataIds = emptyList(), step = ImportStep.SKIPPED)
            when {
                !isUsable -> skipped.copy(problem = AcquisitionReason.NOT_SUPPORTED)
                video == null -> skipped.copy(problem = AcquisitionReason.FILES_UNCLEAR)
                else -> row.copy(metadataIds = video.metadataIds, step = ImportStep.PLANNED)
            }
        }
    }

    private fun isPack(acquisition: AcquisitionRow): Boolean =
        when (val episodes = readRelease(acquisition).episodes) {
            is ReleaseEpisodes.Seasons, ReleaseEpisodes.CompleteSeries -> true
            is ReleaseEpisodes.Absolute -> episodes.isPack
            else -> false
        }

    /**
     * Whether nobody would miss the video. Its content is lost afterwards, so everything has to be certain: that it has nothing
     * which the download is for, and which episode of the show it is instead.
     */
    private fun CheckedFile.isOfOthers(items: Set<MetadataId>): Boolean =
        kind == FileKind.VIDEO && problem == FileProblem.OTHER_CONTENT && otherEpisodes.isNotEmpty() &&
            otherEpisodes.none { it in items } && check.isSureOfEpisode(this)

    /** The same for a subtitle: by the name of such a video, or by the episode in its own name or folder. */
    private fun isOfOtherEpisode(
        subtitle: AcquisitionFileRow,
        title: ImportTitle,
        items: Set<MetadataId>,
        videos: List<AcquisitionFileRow>,
    ): Boolean {
        val path = subtitle.sourcePath
        val names = path.replace('\\', '/').split('/').dropLast(1) + path.fileStem
        val named = videos.filter { video -> names.any { it.isNamedAfter(video.sourcePath.fileStem) } }
        val expected = ExpectedEpisodes(items, title.numbers ?: return false)

        fun findStated(name: String) = check.findStatedEpisodes(ClientFile(subtitle.fileIndex, name, 0), expected)

        val stated = names.flatMap(::findStated)
        val own = parser.parseFile(path.fileStem).episodes
        val isUnclear = (own is ReleaseEpisodes.Numbers || own is ReleaseEpisodes.AirDate) && findStated(path.fileStem).isEmpty()
        return !isUnclear && (named.isNotEmpty() || stated.isNotEmpty()) && stated.none { it in items } &&
            named.all { it.problem == AcquisitionReason.NOT_NEEDED }
    }

    /** `Show S01E10` isn't named after `Show S01E1`. */
    private fun String.isNamedAfter(name: String): Boolean =
        startsWith(name, ignoreCase = true) && getOrNull(name.length)?.isDigit() != true

    /** By the name of the video, of the folder, or the episode in one of them. */
    internal fun findVideo(
        subtitle: AcquisitionFileRow,
        title: ImportTitle,
        videos: List<AcquisitionFileRow>,
    ): AcquisitionFileRow? {
        if (subtitle.isAssigned) return videos.find { it.metadataIds.isNotEmpty() && it.metadataIds == subtitle.metadataIds }
        val path = subtitle.sourcePath
        val names = path.replace('\\', '/').split('/').dropLast(1) + path.fileStem
        videos
            .filter { video -> names.any { it.startsWith(video.sourcePath.fileStem, ignoreCase = true) } }
            .maxByOrNull { it.sourcePath.fileStem.length }
            ?.let { return it }
        val numbers = title.numbers ?: return videos.singleOrNull()
        for (name in names.asReversed()) {
            val match = numbers.match(parser.parseFile(name)) as? EpisodeMatch.Certain ?: continue
            return videos.find { video -> match.episodes.isNotEmpty() && video.metadataIds.containsAll(match.episodes) }
        }
        return videos.singleOrNull()
    }

    private fun CheckedFile.toRow(
        acquisition: AcquisitionRow,
        choice: AcquisitionFileRow?,
    ): AcquisitionFileRow =
        AcquisitionFileRow(
            acquisitionId = acquisition.id,
            fileIndex = file.index,
            kind = when {
                isVideo -> AcquisitionFileKind.VIDEO
                kind == FileKind.SUBTITLE -> AcquisitionFileKind.SUBTITLE
                else -> AcquisitionFileKind.OTHER
            },
            sourcePath = file.path,
            sizeBytes = file.sizeBytes,
            metadataIds = choice?.metadataIds.orEmpty(),
            isAssigned = choice != null,
            step = if (choice?.metadataIds.isNullOrEmpty()) ImportStep.SKIPPED else ImportStep.PLANNED,
            // What a person leaves out isn't a question anymore, but can also have been overlooked.
            problem = findProblem().takeIf { choice == null || (choice.metadataIds.isEmpty() && it in UNNEEDED_REASONS) },
        )

    /** Also why it stays out of the library, unless nobody would want it there. */
    private fun CheckedFile.findProblem(): AcquisitionReason? =
        when {
            // A smaller copy of an episode that is there isn't a question.
            problem == FileProblem.DUPLICATE -> AcquisitionReason.DUPLICATE

            problem != null -> problem.reason

            kind == FileKind.SAMPLE -> AcquisitionReason.SAMPLE

            kind == FileKind.EXTRA -> AcquisitionReason.EXTRA

            isVideo || kind == FileKind.SUBTITLE || kind in UNNEEDED_KINDS -> null

            else -> AcquisitionReason.NOT_SUPPORTED
        }

    private val CheckedFile.isVideo: Boolean
        get() = kind == FileKind.VIDEO || kind == FileKind.SAMPLE || kind == FileKind.EXTRA

    /** Nobody was asked about files that were left out. */
    private fun AcquisitionFileRow.keepAccepted(known: List<AcquisitionFileRow>): AcquisitionFileRow {
        val asked = known.find { it.fileIndex == fileIndex && it.sizeBytes == sizeBytes && it.step == ImportStep.PLANNED }
        val accepted = asked?.problem?.takeIf { it in ACCEPTABLE_REASONS }
        return if (accepted != null && step == ImportStep.PLANNED) copy(problem = accepted) else this
    }
}

/** By its name alone. */
internal fun findFileKind(path: String): AcquisitionFileKind =
    when (path.fileExtension) {
        in VIDEO_EXTENSIONS -> AcquisitionFileKind.VIDEO
        in SUBTITLE_EXTENSIONS -> AcquisitionFileKind.SUBTITLE
        else -> AcquisitionFileKind.OTHER
    }

/** For answers of the server. */
internal val String.shownName: String get() = fileName.withoutTags().filterNot(Char::isISOControl)

/** In the order in which the files of the show have them. */
internal fun ImportTitle.sort(ids: Collection<MetadataId>): List<MetadataId> {
    if (kind == MediaKind.MOVIE) return ids.distinct()
    val sorted = episodes.map { it.id }.filter { it in ids }
    return sorted + (ids.toSet() - sorted.toSet())
}

/** Null when it was stored by a newer version. */
internal fun decodeRelease(text: String): ReleaseName? =
    try {
        json.decodeFromString(ReleaseName.serializer(), text)
    } catch (_: SerializationException) {
        null
    }

/** What was stored about a file in the recycle bin. */
internal fun decodeFileRelease(text: String): MediaLinkReleaseRow? =
    try {
        json.decodeFromString(MediaLinkReleaseRow.serializer(), text)
    } catch (_: SerializationException) {
        null
    }

internal fun ReleaseName.encode(): String = json.encodeToString(ReleaseName.serializer(), this)
