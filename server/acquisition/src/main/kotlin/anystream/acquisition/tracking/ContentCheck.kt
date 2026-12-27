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
package anystream.acquisition.tracking

import anystream.acquisition.download.ClientFile
import anystream.acquisition.download.withoutTags
import anystream.acquisition.importing.ImportTitle
import anystream.acquisition.importing.TitleLoader
import anystream.acquisition.importing.decodeRelease
import anystream.acquisition.importing.listFiles
import anystream.acquisition.release.CheckedFile
import anystream.acquisition.release.ExpectedContent
import anystream.acquisition.release.ExpectedEpisodes
import anystream.acquisition.release.FileListCheck
import anystream.acquisition.release.FileListResult
import anystream.acquisition.release.FileProblem
import anystream.acquisition.release.ReleaseEpisodes
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.ReleaseParser
import anystream.db.AcquisitionDao
import anystream.di.ServerScope
import anystream.json
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.DownloadProtocol
import anystream.models.MetadataId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.SerializationException
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.fileSize
import kotlin.io.path.isRegularFile
import kotlin.streams.asSequence
import kotlin.time.Clock

/** What the files of a Usenet download show, before and after they are unpacked. Everything else is decided by its import. */
private val USENET_REASONS = setOf(AcquisitionReason.DANGEROUS_FILE, AcquisitionReason.ARCHIVE)

internal class ContentProblem(
    val reason: AcquisitionReason,
    /** The name of a file. */
    val detail: String?,
)

internal class ContentResult(
    /** Null when nothing is surely wrong. */
    val problem: ContentProblem?,
    /** Videos of a pack that nobody wants. */
    val skippedFiles: Set<Int> = emptySet(),
    /** Episodes that it surely doesn't have. */
    val missingItems: Set<MetadataId> = emptySet(),
)

/** Looks into downloads, so that wrong ones are refused before their data is loaded. */
@SingleIn(ServerScope::class)
@Inject
class ContentCheck(
    private val dao: AcquisitionDao,
    private val titles: TitleLoader,
    clock: Clock,
) {
    private val parser = ReleaseParser(clock)
    private val check = FileListCheck(parser)

    internal suspend fun check(
        acquisition: AcquisitionRow,
        files: List<ClientFile>,
    ): ContentResult {
        val title = acquisition.metadataId?.let { titles.load(it) }
        // Without the title, only what no title may have is known.
        val expected = title?.let { findExpected(acquisition, it) } ?: ExpectedContent(acquisition.protocol)
        val result = check.check(files, expected)
        val assigned = dao
            .findFiles(acquisition.id)
            .filter { it.isAssigned }
            .map { it.fileIndex }
            .toSet()
        val problem = result.problem?.takeIf {
            when {
                // A person has decided what the files are.
                assigned.isNotEmpty() -> it.reason == AcquisitionReason.DANGEROUS_FILE

                // Its names are often random, and the videos are still in archives.
                acquisition.protocol == DownloadProtocol.USENET -> it.reason in USENET_REASONS

                it.reason == AcquisitionReason.DANGEROUS_FILE -> true

                else -> title != null && isSure(it, result)
            }
        }
        val others = if (title == null) emptyList() else result.files.filter { it.problem == FileProblem.OTHER_CONTENT && it.isSure() }
        return ContentResult(
            problem = problem?.toProblem(result),
            skippedFiles = if (result.isAccepted) others.map { it.file.index }.toSet() - assigned else emptySet(),
            missingItems = if (acquisition.protocol == DownloadProtocol.TORRENT) result.findMissing(assigned) else emptySet(),
        )
    }

    /** Only when it's known what each video is, and never those that a person has assigned. */
    private fun FileListResult.findMissing(assigned: Set<Int>): Set<MetadataId> {
        val isClear = isAccepted && assigned.isEmpty() && files.none { it.problem == FileProblem.UNCLEAR_EPISODE }
        return if (isClear) missingEpisodes.toSet() else emptySet()
    }

    /** What the client has unpacked. Null when it's fine or can't be read, which the import finds out. */
    internal suspend fun checkFinished(
        acquisition: AcquisitionRow,
        folder: Path,
    ): ContentProblem? {
        val files = runInterruptible(Dispatchers.IO) {
            try {
                listFiles(folder)
            } catch (_: IOException) {
                emptyList()
            } catch (_: UncheckedIOException) {
                emptyList()
            }
        }.ifEmpty { return null }
        val result = check.check(files, ExpectedContent(acquisition.protocol, isFinished = true))
        return result.problem?.takeIf { it.reason in USENET_REASONS }?.toProblem(result)
    }

    private suspend fun findExpected(
        acquisition: AcquisitionRow,
        title: ImportTitle,
    ): ExpectedContent {
        val numbers = title.numbers
            ?: return ExpectedContent(acquisition.protocol, runtimeMinutes = title.runtime?.inWholeMinutes?.toInt())
        val items: Set<MetadataId> = dao.findItems(acquisition.id).map { it.metadataId }.toSet()
        // The shortest one, as special episodes take longer.
        val runtime = items.mapNotNull { title.findEpisode(it)?.runtime }.minOrNull() ?: title.runtime
        return ExpectedContent(
            protocol = acquisition.protocol,
            episodes = ExpectedEpisodes(items, numbers, acquisition.readRelease()),
            runtimeMinutes = runtime?.inWholeMinutes?.toInt(),
        )
    }

    /** What isn't clear doesn't stop a download, as a person can still assign its files. */
    private fun isSure(
        problem: FileProblem,
        result: FileListResult,
    ): Boolean =
        when (problem) {
            FileProblem.OTHER_CONTENT -> result.causes.all { it.isSure() }
            else -> problem.reason != AcquisitionReason.FILES_UNCLEAR
        }

    /** Anime often has names for its seasons, whose episodes start with 1 again. */
    private fun CheckedFile.isSure(): Boolean =
        when (parser.parseFile(file.path.replace('\\', '/').substringAfterLast('/')).episodes) {
            null, is ReleaseEpisodes.Numbers, is ReleaseEpisodes.AirDate -> true
            else -> false
        }

    private fun FileProblem.toProblem(result: FileListResult): ContentProblem {
        val name = result.causes
            .firstOrNull()
            ?.file
            ?.path
        return ContentProblem(
            reason,
            name
                ?.replace('\\', '/')
                ?.substringAfterLast('/')
                ?.withoutTags()
                ?.filterNot(Char::isISOControl),
        )
    }
}

/** The name of a magnet link without one, until its metadata has arrived. */
internal const val UNNAMED_RELEASE = "Download"

/** What the name says, as it's stored. Null when it says nothing. */
internal fun ReleaseParser.readName(name: String): String? = parse(name)?.let { json.encodeToString(ReleaseName.serializer(), it) }

/** What was read from the name. Null when nothing was, or by a newer version. */
internal fun AcquisitionRow.readRelease(): ReleaseName? = release?.let(::decodeRelease)
