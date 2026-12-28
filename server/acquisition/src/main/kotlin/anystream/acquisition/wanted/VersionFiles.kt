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
package anystream.acquisition.wanted

import anystream.acquisition.decision.PresentFile
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.isKnown
import anystream.acquisition.decision.isTargetReached
import anystream.acquisition.decision.toPresentFile
import anystream.acquisition.importing.encode
import anystream.acquisition.release.ReleaseParser
import anystream.db.LibraryDao
import anystream.db.ReplaceableFile
import anystream.library.files.LibraryFiles
import anystream.models.LibraryId
import anystream.models.MediaLinkReleaseRow
import anystream.models.ReleaseOrigin
import anystream.models.WantedFileState
import anystream.models.WantedVersionRow
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.time.Clock
import kotlin.time.Instant

/** Files of a better quality are looked for first. */
private val FILE_ORDER = compareBy<PresentVersionFile> { it.present.tier ?: Int.MAX_VALUE }.thenByDescending { it.present.points ?: 0 }

private class PresentVersionFile(
    val file: ReplaceableFile,
    val present: PresentFile,
)

/**
 * What the library has of a movie or episode in a version.
 *
 * @property state null without a file.
 * @property importedAt null for a file that the server didn't import.
 * @property unbound the only file, which belongs to the version although that isn't stored yet.
 */
internal class VersionFile(
    val state: WantedFileState?,
    val importedAt: Instant? = null,
    val unbound: ReplaceableFile? = null,
)

/** Finds out which files belong to a wanted version, and how good they are. */
internal class VersionFiles(
    clock: Clock,
) {
    private val parser = ReleaseParser(clock)

    /**
     * @param files all of the movie or episode in the library of the [version].
     * @param versions all of the title.
     * @param keepsFile whether a person has chosen the present file.
     */
    fun find(
        files: List<ReplaceableFile>,
        version: WantedVersionRow,
        versions: List<WantedVersionRow>,
        keepsFile: Boolean,
        profile: QualityProfile?,
        language: String?,
    ): VersionFile {
        // A library of its own tells a version apart as well.
        val others = versions
            .filter { it.libraryId == version.libraryId && it.id != version.id }
            .map { it.id }
            .toSet()
        val possible = files.filter { it.release?.versionId !in others }
        val bound = possible.filter { it.release?.versionId == version.id }
        if (bound.isEmpty()) {
            val only = possible.singleOrNull()?.takeIf { others.isEmpty() }
            return when {
                possible.isEmpty() -> VersionFile(null)
                only == null -> VersionFile(WantedFileState.UNCLEAR)
                else -> describe(listOf(only), version, profile, language).let { VersionFile(it.state, it.importedAt, unbound = only) }
            }
        }
        // Nobody knows which one is the better one, so neither is replaced until a person has chosen.
        val hasUnbound = possible.size > bound.size && !keepsFile
        return if (hasUnbound) VersionFile(WantedFileState.UNCLEAR) else describe(bound, version, profile, language)
    }

    private fun describe(
        files: List<ReplaceableFile>,
        version: WantedVersionRow,
        profile: QualityProfile?,
        language: String?,
    ): VersionFile {
        if (profile == null) return VersionFile(WantedFileState.UNKNOWN_SOURCE)
        val best = files
            .map { PresentVersionFile(it, it.toPresentFile(version.id, profile, language, it.readName())) }
            .minWith(FILE_ORDER)
        val state = when {
            best.present.release
                ?.quality
                ?.isKnown != true -> WantedFileState.UNKNOWN_SOURCE

            profile.targetTier == null || profile.isTargetReached(best.present.tier, best.present.points) -> WantedFileState.COMPLETE

            else -> WantedFileState.BELOW_TARGET
        }
        val release = best.file.release
        return VersionFile(state, release?.importedAt?.takeIf { release.origin == ReleaseOrigin.IMPORTED })
    }

    /** What the name of a file says that nothing else is known about. */
    private fun ReplaceableFile.readName() = fileName.takeIf { release == null }?.let(parser::parseFile)

    private val ReplaceableFile.fileName: String?
        get() = link.filePath?.replace('\\', '/')?.substringAfterLast('/')

    /** The [file] as one of the [version]. What the name says is only used when nothing is stored about the file yet. */
    fun toRelease(
        file: ReplaceableFile,
        version: WantedVersionRow,
        profile: QualityProfile?,
    ): MediaLinkReleaseRow {
        val present = file.release
        if (present != null) return present.copy(versionId = version.id)
        val name = file.readName()
        return MediaLinkReleaseRow(
            mediaLinkId = file.link.id,
            versionId = version.id,
            origin = ReleaseOrigin.FILE_NAME,
            release = name?.encode(),
            tier = name?.let { profile?.tierOf(it.quality) },
        )
    }
}

/** Whether disks are there, asked only once for each folder. Only for one check, as they can go at any time. */
internal class CheckedDisks(
    private val libraryDao: LibraryDao,
    private val library: LibraryFiles,
    private val fs: FileSystem,
) {
    private val libraries = HashMap<LibraryId, Boolean>()
    private val folders = HashMap<Path, Boolean>()

    /** An empty mount point isn't a deleted file. */
    suspend fun isConnected(libraryId: LibraryId): Boolean =
        libraries.getOrPut(libraryId) {
            val roots = libraryDao.fetchLibraryRootDirectories(libraryId)
            roots.isNotEmpty() && roots.all { library.isConnected(fs.getPath(it.filePath)) }
        }

    /** A folder of the library can be a disk of its own. */
    suspend fun isConnected(filePath: String): Boolean {
        val path = fs.getPath(filePath)
        return folders.getOrPut(path.parent ?: path) { library.isConnected(path) }
    }
}
