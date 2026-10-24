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

import anystream.db.tables.references.TAG
import anystream.di.DATA_PATH
import anystream.di.ServerScope
import anystream.models.TagId
import anystream.models.TagType
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jooq.DSLContext
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.io.path.*

@SingleIn(ServerScope::class)
@Inject
class PersonImageStore(
    @param:Named(DATA_PATH) private val dataPath: Path,
    private val db: DSLContext,
    private val httpClient: HttpClient,
) {
    private val locks = Array(32) { Mutex() }

    suspend fun get(personId: TagId): Path? =
        locks[(personId.hashCode() ushr 1) % locks.size].withLock {
            val url = db
                .select(TAG.PROFILE_IMAGE_URL)
                .from(TAG)
                .where(TAG.ID.eq(personId))
                .and(TAG.TYPE.eq(TagType.PERSON))
                .fetchAsync()
                .await()
                .firstOrNull()
                ?.value1() ?: return@withLock null
            val directory = dataPath.resolve("people").resolve(pathBucketFor(personId.value)).resolve(personId.value)
            val hash = MetadataImageStore.sha256Hex(url.toByteArray())
            val cached = withContext(Dispatchers.IO) {
                if (directory.exists()) directory.listDirectoryEntries("$hash.*").firstOrNull { it.extension != "tmp" } else null
            }
            if (cached != null) return@withLock cached
            val response = httpClient.get(url)
            if (!response.status.isSuccess()) return@withLock null
            val mime = response.contentType()?.withoutParameters()?.toString() ?: return@withLock null
            if (mime !in setOf("image/jpeg", "image/png", "image/webp", "image/gif", "image/avif")) return@withLock null
            val bytes = response.bodyAsBytes()
            if (bytes.isEmpty()) return@withLock null
            withContext(Dispatchers.IO) {
                directory.createDirectories()
                val path = directory.resolve("$hash.${MetadataImageStore.extensionFor(mime)}")
                val temporary = Files.createTempFile(directory, hash, ".tmp")
                try {
                    temporary.writeBytes(bytes)
                    Files.move(temporary, path, ATOMIC_MOVE, REPLACE_EXISTING)
                    directory.listDirectoryEntries().filter { it != path }.forEach { it.deleteIfExists() }
                    path
                } finally {
                    temporary.deleteIfExists()
                }
            }
        }
}
