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
package anystream.db

import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.JOB
import anystream.db.tables.references.LIBRARY
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.di.ServerScope
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.DSLContext
import org.jooq.impl.DSL.coalesce

private const val CHUNK_SIZE = 200

/** What the server works on. */
sealed interface WorkTarget {
    data class File(
        val id: MediaLinkId,
    ) : WorkTarget

    /** @property id its remote id when it isn't in a library yet. */
    data class Title(
        val id: String,
    ) : WorkTarget

    data class Folder(
        val id: DirectoryId,
    ) : WorkTarget
}

/**
 * @property title the path when nothing else is known.
 * @property detail like "S1 · E2 · Pilot".
 * @property path of a file.
 * @property libraryName all of them when a title is in several.
 */
data class WorkTargetInfo(
    val title: String,
    val detail: String? = null,
    val path: String? = null,
    val mediaKind: MediaKind? = null,
    val libraryName: String? = null,
)

/** Finds out how files, titles and folders are called and where they belong. Those that are gone are left out. */
@SingleIn(ServerScope::class)
@Inject
class WorkTargetDao(
    private val db: DSLContext,
) {
    suspend fun describe(targets: Collection<WorkTarget>): Map<WorkTarget, WorkTargetInfo> =
        buildMap {
            targets.toSet().chunked(CHUNK_SIZE).forEach { chunk ->
                putAll(describeFiles(chunk.filterIsInstance<WorkTarget.File>().map { it.id }))
                val titles = chunk.filterIsInstance<WorkTarget.Title>().map { it.id }
                putAll(describeTitles(titles))
                putAll(describeNewTitles(titles.filter { WorkTarget.Title(it) !in this }))
                putAll(describeFolders(chunk.filterIsInstance<WorkTarget.Folder>().map { it.id }))
            }
        }

    suspend fun findLibraries(): Map<LibraryId, Pair<String?, MediaKind?>> =
        db
            .select(LIBRARY.ID, LIBRARY.NAME, LIBRARY.MEDIA_KIND)
            .from(LIBRARY)
            .fetchAsync()
            .await()
            .associate { (id, name, kind) -> id!! to (name to kind) }

    private suspend fun describeFiles(ids: Collection<MediaLinkId>): Map<WorkTarget, WorkTargetInfo> {
        if (ids.isEmpty()) return emptyMap()
        val root = METADATA.`as`("root")
        return db
            .select(MEDIA_LINK.ID, MEDIA_LINK.FILE_PATH, MEDIA_LINK.MEDIA_KIND, LIBRARY.NAME)
            .select(METADATA.MEDIA_TYPE, METADATA.TITLE, METADATA.PARENT_INDEX, METADATA.INDEX, root.TITLE)
            .from(MEDIA_LINK)
            .leftJoin(METADATA)
            .on(METADATA.ID.eq(MEDIA_LINK.METADATA_ID))
            .leftJoin(root)
            .on(root.ID.eq(METADATA.ROOT_ID))
            .leftJoin(DIRECTORY)
            .on(DIRECTORY.ID.eq(MEDIA_LINK.DIRECTORY_ID))
            .leftJoin(LIBRARY)
            .on(LIBRARY.ID.eq(DIRECTORY.LIBRARY_ID))
            .where(MEDIA_LINK.ID.`in`(ids))
            .fetchAsync()
            .await()
            .associate { record ->
                val path = record[MEDIA_LINK.FILE_PATH].orEmpty()
                val name = nameOf(
                    type = record[METADATA.MEDIA_TYPE],
                    title = record[METADATA.TITLE],
                    rootTitle = record[root.TITLE],
                    season = record[METADATA.PARENT_INDEX],
                    episode = record[METADATA.INDEX],
                )
                WorkTarget.File(record[MEDIA_LINK.ID]!!) to WorkTargetInfo(
                    title = name?.first ?: path,
                    detail = name?.second,
                    path = path,
                    mediaKind = record[MEDIA_LINK.MEDIA_KIND],
                    libraryName = record[LIBRARY.NAME],
                )
            }
    }

    private suspend fun describeTitles(ids: Collection<String>): Map<WorkTarget, WorkTargetInfo> {
        if (ids.isEmpty()) return emptyMap()
        val root = METADATA.`as`("root")
        val topId = coalesce(METADATA.ROOT_ID, METADATA.ID)
        val records = db
            .select(METADATA.ID, METADATA.REMOTE_ID, METADATA.MEDIA_KIND, topId)
            .select(METADATA.MEDIA_TYPE, METADATA.TITLE, METADATA.PARENT_INDEX, METADATA.INDEX, root.TITLE)
            .from(METADATA)
            .leftJoin(root)
            .on(root.ID.eq(METADATA.ROOT_ID))
            .where(METADATA.ID.`in`(ids.map(::MetadataId)).or(METADATA.REMOTE_ID.`in`(ids)))
            .fetchAsync()
            .await()
        val libraries = findLibraryNames(records.mapNotNull { it[topId] }.toSet())
        return buildMap {
            for (record in records) {
                val (title, detail) = nameOf(
                    type = record[METADATA.MEDIA_TYPE],
                    title = record[METADATA.TITLE],
                    rootTitle = record[root.TITLE],
                    season = record[METADATA.PARENT_INDEX],
                    episode = record[METADATA.INDEX],
                ) ?: continue
                val libraryName = libraries[record[topId]]?.sorted()?.joinToString(", ")
                val info = WorkTargetInfo(title, detail, mediaKind = record[METADATA.MEDIA_KIND], libraryName = libraryName)
                put(WorkTarget.Title(record[METADATA.ID]!!.value), info)
                record[METADATA.REMOTE_ID]?.let { put(WorkTarget.Title(it), info) }
            }
        }
    }

    private suspend fun findLibraryNames(titleIds: Set<MetadataId>): Map<MetadataId, List<String>> {
        if (titleIds.isEmpty()) return emptyMap()
        val titleId = coalesce(MEDIA_LINK.ROOT_METADATA_ID, MEDIA_LINK.METADATA_ID)
        return db
            .selectDistinct(titleId, LIBRARY.NAME)
            .from(MEDIA_LINK)
            .join(DIRECTORY)
            .on(DIRECTORY.ID.eq(MEDIA_LINK.DIRECTORY_ID))
            .join(LIBRARY)
            .on(LIBRARY.ID.eq(DIRECTORY.LIBRARY_ID))
            .where(MEDIA_LINK.ROOT_METADATA_ID.`in`(titleIds).or(MEDIA_LINK.METADATA_ID.`in`(titleIds)))
            .fetchAsync()
            .await()
            .mapNotNull { (id, name) -> if (id == null || name == null) null else id to name }
            .groupBy({ (id) -> id }) { (_, name) -> name }
    }

    /** A title that is loaded for the first time has no name yet, but a file waits for it. */
    private suspend fun describeNewTitles(ids: Collection<String>): Map<WorkTarget, WorkTargetInfo> {
        if (ids.isEmpty()) return emptyMap()
        val file = JOB.`as`("file")
        val waiting = db
            .select(JOB.TARGET_ID, file.TARGET_ID)
            .from(JOB)
            .join(file)
            .on(file.PARENT_JOB_ID.eq(JOB.ID))
            .where(JOB.TARGET_KIND.eq("METADATA"), JOB.TARGET_ID.`in`(ids), file.TARGET_KIND.eq("MEDIA_LINK"))
            .fetchAsync()
            .await()
            .associate { (titleId, fileId) -> titleId!! to WorkTarget.File(MediaLinkId(fileId!!)) }
        val files = describeFiles(waiting.values.map { it.id })
        return waiting.mapNotNull { (titleId, target) -> files[target]?.let { WorkTarget.Title(titleId) to it } }.toMap()
    }

    private suspend fun describeFolders(ids: Collection<DirectoryId>): Map<WorkTarget, WorkTargetInfo> {
        if (ids.isEmpty()) return emptyMap()
        return db
            .select(DIRECTORY.ID, DIRECTORY.FILE_PATH, LIBRARY.MEDIA_KIND, LIBRARY.NAME)
            .from(DIRECTORY)
            .leftJoin(LIBRARY)
            .on(LIBRARY.ID.eq(DIRECTORY.LIBRARY_ID))
            .where(DIRECTORY.ID.`in`(ids))
            .fetchAsync()
            .await()
            .associate { (id, path, kind, name) ->
                WorkTarget.Folder(id!!) to WorkTargetInfo(path.orEmpty(), mediaKind = kind, libraryName = name)
            }
    }
}

/** The title and which part of it is meant, null when it has no name. */
private fun nameOf(
    type: MediaType?,
    title: String?,
    rootTitle: String?,
    season: Int?,
    episode: Int?,
): Pair<String, String?>? {
    val name = title?.takeIf { it.isNotBlank() }
    val rootName = rootTitle?.takeIf { it.isNotBlank() }
    return when {
        rootName == null -> {
            name?.let { it to null }
        }

        type == MediaType.TV_EPISODE -> {
            val number = listOfNotNull(season?.let { "S$it" }, episode?.let { "E$it" })
            rootName to (number + listOfNotNull(name)).joinToString(" · ").ifEmpty { null }
        }

        type == MediaType.TV_SEASON -> {
            rootName to name
        }

        // Like an album or a track, with its artist.
        else -> {
            (name ?: rootName) to rootName.takeIf { name != null }
        }
    }
}
