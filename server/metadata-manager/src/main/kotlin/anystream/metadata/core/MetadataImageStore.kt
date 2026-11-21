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
import anystream.db.tables.references.METADATA_IMAGE
import anystream.di.DATA_PATH
import anystream.di.ServerScope
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.models.ImageType
import anystream.models.MetadataId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.createParentDirectories
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.writeBytes

@SingleIn(ServerScope::class)
@Inject
class MetadataImageStore(
    @param:Named(DATA_PATH)
    private val dataPath: Path,
    private val db: DSLContext,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    suspend fun save(
        metadataId: MetadataId,
        imageType: ImageType,
        bytes: ProviderImageBytes,
        source: ProviderId,
        sourceUrl: String?,
    ): WorkerOutcome<Path> {
        return try {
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
            db
                .insertInto(METADATA_IMAGE)
                .set(METADATA_IMAGE.METADATA_ID, metadataId)
                .set(METADATA_IMAGE.IMAGE_TYPE, imageType.name)
                .set(METADATA_IMAGE.CONTENT_HASH, hash)
                .set(METADATA_IMAGE.SOURCE, source.value)
                .set(METADATA_IMAGE.SOURCE_URL, sourceUrl)
                .set(METADATA_IMAGE.WIDTH, bytes.width)
                .set(METADATA_IMAGE.HEIGHT, bytes.height)
                .set(METADATA_IMAGE.BYTES, bytes.bytes.size.toLong())
                .set(METADATA_IMAGE.MIME_TYPE, bytes.mimeType)
                .set(METADATA_IMAGE.FETCHED_AT, now)
                .onConflict(METADATA_IMAGE.METADATA_ID, METADATA_IMAGE.IMAGE_TYPE, METADATA_IMAGE.CONTENT_HASH)
                .doUpdate()
                // The newest image is the one that is shown.
                .set(METADATA_IMAGE.FETCHED_AT, now)
                .executeAsync()
                .await()
            WorkerOutcome.Success(path)
        } catch (e: Throwable) {
            logger.warn("Failed to persist image for {} type={}", metadataId, imageType, e)
            WorkerOutcome.Failure.IoFailure(cause = e)
        }
    }

    suspend fun exists(
        metadataId: MetadataId,
        imageType: ImageType,
    ): Boolean = existingTypes(listOf(metadataId)).getOrDefault(metadataId, emptySet()).contains(imageType)

    /**
     * Bulk variant of [exists]. Returns the set of [ImageType]s already on
     * disk for each metadata id, in one query. The refresher uses this to
     * skip queueing redundant fetches for hundreds of records without paying
     * one round-trip per record.
     */
    suspend fun existingTypes(metadataIds: Collection<MetadataId>): Map<MetadataId, Set<ImageType>> {
        if (metadataIds.isEmpty()) return emptyMap()
        val rows = db
            .select(METADATA_IMAGE.METADATA_ID, METADATA_IMAGE.IMAGE_TYPE)
            .from(METADATA_IMAGE)
            .where(METADATA_IMAGE.METADATA_ID.`in`(metadataIds))
            .fetchAsync()
            .await()
        val out = HashMap<MetadataId, MutableSet<ImageType>>(metadataIds.size)
        for (row in rows) {
            val id = row.value1() ?: continue
            val type = row.value2()?.let { runCatching { ImageType.valueOf(it) }.getOrNull() } ?: continue
            out.getOrPut(id) { HashSet() }.add(type)
        }
        return out
    }

    suspend fun get(
        metadataId: MetadataId,
        imageType: ImageType,
    ): Path? {
        val record = db
            .select(METADATA_IMAGE.CONTENT_HASH, METADATA_IMAGE.MIME_TYPE)
            .from(METADATA_IMAGE)
            .where(METADATA_IMAGE.METADATA_ID.eq(metadataId))
            .and(METADATA_IMAGE.IMAGE_TYPE.eq(imageType.name))
            .orderBy(METADATA_IMAGE.FETCHED_AT.desc())
            .limit(1)
            .fetchAsync()
            .await()
            .firstOrNull() ?: return null
        val hash = record.getValue(METADATA_IMAGE.CONTENT_HASH) ?: return null
        val mime = record.getValue(METADATA_IMAGE.MIME_TYPE) ?: "application/octet-stream"
        val candidate = pathFor(metadataId, imageType, hash, extensionFor(mime))
        return candidate.takeIf { it.exists() }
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

        private val HEX = "0123456789abcdef".toCharArray()
    }
}
