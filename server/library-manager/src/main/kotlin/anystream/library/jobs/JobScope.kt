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
package anystream.library.jobs

import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MetadataDao
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.MediaType
import anystream.models.MetadataId
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/**
 * The (library, directory) pair every job is pinned to. Drives the
 * library/folder grouping the activity UI uses. See migration V4 and the
 * library/job re-architecture plan.
 */
data class JobScope(
    val libraryId: LibraryId,
    val directoryId: DirectoryId,
)

/**
 * Resolves a [CommandTarget] to the (library, directory) bucket the
 * resulting job should land in. Wraps the dao lookups so the
 * [anystream.library.CommandCoordinator] doesn't carry every dao itself
 * and so tests can pass an in-memory implementation.
 */
fun interface JobScopeResolver {
    suspend fun resolve(target: CommandTarget): JobScope?
}

@SingleIn(ServerScope::class)
@ContributesBinding(
    scope = ServerScope::class,
    binding = binding<JobScopeResolver>(),
)
@Inject
class DaoJobScopeResolver(
    private val libraryDao: LibraryDao,
    private val mediaLinkDao: MediaLinkDao,
    private val metadataDao: MetadataDao,
    private val wantedTitleDao: WantedTitleDao,
) : JobScopeResolver {
    override suspend fun resolve(target: CommandTarget): JobScope? =
        target.resolveScope(libraryDao, mediaLinkDao, metadataDao, wantedTitleDao)
}

/**
 * Resolve the scope a [CommandTarget] should land under at enqueue time.
 *
 * Every command runs against either a library, a directory, a media link, or
 * a metadata record. For library-wide commands the directory is the
 * library's first root directory. For directory-targeted commands the
 * directory is the target itself. For media-link / metadata commands we
 * walk to the containing directory through existing rows.
 *
 * Returns null when the target can't be resolved (e.g. unknown ids); the
 * caller turns that into [anystream.commands.RejectionReason.TargetNotFound].
 */
suspend fun CommandTarget.resolveScope(
    libraryDao: LibraryDao,
    mediaLinkDao: MediaLinkDao,
    metadataDao: MetadataDao,
    wantedTitleDao: WantedTitleDao,
): JobScope? =
    when (this) {
        is CommandTarget.Library -> {
            resolveLibraryScope(libraryDao, libraryId, path)
        }

        is CommandTarget.Directory -> {
            val directory = libraryDao.fetchDirectory(directoryId) ?: return null
            JobScope(directory.libraryId, directory.id)
        }

        is CommandTarget.MediaLink -> {
            val link = mediaLinkDao.findById(mediaLinkId) ?: return null
            val directory = libraryDao.fetchDirectory(link.directoryId) ?: return null
            JobScope(directory.libraryId, directory.id)
        }

        is CommandTarget.Metadata -> {
            // Manual refresh on an existing local metadata row: trace through any
            // media link to its directory. First-time imports (RemoteId form)
            // don't reach here from a route; they're enqueued by a worker that
            // already knows its own scope and threads it through directly.
            val links = mediaLinkDao.findByMetadataId(metadataId, ContentAccess.All)
            val link = links.firstOrNull() ?: when (metadataDao.findType(metadataId, ContentAccess.All)) {
                MediaType.TV_SHOW -> {
                    val files = mediaLinkDao
                        .findByRootMetadataIds(listOf(metadataId), ContentAccess.All)
                        // A refresh is what these wait for.
                        .ifEmpty { mediaLinkDao.findFilesMissingEpisode(metadataId) }
                    files.minByOrNull { it.id.value }
                }

                MediaType.TV_SEASON -> {
                    val episodes = metadataDao.findAllByParentIdAndType(metadataId, MediaType.TV_EPISODE)
                    mediaLinkDao.findByMetadataIds(episodes.map { it.id }, ContentAccess.All).minByOrNull { it.id.value }
                }

                MediaType.MUSIC_ALBUM -> {
                    mediaLinkDao.findByRootMetadataIds(listOf(metadataId), ContentAccess.All).minByOrNull { it.id.value }
                }

                MediaType.MUSIC_ARTIST -> {
                    val albums = metadataDao.findAllByParentIdAndType(metadataId, MediaType.MUSIC_ALBUM)
                    mediaLinkDao.findByRootMetadataIds(albums.map { it.id }, ContentAccess.All).minByOrNull { it.id.value }
                }

                else -> {
                    null
                }
            } ?: return resolveScopeWithoutFile(metadataId, libraryDao, wantedTitleDao)
            val directory = libraryDao.fetchDirectory(link.directoryId) ?: return null
            JobScope(directory.libraryId, directory.id)
        }
    }

/** Where the files of a wanted title will go. */
private suspend fun resolveScopeWithoutFile(
    metadataId: MetadataId,
    libraryDao: LibraryDao,
    wantedTitleDao: WantedTitleDao,
): JobScope? {
    val versions = wantedTitleDao.find(metadataId)?.versions.orEmpty()
    val folder = versions.firstNotNullOfOrNull { it.directoryId }?.let { libraryDao.fetchDirectory(it) }
    if (folder != null) return JobScope(folder.libraryId, folder.id)
    return versions.firstNotNullOfOrNull { resolveLibraryScope(libraryDao, it.libraryId, path = null) }
}

private suspend fun resolveLibraryScope(
    libraryDao: LibraryDao,
    libraryId: LibraryId,
    path: String?,
): JobScope? {
    // AddLibraryRoot variant carries the path of the new root directory.
    // We materialise the directory row up front so the resulting job has a
    // stable (library, directory) scope. The discoverer's
    // ensureRootDirectory is idempotent and will reuse the row at scan time.
    if (!path.isNullOrBlank()) {
        val existing = libraryDao.fetchDirectoryByPath(path)
        if (existing != null) {
            if (existing.libraryId != libraryId) return null
            return JobScope(libraryId, existing.id)
        }
        val created = libraryDao.insertDirectory(parentId = null, libraryId = libraryId, path = path)
        return JobScope(libraryId, created.id)
    }
    // Library-wide targets: pin to the first configured root
    // directory of the library so the work appears under a stable folder in
    // the activity UI.
    val firstRoot = libraryDao
        .fetchLibraryRootDirectories(libraryId)
        .minByOrNull { it.id.value }
        ?: return null
    return JobScope(libraryId, firstRoot.id)
}
