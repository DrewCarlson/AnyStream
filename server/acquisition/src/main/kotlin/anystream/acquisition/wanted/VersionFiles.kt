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

import anystream.acquisition.decision.BEST_FIRST
import anystream.acquisition.decision.FollowedGroup
import anystream.acquisition.decision.ImprovingTime
import anystream.acquisition.decision.PresentFile
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.UsualRuntimes
import anystream.acquisition.decision.grading
import anystream.acquisition.decision.isFromServer
import anystream.acquisition.decision.isPickedByPerson
import anystream.acquisition.decision.isQualityKnown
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
private val FILE_ORDER: Comparator<PresentVersionFile> = compareBy(BEST_FIRST) { it.present }

private class PresentVersionFile(
    val file: ReplaceableFile,
    val present: PresentFile,
)

/**
 * What the library has of a movie or episode in a version.
 *
 * @property state null without a file.
 * @property importedAt null for a file that the server didn't import. One that it may replace anyway counts from when that was allowed.
 * @property unbound the only file, which belongs to the version although that isn't stored yet.
 * @property replaceable those of the version that may go for a better one.
 * @property improvingTime when a better one is looked for, null for a profile without a policy and for a file that is good enough.
 */
internal class VersionFile(
    val state: WantedFileState?,
    val importedAt: Instant? = null,
    val unbound: ReplaceableFile? = null,
    val replaceable: List<ReplaceableFile> = emptyList(),
    val improvingTime: ImprovingTime? = null,
)

/** Finds out which files belong to a wanted version, and how good they are. */
internal class VersionFiles(
    private val clock: Clock,
) {
    private val parser = ReleaseParser(clock)

    /**
     * @param files all of the movie or episode in the library of the [version].
     * @param versions all of the title.
     * @param keepsFile whether a person has chosen the present file.
     * @param followed whose releases its season has.
     * @param replaceRequestedAt when a person has asked for one of the [followed] group instead.
     * @param ownFilesSince since when files are replaced that the server didn't download, null when they aren't.
     * @param runtimes without them, those files stay.
     */
    fun find(
        files: List<ReplaceableFile>,
        version: WantedVersionRow,
        versions: List<WantedVersionRow>,
        keepsFile: Boolean,
        profile: QualityProfile?,
        language: String?,
        followed: FollowedGroup? = null,
        replaceRequestedAt: Instant? = null,
        ownFilesSince: Instant? = null,
        runtimes: UsualRuntimes? = null,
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

                else -> describe(
                    listOf(only),
                    version,
                    profile,
                    language,
                    followed,
                    replaceRequestedAt,
                    ownFilesSince,
                    runtimes,
                ).let { VersionFile(it.state, it.importedAt, unbound = only, improvingTime = it.improvingTime) }
            }
        }
        // Nobody knows which one is the better one, so neither is replaced until a person has chosen.
        val hasUnbound = possible.size > bound.size && !keepsFile
        if (hasUnbound) return VersionFile(WantedFileState.UNCLEAR)
        return describe(bound, version, profile, language, followed, replaceRequestedAt, ownFilesSince, runtimes)
    }

    private fun describe(
        files: List<ReplaceableFile>,
        version: WantedVersionRow,
        profile: QualityProfile?,
        language: String?,
        followed: FollowedGroup?,
        replaceRequestedAt: Instant?,
        ownFilesSince: Instant?,
        runtimes: UsualRuntimes?,
    ): VersionFile {
        if (profile == null) return VersionFile(WantedFileState.UNKNOWN_SOURCE)
        val described = files
            .map { file ->
                val present = file.toPresentFile(
                    versionId = version.id,
                    profile = profile,
                    originalLanguage = language,
                    nameOfFile = file.readName(),
                    followed = followed,
                    replaceRequestedAt = replaceRequestedAt,
                    ownFilesSince = ownFilesSince,
                    usualRuntime = runtimes?.find(file.titleIds),
                )
                PresentVersionFile(file, present)
            }
        val best = described.minWith(FILE_ORDER)
        val state = when {
            !best.present.isQualityKnown(profile) -> {
                WantedFileState.UNKNOWN_SOURCE
            }

            // Only a person can replace a file in 3D, as policies take no other one and it isn't given up for a flat one.
            (profile.policy != null && best.present.release?.is3d == true) ||
                best.present.isPickedByPerson(profile) ||
                // The server never replaces a file of somebody else, unless the title allows it.
                (profile.policy != null && !best.file.isFromServer && !best.present.isBound) ||
                !profile.grading.replacesFiles ||
                profile.grading.isFinished(best.present, best.present.comparedSince, clock.now()) -> {
                WantedFileState.COMPLETE
            }

            else -> {
                WantedFileState.BELOW_TARGET
            }
        }
        val release = best.file.release
        val improvingTime = if (state == WantedFileState.BELOW_TARGET) {
            profile.grading.findImprovingTime(best.present.comparedSince)
        } else {
            null
        }
        val importedAt = if (release?.origin == ReleaseOrigin.IMPORTED) release.importedAt else best.present.ownSince
        val replaceable = described.filter { it.present.isBound }.map { it.file }
        return VersionFile(state, importedAt, replaceable = replaceable, improvingTime = improvingTime)
    }

    /** The one that decides about the group of its season, null without any. */
    fun findFileOfGroup(
        files: List<ReplaceableFile>,
        version: WantedVersionRow,
        versions: List<WantedVersionRow>,
        profile: QualityProfile,
        language: String?,
        ownFilesSince: Instant? = null,
        runtimes: UsualRuntimes? = null,
    ): PresentFile? {
        val others = versions.map { it.id }.filter { it != version.id }.toSet()
        val possible = files.filter { it.release?.versionId !in others }
        return possible
            .filter { it.release?.versionId == version.id }
            .ifEmpty { possible }
            .map { file ->
                file.toPresentFile(
                    versionId = version.id,
                    profile = profile,
                    originalLanguage = language,
                    nameOfFile = file.readName(),
                    ownFilesSince = ownFilesSince,
                    usualRuntime = runtimes?.find(file.titleIds),
                )
            }.minWithOrNull(BEST_FIRST)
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
