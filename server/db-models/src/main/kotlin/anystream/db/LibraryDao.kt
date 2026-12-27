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

import anystream.db.tables.records.DirectoryRecord
import anystream.db.tables.records.LibraryRecord
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.LIBRARY
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.REMOVED_LIBRARY_FOLDER
import anystream.db.tables.references.SKIPPED_FILE
import anystream.db.tables.references.THEME_MUSIC
import anystream.db.util.*
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.Directory
import anystream.models.DirectoryId
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirst
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectOne
import org.jooq.kotlin.coroutines.transactionCoroutine

/** The default MediaKind's to create Libraries for in a new AnyStream instance */
private val DEFAULT_LIBRARIES = listOf(MediaKind.MOVIE, MediaKind.TV, MediaKind.MUSIC, MediaKind.AUDIOBOOK, MediaKind.BOOK)

@SingleIn(ServerScope::class)
@Inject
class LibraryDao(
    private val db: DSLContext,
) {
    /**
     * Insert a new Library for the MediaKind [kind].
     */
    suspend fun insertLibrary(
        kind: MediaKind,
        name: String = kind.libraryName,
    ): Library {
        val record = LibraryRecord(
            id = LibraryId(ObjectId.next()),
            mediaKind = kind,
            name = name,
        )
        return db.newRecordAsync(LIBRARY, record)
    }

    /**
     * Insert a new Directory for the [path] in the Library by [libraryId].
     */
    suspend fun insertDirectory(
        parentId: DirectoryId?,
        libraryId: LibraryId,
        path: String,
    ): Directory {
        // Set V2 column defaults explicitly so the inserted record's POJO
        // shape matches what a subsequent fetch would return; otherwise
        // round-trip equality fails because the DB stores DEFAULT 0 while
        // the constructed record kept nullable Int? columns at null.
        val record = DirectoryRecord(
            id = DirectoryId(ObjectId.next()),
            parentId = parentId,
            libraryId = libraryId,
            filePath = path,
            descendantCount = 0,
            descendantSizeBytes = 0L,
            lastScannedAt = null,
            createdAt = 0L,
            isMounted = false,
        )
        return db.newRecordAsync(DIRECTORY, record)
    }

    /**
     * Create the default libraries for a new AnyStream instance or do nothing
     * if any libraries already exist.
     *
     * @see DEFAULT_LIBRARIES for the actual default libraries to create.
     * @return true when the default libraries are created or false if none were created.
     */
    suspend fun insertDefaultLibraries(): Boolean {
        if (db.fetchCountAsync(LIBRARY) > 0) {
            return false
        }
        val inserts = DEFAULT_LIBRARIES.map { mediaKind ->
            LibraryRecord(
                id = LibraryId(ObjectId.next()),
                mediaKind = mediaKind,
                name = mediaKind.libraryName,
            )
        }
        return db
            .batchInsert(inserts)
            .executeAsync()
            .await()
            .isNotEmpty()
    }

    /**
     * Fetch all available [Library]s.
     */
    suspend fun all(): List<Library> {
        return db.selectFrom(LIBRARY).awaitInto()
    }

    /**
     * Fetch the [Library] by [libraryId] or null if not found.
     */
    suspend fun fetchLibrary(libraryId: LibraryId): Library? {
        return db
            .selectFrom(LIBRARY)
            .where(LIBRARY.ID.eq(libraryId))
            .awaitFirstOrNullInto()
    }

    suspend fun fetchLibraryForDirectory(directoryId: DirectoryId): Library? {
        return db
            .select(LIBRARY.asterisk())
            .from(LIBRARY)
            .join(DIRECTORY)
            .on(LIBRARY.ID.eq(DIRECTORY.LIBRARY_ID))
            .where(DIRECTORY.ID.eq(directoryId))
            .awaitFirstOrNullInto()
    }

    suspend fun fetchChildDirectories(directoryId: DirectoryId): List<Directory> {
        return db
            .select(DIRECTORY)
            .from(DIRECTORY)
            .where(DIRECTORY.PARENT_ID.eq(directoryId))
            .awaitInto()
    }

    /**
     * Fetch the [Directory] by the [path] or null if not found.
     */
    suspend fun fetchDirectoryByPath(path: String): Directory? {
        return db
            .selectFrom(DIRECTORY)
            .where(DIRECTORY.FILE_PATH.eq(path))
            .awaitFirstOrNullInto()
    }

    /**
     * Fetch all [Directory]s by the [libraryId].
     */
    suspend fun fetchDirectoriesByLibrary(libraryId: LibraryId): List<Directory> {
        return db
            .selectFrom(DIRECTORY)
            .where(DIRECTORY.LIBRARY_ID.eq(libraryId))
            .awaitInto()
    }

    suspend fun fetchDirectory(directoryId: DirectoryId): Directory? {
        return db
            .selectFrom(DIRECTORY)
            .where(DIRECTORY.ID.eq(directoryId))
            .awaitFirstOrNullInto()
    }

    suspend fun deleteDirectory(directoryId: DirectoryId): Boolean {
        return db
            .deleteFrom(DIRECTORY)
            .where(DIRECTORY.ID.eq(directoryId))
            .awaitFirstOrNull() == 1
    }

    /** Remembers that a user doesn't want the library folder at [path], see [fetchRemovedFolders]. */
    suspend fun addRemovedFolder(path: String) {
        db
            .insertInto(REMOVED_LIBRARY_FOLDER)
            .set(REMOVED_LIBRARY_FOLDER.FILE_PATH, path)
            .onConflictDoNothing()
            .awaitFirstOrNull()
    }

    /** The library folders that users removed, also when they added them again since. */
    suspend fun fetchRemovedFolders(): List<String> = db.select(REMOVED_LIBRARY_FOLDER.FILE_PATH).from(REMOVED_LIBRARY_FOLDER).awaitInto()

    /** Delete the directory at [basePath] and every directory nested below it. */
    suspend fun deleteDirectoriesByBasePath(
        basePath: String,
        excludedPaths: List<String> = emptyList(),
    ): List<DirectoryId> {
        val ids: List<DirectoryId> = db
            .select(DIRECTORY.ID)
            .from(DIRECTORY)
            .where(DIRECTORY.FILE_PATH.isWithinPath(basePath, excludedPaths))
            .awaitInto()

        // TODO: verify list of removed ids and filter the results
        val deleted = db
            .deleteFrom(DIRECTORY)
            .where(DIRECTORY.FILE_PATH.isWithinPath(basePath, excludedPaths))
            .awaitFirst() == ids.size

        return if (deleted) ids else emptyList()
    }

    /** Delete the directories at and below [basePath] without a file in or below them. */
    suspend fun deleteEmptyDirectories(
        basePath: String,
        excludedPaths: List<String> = emptyList(),
    ): List<DirectoryId> {
        val separator = if ('\\' in basePath && '/' !in basePath) '\\' else '/'
        val hasFile = exists(
            selectOne()
                .from(MEDIA_LINK)
                .where(
                    MEDIA_LINK.FILE_PATH.gt(DIRECTORY.FILE_PATH.concat("$separator")),
                    MEDIA_LINK.FILE_PATH.lt(DIRECTORY.FILE_PATH.concat("${separator + 1}")),
                ),
        )
        return db
            .deleteFrom(DIRECTORY)
            .where(DIRECTORY.FILE_PATH.isWithinPath(basePath, excludedPaths), DIRECTORY.PARENT_ID.isNotNull)
            .andNot(hasFile)
            .returningResult(DIRECTORY.ID)
            .awaitInto()
    }

    suspend fun setMounted(
        directoryId: DirectoryId,
        isMounted: Boolean,
    ) {
        db
            .update(DIRECTORY)
            .set(DIRECTORY.IS_MOUNTED, isMounted)
            .where(DIRECTORY.ID.eq(directoryId))
            .awaitFirstOrNull()
    }

    /** The library folders and all directories that were seen on a disk of their own. */
    suspend fun fetchRootsAndMounts(): List<Directory> =
        db.selectFrom(DIRECTORY).where(DIRECTORY.PARENT_ID.isNull.or(DIRECTORY.IS_MOUNTED)).awaitInto()

    suspend fun fetchLibraries(): List<Library> {
        return db.selectFrom(LIBRARY).awaitInto()
    }

    suspend fun fetchLibrariesAndRootDirectories(): Map<Library, Directory?> {
        return db
            .select(LIBRARY.asterisk())
            .from(LIBRARY)
            .join(DIRECTORY)
            .on(
                DIRECTORY.LIBRARY_ID
                    .eq(LIBRARY.ID)
                    .and(DIRECTORY.PARENT_ID.isNull),
            ).awaitIntoMap()
    }

    suspend fun fetchLibraryByPath(path: String): Library? {
        return db
            .selectFrom(LIBRARY)
            .where(
                LIBRARY.ID.eq(
                    select(DIRECTORY.LIBRARY_ID)
                        .from(DIRECTORY)
                        .where(DIRECTORY.FILE_PATH.eq(path)),
                ),
            ).awaitFirstOrNullInto()
    }

    suspend fun fetchLibraryRootDirectories(libraryId: LibraryId? = null): List<Directory> {
        return db
            .selectFrom(DIRECTORY)
            .where(DIRECTORY.PARENT_ID.isNull)
            .run {
                if (libraryId == null) {
                    this
                } else {
                    and(DIRECTORY.LIBRARY_ID.eq(libraryId))
                }
            }.awaitInto()
    }

    /** Remember the music in or below a folder for the page of its title, null when there is none anymore. */
    suspend fun saveTheme(
        directoryId: DirectoryId,
        filePath: String?,
    ) {
        val saved = db
            .select(THEME_MUSIC.FILE_PATH)
            .from(THEME_MUSIC)
            .where(THEME_MUSIC.DIRECTORY_ID.eq(directoryId))
            .awaitFirstOrNull()
            ?.value1()
        if (saved == filePath) return
        if (filePath == null) {
            db.deleteFrom(THEME_MUSIC).where(THEME_MUSIC.DIRECTORY_ID.eq(directoryId)).awaitFirstOrNull()
        } else {
            db
                .insertInto(THEME_MUSIC)
                .set(THEME_MUSIC.DIRECTORY_ID, directoryId)
                .set(THEME_MUSIC.FILE_PATH, filePath)
                .onConflict(THEME_MUSIC.DIRECTORY_ID)
                .doUpdate()
                .set(THEME_MUSIC.FILE_PATH, filePath)
                .awaitFirstOrNull()
        }
    }

    /** Remember how many files of each type in a folder aren't supported. */
    suspend fun saveSkippedFiles(
        directoryId: DirectoryId,
        counts: Map<String, Int>,
    ) {
        val saved = db
            .select(SKIPPED_FILE.EXTENSION, SKIPPED_FILE.FILE_COUNT)
            .from(SKIPPED_FILE)
            .where(SKIPPED_FILE.DIRECTORY_ID.eq(directoryId))
            .fetchAsync()
            .await()
            .associate { it.value1()!! to it.value2()!! }
        if (saved == counts) return
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx.deleteFrom(SKIPPED_FILE).where(SKIPPED_FILE.DIRECTORY_ID.eq(directoryId)).awaitFirstOrNull()
            counts.forEach { (extension, count) ->
                tx
                    .insertInto(SKIPPED_FILE)
                    .set(SKIPPED_FILE.DIRECTORY_ID, directoryId)
                    .set(SKIPPED_FILE.EXTENSION, extension)
                    .set(SKIPPED_FILE.FILE_COUNT, count)
                    .awaitFirstOrNull()
            }
        }
    }

    /** How many files of each type aren't supported in and below the folders of all libraries, by the ids of these. */
    suspend fun findSkippedFiles(): Map<DirectoryId, Map<String, Int>> {
        val rows = db
            .select(SKIPPED_FILE.DIRECTORY_ID, SKIPPED_FILE.EXTENSION, SKIPPED_FILE.FILE_COUNT)
            .from(SKIPPED_FILE)
            .fetchAsync()
            .await()
        if (rows.isEmpty()) return emptyMap()
        val parents = db
            .select(DIRECTORY.ID, DIRECTORY.PARENT_ID)
            .from(DIRECTORY)
            .fetchAsync()
            .await()
            .associate { it.value1()!! to it.value2() }
        return rows
            .groupBy { row -> generateSequence(row.value1()!!) { parents[it] }.last() }
            .mapValues { (_, files) -> files.groupingBy { it.value2()!! }.fold(0) { sum, row -> sum + row.value3()!! } }
    }

    /**
     * The music for the movie or show [titleId], null when there is none or the user can't see any of its files. It
     * is next to them or in a folder above, but the one of the library belongs to no title.
     */
    suspend fun findTheme(
        titleId: MetadataId,
        access: ContentAccess,
    ): String? {
        var directoryIds: List<DirectoryId> = db
            .selectDistinct(MEDIA_LINK.DIRECTORY_ID)
            .from(MEDIA_LINK)
            .where(
                MEDIA_LINK.ROOT_METADATA_ID.eq(titleId).or(MEDIA_LINK.METADATA_ID.eq(titleId)),
                MEDIA_LINK.EXTRA_TYPE.isNull,
                isPresent(),
                access.allowsFile(),
            ).awaitInto()
        while (directoryIds.isNotEmpty()) {
            val folders = db
                .select(DIRECTORY.PARENT_ID, THEME_MUSIC.FILE_PATH)
                .from(DIRECTORY)
                .leftJoin(THEME_MUSIC)
                .on(THEME_MUSIC.DIRECTORY_ID.eq(DIRECTORY.ID))
                .where(DIRECTORY.ID.`in`(directoryIds), DIRECTORY.PARENT_ID.isNotNull)
                .orderBy(DIRECTORY.FILE_PATH)
                .fetchAsync()
                .await()
            folders.firstNotNullOfOrNull { it.value2() }?.let { return it }
            directoryIds = folders.mapNotNull { it.value1() }.distinct()
        }
        return null
    }
}
