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

import anystream.db.tables.references.ACQUISITION
import anystream.db.tables.references.ACQUISITION_FILE
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.DOWNLOAD_CONVERSION
import anystream.db.tables.references.JOB
import anystream.db.tables.references.LIBRARY_RENAME
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.MEDIA_LINK_PROBLEM
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_COLLECTION
import anystream.db.tables.references.METADATA_COLLECTION_ITEM
import anystream.db.tables.references.METADATA_IMAGE
import anystream.db.tables.references.METADATA_NFO
import anystream.db.tables.references.ORIGINAL_FILE_NAME
import anystream.db.tables.references.PREPARED_VERSION
import anystream.db.tables.references.RECYCLED_FILE
import anystream.db.tables.references.THEME_MUSIC
import anystream.db.tables.references.WANTED_VERSION
import anystream.db.util.awaitFirst
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.DirectoryId
import anystream.models.ImportStep
import anystream.models.LibraryId
import anystream.models.LibraryRename
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.OriginalFileName
import anystream.models.PreparedVersionState
import anystream.models.UserId
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.DSLContext
import java.nio.file.Path

data class PathUpdate(
    val from: String,
    val to: String,
    val directoryId: DirectoryId?,
    val link: MediaLink?,
    val original: OriginalFileName?,
)

/** The same database transaction commits both the path mapping and the recovery marker. */
@SingleIn(ServerScope::class)
@Inject
class RenameDao(
    private val db: DSLContext,
) {
    suspend fun links(
        library: LibraryId,
        access: ContentAccess,
    ): List<MediaLink> =
        db
            .selectFrom(MEDIA_LINK)
            .where(
                MEDIA_LINK.DIRECTORY_ID.`in`(db.select(DIRECTORY.ID).from(DIRECTORY).where(DIRECTORY.LIBRARY_ID.eq(library))),
                access.allowsFile(),
            ).orderBy(MEDIA_LINK.FILE_PATH)
            .awaitInto()

    suspend fun originals(ids: Collection<MediaLinkId>): List<OriginalFileName> =
        ids.chunked(500).flatMap {
            db.selectFrom(ORIGINAL_FILE_NAME).where(ORIGINAL_FILE_NAME.MEDIA_LINK_ID.`in`(it)).awaitInto<OriginalFileName>()
        }

    suspend fun episodes(ids: Collection<MediaLinkId>) =
        ids
            .chunked(500)
            .flatMap { chunk ->
                db
                    .select(MEDIA_LINK_EPISODE.MEDIA_LINK_ID, MEDIA_LINK_EPISODE.METADATA_ID)
                    .from(MEDIA_LINK_EPISODE)
                    .where(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.`in`(chunk))
                    .orderBy(MEDIA_LINK_EPISODE.POSITION)
                    .fetchAsync()
                    .await()
                    .map { it.value1()!! to it.value2()!! }
            }.groupBy({ it.first }, { it.second })

    suspend fun problems(ids: Collection<MediaLinkId>) =
        ids
            .chunked(500)
            .flatMap { chunk ->
                db
                    .select(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID, MEDIA_LINK_PROBLEM.CODE)
                    .from(MEDIA_LINK_PROBLEM)
                    .where(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID.`in`(chunk))
                    .fetchAsync()
                    .await()
                    .map { it.value1()!! to it.value2()!! }
            }.groupBy({ it.first }, { it.second })

    /** Same first collection as LibraryImportDao.findCollectionName, in batches for large libraries. */
    suspend fun collections(ids: Collection<MetadataId>): Map<MetadataId, String> =
        ids
            .chunked(500)
            .flatMap { batch ->
                db
                    .select(METADATA.ID, METADATA_COLLECTION.NAME)
                    .from(METADATA_COLLECTION)
                    .join(METADATA_COLLECTION_ITEM)
                    .on(METADATA_COLLECTION_ITEM.COLLECTION_ID.eq(METADATA_COLLECTION.ID))
                    .join(METADATA)
                    .on(METADATA.REMOTE_ID.eq(METADATA_COLLECTION_ITEM.REMOTE_ID))
                    .where(METADATA.ID.`in`(batch))
                    .orderBy(METADATA_COLLECTION.NAME)
                    .fetchAsync()
                    .await()
                    .map { it.value1()!! to it.value2()!! }
            }.distinctBy { it.first }
            .toMap()

    suspend fun sources(ids: Collection<MediaLinkId>) =
        ids
            .chunked(500)
            .flatMap { chunk ->
                db
                    .select(ACQUISITION_FILE.MEDIA_LINK_ID, ACQUISITION_FILE.TARGET_PATH, ACQUISITION_FILE.SOURCE_PATH)
                    .from(ACQUISITION_FILE)
                    .where(ACQUISITION_FILE.MEDIA_LINK_ID.`in`(chunk), ACQUISITION_FILE.STEP.eq(ImportStep.DONE))
                    .fetchAsync()
                    .await()
                    .map { (id, path, source) -> (id to path) to source }
            }.groupBy({ it.first }, { it.second })
            .mapValues { (_, paths) -> paths.distinct().singleOrNull() }

    suspend fun isBusy(
        library: LibraryId,
        paths: List<String>,
        ids: List<MediaLinkId>,
    ): Boolean {
        for (chunk in ids.chunked(400)) {
            if (db.fetchExists(JOB, JOB.TARGET_ID.`in`(chunk.map { it.value }).and(JOB.STATE.`in`("RUNNING", "PENDING")))) return true
            if (db.fetchExists(
                    PREPARED_VERSION,
                    PREPARED_VERSION.MEDIA_LINK_ID
                        .`in`(chunk)
                        .and(PREPARED_VERSION.STATE.eq(PreparedVersionState.QUEUED)),
                )
            ) {
                return true
            }
            if (db.fetchExists(
                    DOWNLOAD_CONVERSION,
                    DOWNLOAD_CONVERSION.MEDIA_LINK_ID
                        .`in`(chunk)
                        .and(DOWNLOAD_CONVERSION.SIZE_BYTES.isNull)
                        .and(DOWNLOAD_CONVERSION.PROBLEM.isNull),
                )
            ) {
                return true
            }
        }
        val active = AcquisitionState.entries.filter { !it.isFinal && it != AcquisitionState.SEEDING }
        if (db.fetchExists(ACQUISITION, ACQUISITION.LIBRARY_ID.eq(library).and(ACQUISITION.STATE.`in`(active)))) return true
        return paths.chunked(400).any { chunk ->
            db.fetchExists(JOB, JOB.TARGET_PATH.`in`(chunk).and(JOB.STATE.`in`("RUNNING", "PENDING"))) ||
                db.fetchExists(RECYCLED_FILE, RECYCLED_FILE.ORIGINAL_PATH.`in`(chunk)) ||
                db.fetchExists(
                    db
                        .selectOne()
                        .from(ACQUISITION_FILE)
                        .join(ACQUISITION)
                        .on(ACQUISITION.ID.eq(ACQUISITION_FILE.ACQUISITION_ID))
                        .where(
                            ACQUISITION_FILE.TARGET_PATH.`in`(chunk),
                            ACQUISITION.IS_BORROWED.isTrue.or(ACQUISITION_FILE.STEP.ne(ImportStep.DONE)),
                        ),
                )
        }
    }

    suspend fun begin(row: LibraryRename) {
        db.insertInto(LIBRARY_RENAME).set(db.newRecord(LIBRARY_RENAME, row)).awaitFirst()
    }

    suspend fun pending(): List<LibraryRename> = db.selectFrom(LIBRARY_RENAME).where(LIBRARY_RENAME.COMMITTED.isFalse).awaitInto()

    suspend fun history(
        owner: UserId,
        since: Long,
    ): List<LibraryRename> =
        db
            .selectFrom(LIBRARY_RENAME)
            .where(LIBRARY_RENAME.OWNER.eq(owner.value), LIBRARY_RENAME.STARTED.ge(since))
            .orderBy(LIBRARY_RENAME.STARTED.desc())
            .awaitInto()

    suspend fun prune(before: Long) {
        db.deleteFrom(LIBRARY_RENAME).where(LIBRARY_RENAME.COMMITTED.isTrue, LIBRARY_RENAME.STARTED.lt(before)).awaitFirst()
    }

    suspend fun pending(token: String): Boolean =
        db.fetchExists(LIBRARY_RENAME, LIBRARY_RENAME.TOKEN.eq(token).and(LIBRARY_RENAME.COMMITTED.isFalse))

    suspend fun rolledBack(token: String) {
        db.deleteFrom(LIBRARY_RENAME).where(LIBRARY_RENAME.TOKEN.eq(token), LIBRARY_RENAME.COMMITTED.isFalse).awaitFirst()
    }

    suspend fun commit(
        token: String,
        library: LibraryId,
        root: Path,
        rootId: DirectoryId,
        title: MetadataId?,
        created: List<Path>,
        updates: List<PathUpdate>,
    ) = db.transactionCoroutine { config ->
        val tx = config.dsl()
        for (path in created) {
            val parent = tx.directory(path.parent, library)
            tx
                .insertInto(DIRECTORY)
                .set(DIRECTORY.ID, DirectoryId(ObjectId.next()))
                .set(DIRECTORY.PARENT_ID, parent)
                .set(DIRECTORY.LIBRARY_ID, library)
                .set(DIRECTORY.FILE_PATH, path.toString())
                .execute()
        }
        for (change in updates) {
            val (from, to, directory, link, original) = change
            if (directory != null) {
                check(directory != rootId)
                check(
                    tx
                        .update(DIRECTORY)
                        .set(DIRECTORY.FILE_PATH, to)
                        .where(DIRECTORY.ID.eq(directory), DIRECTORY.LIBRARY_ID.eq(library), DIRECTORY.FILE_PATH.eq(from))
                        .execute() == 1,
                )
                val oldFolder = root.relativize(root.fileSystem.getPath(from)).joinToString("/")
                val newFolder = root.relativize(root.fileSystem.getPath(to)).joinToString("/")
                tx
                    .update(WANTED_VERSION)
                    .set(WANTED_VERSION.FOLDER, newFolder)
                    .where(
                        WANTED_VERSION.LIBRARY_ID.eq(library),
                        WANTED_VERSION.METADATA_ID.eq(checkNotNull(title)),
                        WANTED_VERSION.FOLDER.eq(oldFolder),
                        WANTED_VERSION.DIRECTORY_ID.eq(rootId).or(WANTED_VERSION.DIRECTORY_ID.isNull),
                    ).execute()
                continue
            }
            if (link != null) {
                val parent = tx.directory(root.fileSystem.getPath(to).parent, library)
                check(
                    tx
                        .update(MEDIA_LINK)
                        .set(MEDIA_LINK.FILE_PATH, to)
                        .set(MEDIA_LINK.DIRECTORY_ID, parent)
                        .where(
                            MEDIA_LINK.ID.eq(link.id),
                            MEDIA_LINK.FILE_PATH.eq(from),
                            MEDIA_LINK.DIRECTORY_ID.eq(link.directoryId),
                            MEDIA_LINK.UPDATED_AT.eq(link.updatedAt),
                            MEDIA_LINK.MISSING_SINCE.isNull,
                            MEDIA_LINK.METADATA_ID.isNotDistinctFrom(link.metadataId),
                            MEDIA_LINK.ROOT_METADATA_ID.isNotDistinctFrom(link.rootMetadataId),
                        ).execute() == 1,
                )
                if (original != null) {
                    tx
                        .insertInto(ORIGINAL_FILE_NAME)
                        .set(tx.newRecord(ORIGINAL_FILE_NAME, original))
                        .onConflict(ORIGINAL_FILE_NAME.MEDIA_LINK_ID)
                        .doUpdate()
                        .set(ORIGINAL_FILE_NAME.STEM, original.stem)
                        .set(ORIGINAL_FILE_NAME.FILE_IDENTITY, original.fileIdentity)
                        .execute()
                }
                tx
                    .update(ACQUISITION_FILE)
                    .set(ACQUISITION_FILE.TARGET_PATH, to)
                    .where(
                        ACQUISITION_FILE.TARGET_PATH.eq(from),
                        ACQUISITION_FILE.MEDIA_LINK_ID.eq(link.id),
                        ACQUISITION_FILE.STEP.eq(ImportStep.DONE),
                    ).execute()
            }
            tx
                .update(METADATA_IMAGE)
                .set(METADATA_IMAGE.LOCAL_PATH, to)
                .where(METADATA_IMAGE.LOCAL_PATH.eq(from))
                .execute()
            tx
                .update(METADATA_NFO)
                .set(METADATA_NFO.FILE_PATH, to)
                .where(METADATA_NFO.FILE_PATH.eq(from))
                .execute()
            tx
                .update(THEME_MUSIC)
                .set(THEME_MUSIC.FILE_PATH, to)
                .where(THEME_MUSIC.FILE_PATH.eq(from))
                .execute()
        }
        check(
            tx
                .update(LIBRARY_RENAME)
                .set(LIBRARY_RENAME.COMMITTED, true)
                .where(LIBRARY_RENAME.TOKEN.eq(token), LIBRARY_RENAME.COMMITTED.isFalse)
                .execute() == 1,
        )
    }

    private fun DSLContext.directory(
        path: Path,
        library: LibraryId,
    ): DirectoryId =
        checkNotNull(
            select(DIRECTORY.ID)
                .from(DIRECTORY)
                .where(DIRECTORY.FILE_PATH.eq(path.toString()), DIRECTORY.LIBRARY_ID.eq(library))
                .fetchOne(DIRECTORY.ID),
        )
}
