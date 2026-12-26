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
package anystream.metadata.core

import anystream.commands.WorkerOutcome
import anystream.db.tables.records.MetadataImageRecord
import anystream.db.tables.references.METADATA_IMAGE
import anystream.db.util.isWithinPath
import anystream.di.DATA_PATH
import anystream.di.ServerScope
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.models.ImageType
import anystream.models.MetadataId
import anystream.models.api.LOCAL_IMAGE_PREFIX
import anystream.util.RemovedFiles
import anystream.util.StoredFiles
import anystream.util.removeUnusedFiles
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.createParentDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.name
import kotlin.io.path.writeBytes
import kotlin.time.Instant

private val IMAGE_FOLDERS = ImageType.entries.map { it.name.lowercase() }

/** Pictures that a user uploaded, or chose from those of a provider. They are only shown while they are chosen. */
val USER_IMAGE = ProviderId("user")

/** Pictures that are only next to the files. Those with a [StoredImage.localPath] are shown instead of others of a provider. */
val LOCAL_IMAGE = ProviderId("local")

/** Those that are read from the files of music and books. */
private val FILE_SOURCES = setOf(ProviderId("music"), ProviderId("book"))

class StoredImage(
    val metadataId: MetadataId,
    /** Of its content. */
    val hash: String,
    val type: ImageType,
    val source: ProviderId,
    val sourceUrl: String?,
    /** The file next to the media with the same picture, also when a provider has it. */
    val localPath: String?,
    val localReadAt: Long?,
    val path: Path,
    val mimeType: String,
    val width: Int?,
    val height: Int?,
    val bytes: Long?,
    val fetchedAt: Long,
    /** By a user. */
    val isSelected: Boolean,
    /** Has to be shown with it. */
    val credit: String?,
) {
    val isFromFiles: Boolean
        get() = localPath != null || source in FILE_SOURCES || sourceUrl?.startsWith(LOCAL_IMAGE_PREFIX) == true
}

@SingleIn(ServerScope::class)
@Inject
class MetadataImageStore(
    @param:Named(DATA_PATH)
    private val dataPath: Path,
    private val db: DSLContext,
) {
    private data class PictureKey(
        val metadataId: String,
        val folder: String,
        val hash: String,
    )

    private val logger = LoggerFactory.getLogger(this::class.java)

    /** A picture must not be deleted while the same one is saved or chosen. */
    private val fileMutex = Mutex()

    /** @param sourceUrl the path of the file for a [LOCAL_IMAGE]. */
    suspend fun save(
        metadataId: MetadataId,
        imageType: ImageType,
        bytes: ProviderImageBytes,
        source: ProviderId,
        sourceUrl: String?,
        credit: String? = null,
    ): WorkerOutcome<Path> =
        fileMutex.withLock {
            try {
                val hash = sha256Hex(bytes.bytes)
                val ext = extensionFor(bytes.mimeType)
                val path = withContext(Dispatchers.IO) {
                    pathFor(metadataId, imageType, hash, ext).also { p ->
                        p.createParentDirectories()
                        if (!p.exists() || p.fileSize() != bytes.bytes.size.toLong()) {
                            p.writeBytes(bytes.bytes)
                        }
                    }
                }
                val now = System.currentTimeMillis()
                // Having the same picture in another way doesn't take it away from its provider.
                val isProvided = source != LOCAL_IMAGE && source != USER_IMAGE
                val isNewSource = if (isProvided) {
                    METADATA_IMAGE.SOURCE.`in`(USER_IMAGE.value, LOCAL_IMAGE.value)
                } else {
                    DSL.falseCondition()
                }
                val localPath = sourceUrl.takeIf { source == LOCAL_IMAGE }
                val remoteUrl = sourceUrl.takeIf { source != LOCAL_IMAGE }
                val localReadAt = localPath?.let { now }
                db
                    .insertInto(METADATA_IMAGE)
                    .set(METADATA_IMAGE.METADATA_ID, metadataId)
                    .set(METADATA_IMAGE.IMAGE_TYPE, imageType.name)
                    .set(METADATA_IMAGE.CONTENT_HASH, hash)
                    .set(METADATA_IMAGE.SOURCE, source.value)
                    .set(METADATA_IMAGE.SOURCE_URL, remoteUrl)
                    .set(METADATA_IMAGE.WIDTH, bytes.width)
                    .set(METADATA_IMAGE.HEIGHT, bytes.height)
                    .set(METADATA_IMAGE.BYTES, bytes.bytes.size.toLong())
                    .set(METADATA_IMAGE.MIME_TYPE, bytes.mimeType)
                    .set(METADATA_IMAGE.FETCHED_AT, now)
                    .set(METADATA_IMAGE.LOCAL_PATH, localPath)
                    .set(METADATA_IMAGE.LOCAL_READ_AT, localReadAt)
                    .set(METADATA_IMAGE.CREDIT, credit)
                    .onConflict(METADATA_IMAGE.METADATA_ID, METADATA_IMAGE.IMAGE_TYPE, METADATA_IMAGE.CONTENT_HASH)
                    .doUpdate()
                    // The newest image of a provider is the one that is shown.
                    .set(METADATA_IMAGE.FETCHED_AT, if (isProvided) DSL.value(now) else METADATA_IMAGE.FETCHED_AT)
                    .set(METADATA_IMAGE.SOURCE, DSL.`when`(isNewSource, source.value).otherwise(METADATA_IMAGE.SOURCE))
                    .set(METADATA_IMAGE.SOURCE_URL, DSL.`when`(isNewSource, remoteUrl).otherwise(METADATA_IMAGE.SOURCE_URL))
                    .set(METADATA_IMAGE.LOCAL_PATH, DSL.coalesce(DSL.value(localPath), METADATA_IMAGE.LOCAL_PATH))
                    .set(METADATA_IMAGE.LOCAL_READ_AT, DSL.coalesce(DSL.value(localReadAt), METADATA_IMAGE.LOCAL_READ_AT))
                    .set(METADATA_IMAGE.CREDIT, DSL.coalesce(DSL.value(credit), METADATA_IMAGE.CREDIT))
                    .executeAsync()
                    .await()
                WorkerOutcome.Success(path)
            } catch (e: Throwable) {
                currentCoroutineContext().ensureActive()
                logger.warn("Failed to persist image for {} type={}", metadataId, imageType, e)
                WorkerOutcome.Failure.IoFailure(cause = e)
            }
        }

    /**
     * Returns the set of [ImageType]s of a provider that are already on
     * disk for each metadata id, in one query. The refresher uses this to
     * skip queueing redundant fetches for hundreds of records without paying
     * one round-trip per record.
     */
    suspend fun existingTypes(metadataIds: Collection<MetadataId>): Map<MetadataId, Set<ImageType>> {
        if (metadataIds.isEmpty()) return emptyMap()
        val images = db
            .selectFrom(METADATA_IMAGE)
            .where(
                METADATA_IMAGE.METADATA_ID.`in`(metadataIds),
                METADATA_IMAGE.SOURCE.notIn(USER_IMAGE.value, LOCAL_IMAGE.value),
            ).fetchAsync()
            .await()
            .mapNotNull { it.toStoredImage() }
        // Files can be missing after a backup of the database was restored.
        return withContext(Dispatchers.IO) { images.filter { it.path.exists() } }
            .groupBy(StoredImage::metadataId, StoredImage::type)
            .mapValues { (_, types) -> types.toSet() }
    }

    /** Which of the titles have a picture of this type, from anywhere. */
    suspend fun findWithImage(
        metadataIds: Collection<MetadataId>,
        imageType: ImageType,
    ): Set<MetadataId> {
        if (metadataIds.isEmpty()) return emptySet()
        return db
            .selectDistinct(METADATA_IMAGE.METADATA_ID)
            .from(METADATA_IMAGE)
            .where(METADATA_IMAGE.METADATA_ID.`in`(metadataIds), METADATA_IMAGE.IMAGE_TYPE.eq(imageType.name))
            .fetchAsync()
            .await()
            .mapNotNullTo(mutableSetOf()) { it.value1() }
    }

    /** The picture that is shown, or the one with the [hash]. */
    suspend fun get(
        metadataId: MetadataId,
        imageType: ImageType,
        hash: String? = null,
    ): StoredImage? {
        // Files can be missing after a backup of the database was restored.
        val images = findAll(metadataId, imageType).filter { it.path.exists() }
        return if (hash == null) images.shown(imageType) else images.firstOrNull { it.hash == hash }
    }

    /** The pictures of a title, the newest first. */
    suspend fun findAll(
        metadataId: MetadataId,
        imageType: ImageType? = null,
    ): List<StoredImage> =
        db
            .selectFrom(METADATA_IMAGE)
            .where(
                METADATA_IMAGE.METADATA_ID.eq(metadataId),
                imageType?.let { METADATA_IMAGE.IMAGE_TYPE.eq(it.name) } ?: DSL.noCondition(),
            ).orderBy(METADATA_IMAGE.FETCHED_AT.desc())
            .fetchAsync()
            .await()
            .mapNotNull { it.toStoredImage() }

    /** Shows the picture with the [hash], or the default when it is null. False when there is no such picture. */
    suspend fun select(
        metadataId: MetadataId,
        imageType: ImageType,
        hash: String?,
    ): Boolean =
        fileMutex.withLock {
            if (hash != null && get(metadataId, imageType, hash) == null) return false
            db
                .update(METADATA_IMAGE)
                .set(METADATA_IMAGE.SELECTED, if (hash == null) DSL.falseCondition() else METADATA_IMAGE.CONTENT_HASH.eq(hash))
                .where(METADATA_IMAGE.METADATA_ID.eq(metadataId), METADATA_IMAGE.IMAGE_TYPE.eq(imageType.name))
                .executeAsync()
                .await()
            true
        }

    /** The pictures that are next to files in [folder] or below it. */
    suspend fun findLocal(folder: String): List<StoredImage> =
        db
            .selectFrom(METADATA_IMAGE)
            .where(METADATA_IMAGE.LOCAL_PATH.isWithinPath(folder))
            .fetchAsync()
            .await()
            .mapNotNull { it.toStoredImage() }

    /** Forgets that [image] is next to the files. One that a provider has or a user chose stays. */
    suspend fun removeLocal(image: StoredImage) =
        fileMutex.withLock {
            val deleted = db
                .deleteFrom(METADATA_IMAGE)
                .where(isImage(image))
                .and(METADATA_IMAGE.SOURCE.eq(LOCAL_IMAGE.value))
                .and(METADATA_IMAGE.SELECTED.isFalse)
                .executeAsync()
                .await()
            if (deleted > 0) {
                deleteFiles(image)
            } else {
                db
                    .update(METADATA_IMAGE)
                    .set(
                        METADATA_IMAGE.SOURCE,
                        DSL.`when`(METADATA_IMAGE.SOURCE.eq(LOCAL_IMAGE.value), USER_IMAGE.value).otherwise(METADATA_IMAGE.SOURCE),
                    ).setNull(METADATA_IMAGE.LOCAL_PATH)
                    .setNull(METADATA_IMAGE.LOCAL_READ_AT)
                    .where(isImage(image))
                    .executeAsync()
                    .await()
            }
        }

    /** Deletes the pictures of a title that [source] has. One that a user chose or that is also next to the files stays. */
    suspend fun remove(
        metadataId: MetadataId,
        imageType: ImageType,
        source: ProviderId,
    ) = fileMutex.withLock {
        findAll(metadataId, imageType)
            .filter { it.source == source && !it.isSelected && it.localPath == null }
            .forEach { image ->
                db
                    .deleteFrom(METADATA_IMAGE)
                    .where(isImage(image))
                    .executeAsync()
                    .await()
                deleteFiles(image)
            }
    }

    private fun isImage(image: StoredImage): Condition =
        METADATA_IMAGE.METADATA_ID
            .eq(image.metadataId)
            .and(METADATA_IMAGE.IMAGE_TYPE.eq(image.type.name))
            .and(METADATA_IMAGE.CONTENT_HASH.eq(image.hash))

    private suspend fun deleteFiles(image: StoredImage) =
        withContext(Dispatchers.IO) {
            image.path.deleteIfExists()
            deleteScaled(image.path)
        }

    /**
     * Deletes the files of pictures that aren't in the database, also those of titles that still exist.
     *
     * @see removeUnusedFiles
     */
    suspend fun removeUnused(
        olderThan: Instant,
        allowsMany: Boolean,
    ): RemovedFiles =
        removeUnusedFiles(findStoredFiles(), olderThan, allowsMany, mutex = { fileMutex }) { keys ->
            db
                .select(METADATA_IMAGE.METADATA_ID, METADATA_IMAGE.IMAGE_TYPE, METADATA_IMAGE.CONTENT_HASH)
                .from(METADATA_IMAGE)
                .where(METADATA_IMAGE.METADATA_ID.`in`(keys.map { MetadataId(it.metadataId) }.distinct()))
                .fetchAsync()
                .await()
                .map { PictureKey(it.value1()!!.value, it.value2()!!.lowercase(), it.value3()!!) }
                .toSet()
        }

    private fun findStoredFiles(): Sequence<StoredFiles<PictureKey>> =
        dataPath.resolve("metadata").findBucketedFolders().flatMap { folder ->
            IMAGE_FOLDERS.flatMap { type ->
                folder.resolve(type).findPicturesByHash().map { (hash, files) ->
                    StoredFiles(PictureKey(folder.name, type, hash), folder, files)
                }
            }
        }

    private fun MetadataImageRecord.toStoredImage(): StoredImage? {
        val type = ImageType.entries.firstOrNull { it.name == imageType } ?: return null
        val mimeType = mimeType ?: "application/octet-stream"
        val extension = extensionFor(mimeType)
        return StoredImage(
            metadataId = metadataId,
            hash = contentHash,
            type = type,
            source = ProviderId(source),
            sourceUrl = sourceUrl,
            localPath = localPath,
            localReadAt = localReadAt,
            path = pathFor(metadataId, type, contentHash, extension),
            // Pictures without a usable type were always sent as a JPEG.
            mimeType = if (extension == "bin") "image/jpeg" else mimeType.substringBefore(';').trim(),
            width = width,
            height = height,
            bytes = bytes,
            fetchedAt = fetchedAt,
            isSelected = selected == true,
            credit = credit,
        )
    }

    private fun pathFor(
        metadataId: MetadataId,
        imageType: ImageType,
        contentHash: String,
        extension: String,
    ): Path =
        dataPath
            .resolve("metadata")
            .resolve(pathBucketFor(metadataId.value))
            .resolve(metadataId.value)
            .resolve(imageType.name.lowercase())
            .resolve("$contentHash.$extension")

    companion object {
        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                val v = b.toInt() and 0xff
                sb.append(HEX[v ushr 4])
                sb.append(HEX[v and 0x0f])
            }
            return sb.toString()
        }

        fun extensionFor(mimeType: String): String =
            when (mimeType.substringBefore(';').trim().lowercase()) {
                "image/jpeg", "image/jpg" -> "jpg"
                "image/png" -> "png"
                "image/webp" -> "webp"
                "image/gif" -> "gif"
                "image/avif" -> "avif"
                else -> "bin"
            }

        /** The one of these pictures of a title that is shown. */
        fun List<StoredImage>.shown(type: ImageType): StoredImage? {
            val images = filter { it.type == type }
            return images.firstOrNull { it.isSelected }
                ?: images.filter { it.localPath != null }.maxByOrNull { it.localReadAt ?: 0 }
                ?: images.filter { it.source != USER_IMAGE }.maxByOrNull { it.fetchedAt }
        }

        private val HEX = "0123456789abcdef".toCharArray()
    }
}
