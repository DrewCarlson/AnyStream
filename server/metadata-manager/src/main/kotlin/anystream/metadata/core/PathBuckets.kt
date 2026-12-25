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

import anystream.util.listFolders
import java.nio.file.Path
import kotlin.io.path.name

/**
 * Compute a 2-hex-char bucket for the given id, used as a directory shard
 * to keep large `metadata/` and `previews/` parent directories from
 * accumulating tens of thousands of immediate children.
 *
 * The shard is the last two characters of [id]. AnyStream ids are
 * Mongo-style hex ObjectIds where the trailing bytes carry the per-insert
 * counter and are uniformly distributed; using a leading prefix would
 * cluster every id imported in the same second into the same shard.
 *
 * 256 shards is the natural fanout for two hex chars and is enough for any
 * realistic library size: 100k records average ~390 entries per shard,
 * well under the directory-listing degradation point of every modern
 * filesystem.
 *
 * Defensive: ids shorter than two characters fall back to a fixed bucket
 * so an unexpected RemoteId-form id passing through can't blow up the
 * path computation.
 */
fun pathBucketFor(id: String): String {
    val cleaned = id.lowercase()
    return if (cleaned.length >= 2) cleaned.takeLast(2) else FALLBACK_BUCKET
}

/** The folders of ids in this one, without those that aren't in their bucket. */
fun Path.findBucketedFolders(): Sequence<Path> =
    listFolders().asSequence().flatMap { bucket -> bucket.listFolders().filter { pathBucketFor(it.name) == bucket.name } }

/** Two hex chars; matches the shape of a real ObjectId-derived bucket. */
private const val FALLBACK_BUCKET = "00"
