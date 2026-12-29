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

import anystream.acquisition.AcquisitionException
import anystream.acquisition.decision.fileName
import anystream.acquisition.decision.isFromServer
import anystream.acquisition.decision.isSameAs
import anystream.acquisition.importing.TitleLoader
import anystream.acquisition.release.EpisodeMatch
import anystream.acquisition.release.ReleaseEpisodes
import anystream.acquisition.release.ReleaseName
import anystream.db.LibraryDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.ReplaceableFile
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.PresentFileVersion
import anystream.models.WantedTitleRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.PresentFileInfo
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Clock

internal val DOWNLOADED_KINDS = setOf(MediaKind.MOVIE, MediaKind.TV)

internal class FoundTarget(
    /** The movie or the show. */
    val title: Metadata,
    /** The movie, or the episodes in their order. */
    val items: List<MetadataId>,
    val libraryId: LibraryId,
    /** Null when the title isn't wanted in the library yet. */
    val version: WantedVersionRow?,
)

/** Finds out what a person wants to download something for. */
@SingleIn(ServerScope::class)
@Inject
class AcquisitionTargets(
    private val metadataDao: MetadataDao,
    private val libraryDao: LibraryDao,
    private val wantedDao: WantedTitleDao,
    private val itemDao: WantedItemDao,
    private val releaseDao: MediaLinkReleaseDao,
    private val profileDao: QualityProfileDao,
    private val titles: TitleLoader,
    private val clock: Clock,
) {
    /** Changes nothing. Throws an [AcquisitionException] when the user can't do that. */
    internal suspend fun find(
        target: AcquisitionTarget,
        access: ContentAccess,
    ): FoundTarget {
        val chosen = metadataDao.find(target.metadataId, access) ?: throw AcquisitionException(AcquisitionProblem.TITLE_NOT_FOUND)
        val title = chosen.rootId?.let { metadataDao.find(it) } ?: chosen
        val all = when (chosen.mediaType) {
            MediaType.MOVIE, MediaType.TV_EPISODE -> listOf(chosen)
            MediaType.TV_SEASON -> metadataDao.findAllByParentIdAndType(chosen.id, MediaType.TV_EPISODE)
            MediaType.TV_SHOW -> metadataDao.findAllByRootIdAndType(chosen.id, MediaType.TV_EPISODE)
            else -> throw AcquisitionException(AcquisitionProblem.TITLE_NOT_SUPPORTED)
        }.sortedWith(compareBy({ it.parentIndex }, { it.index })).map { it.id }
        val items = if (target.episodeIds.isEmpty()) all else all.filter { it in target.episodeIds }
        if (items.isEmpty() || (target.episodeIds.isNotEmpty() && items.size < target.episodeIds.size)) {
            throw AcquisitionException(AcquisitionProblem.EPISODES_NOT_FOUND)
        }

        val libraries = findLibraries(access).filter { it.mediaKind == title.mediaKind }
        val versions = wantedDao
            .find(title.id, access)
            ?.versions
            .orEmpty()
            .filter { version -> libraries.any { it.id == version.libraryId } }
        val version = target.versionId?.let { id ->
            versions.find { it.id == id && (target.libraryId == null || it.libraryId == target.libraryId) }
                ?: throw AcquisitionException(AcquisitionProblem.LIBRARY_NOT_ALLOWED)
        }
        val libraryId = version?.libraryId ?: target.libraryId ?: findLibrary(title.id, libraries, versions)
        if (libraries.none { it.id == libraryId }) throw AcquisitionException(AcquisitionProblem.LIBRARY_NOT_ALLOWED)
        return FoundTarget(title, items, libraryId, version ?: versions.firstOrNull { it.libraryId == libraryId })
    }

    /**
     * Only the episodes that the name of the release has, when a whole show or season was chosen for it. All that were chosen when
     * the name isn't clear or says something else, which the files tell later.
     */
    internal suspend fun findItems(
        found: FoundTarget,
        target: AcquisitionTarget,
        release: ReleaseName?,
    ): List<MetadataId> {
        val isNumbered = when (release?.episodes) {
            is ReleaseEpisodes.Numbers, is ReleaseEpisodes.AirDate, is ReleaseEpisodes.Seasons -> true
            else -> false
        }
        if (release == null || !isNumbered || target.episodeIds.isNotEmpty() || found.items.size < 2) return found.items
        val match = titles.load(found.title.id)?.numbers?.match(release) as? EpisodeMatch.Certain ?: return found.items
        return found.items.filter { it in match.episodes }.ifEmpty { found.items }
    }

    /**
     * What a download for the target could replace: files that only have what it brings, and that belong to no other version. Empty when
     * it's going to be next to them.
     */
    suspend fun findPresentFiles(
        target: AcquisitionTarget,
        release: ReleaseName?,
        access: ContentAccess,
    ): List<PresentFileInfo> {
        val found = find(target, access)
        if (target.keepsOthers) return emptyList()
        val items = findItems(found, target, release).toSet()
        return findVideos(found)
            .filter { items.containsAll(it.titleIds) }
            .map { file -> file.link.run { PresentFileInfo(id, fileName, isOwn = !file.isFromServer, sizeBytes, modifiedAt) } }
            .sortedBy { it.name }
    }

    /**
     * The files that are there now, and whether the person has agreed to replace them. Throws an [AcquisitionException] when one of the
     * [agreed] files isn't what the person was shown anymore.
     */
    internal suspend fun findPresent(
        found: FoundTarget,
        target: AcquisitionTarget,
        agreed: List<PresentFileInfo>,
    ): List<PresentFileVersion> {
        val files = findVideos(found)
        val isChanged = !target.keepsOthers && agreed.any { shown -> files.none { shown.isSameAs(it.link) } }
        if (isChanged) throw AcquisitionException(AcquisitionProblem.FILES_CHANGED)
        val kept = itemDao
            .findAll(files.flatMap { it.titleIds }.distinct())
            .filter { it.versionId == found.version?.id && it.keepsFile }
            .map { it.metadataId }
            .toSet()
        return files.map { file ->
            val isAgreed = !target.keepsOthers && agreed.any { it.isSameAs(file.link) }
            file.link.run { PresentFileVersion(id, filePath, sizeBytes, modifiedAt, isAgreed, wasKept = file.titleIds.any(kept::contains)) }
        }
    }

    private suspend fun findVideos(found: FoundTarget): List<ReplaceableFile> {
        val others = wantedDao
            .find(found.title.id)
            ?.versions
            .orEmpty()
            .map { it.id } - setOfNotNull(found.version?.id)
        return releaseDao.findVideos(found.libraryId, found.items).filter { it.release?.versionId !in others }
    }

    /** Those with movies or shows that the user can use. */
    internal suspend fun findLibraries(access: ContentAccess): List<Library> =
        libraryDao.fetchLibraries().filter { it.mediaKind in DOWNLOADED_KINDS && access.allowsLibrary(it.id) }

    /** Where the title is wanted, else where its files are, else the only one. */
    private suspend fun findLibrary(
        titleId: MetadataId,
        libraries: List<Library>,
        versions: List<WantedVersionRow>,
    ): LibraryId {
        if (libraries.isEmpty()) throw AcquisitionException(AcquisitionProblem.LIBRARY_NOT_ALLOWED)
        val wanted = versions.map { it.libraryId }.distinct()
        val present = if (wanted.isEmpty() && libraries.size > 1) {
            val ids = metadataDao.findAllByRootIdAndType(titleId, MediaType.TV_EPISODE).map { it.id } + titleId
            libraries.map { it.id }.filter { releaseDao.findVideos(it, ids).isNotEmpty() }
        } else {
            emptyList()
        }
        return listOf(wanted, present, libraries.map { it.id }).first { it.isNotEmpty() }.singleOrNull()
            ?: throw AcquisitionException(AcquisitionProblem.LIBRARY_REQUIRED)
    }

    internal suspend fun findConfirmedOrder(target: FoundTarget): String? = wantedDao.find(target.title.id)?.title?.confirmedOrder

    /** The version that the files will belong to. A new one isn't monitored, so nothing else is downloaded for it. */
    internal suspend fun addVersion(
        target: FoundTarget,
        requester: Requester,
    ): WantedVersionRow {
        target.version?.let { return it }
        val now = clock.now()
        val profile = profileDao.findDefault() ?: profileDao.findAll().first()
        return wantedDao.add(
            WantedTitleRow(metadataId = target.title.id, addedBy = requester.userId, addedAt = now),
            WantedVersionRow(
                id = WantedVersionId(ObjectId.next()),
                metadataId = target.title.id,
                libraryId = target.libraryId,
                qualityProfileId = profile.id,
                createdAt = now,
                isMonitored = false,
            ),
        )
    }
}
