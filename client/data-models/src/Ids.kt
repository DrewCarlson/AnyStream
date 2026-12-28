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
package anystream.models

import kotlinx.serialization.Serializable
import kotlin.jvm.JvmInline

interface IdBase {
    val value: String
}

@JvmInline @Serializable
value class UserId(
    override val value: String,
) : IdBase {
    override fun toString(): String = value
}

@JvmInline @Serializable
value class SessionId(
    override val value: String,
) : IdBase {
    override fun toString(): String = value
}

@JvmInline @Serializable
value class MetadataId(
    override val value: String,
) : IdBase {
    override fun toString(): String = value
}

@JvmInline @Serializable
value class MediaLinkId(
    override val value: String,
) : IdBase {
    override fun toString(): String = value
}

@JvmInline @Serializable
value class LibraryId(
    override val value: String,
) : IdBase {
    override fun toString(): String = value
}

@JvmInline @Serializable
value class DirectoryId(
    override val value: String,
) : IdBase {
    override fun toString(): String = value
}

@JvmInline @Serializable
value class TagId(
    override val value: String,
) : IdBase {
    override fun toString(): String = value
}

@JvmInline @Serializable
value class PlaybackStateId(
    override val value: String,
) : IdBase {
    override fun toString(): String = value
}

@JvmInline @Serializable
value class PlaybackSessionId(
    override val value: String,
) : IdBase {
    override fun toString(): String = value
}

@JvmInline @Serializable
value class StreamEncodingId(
    override val value: String,
) : IdBase {
    override fun toString(): String = value
}

/** A playlist of a user, or their watchlist. */
@JvmInline @Serializable
value class UserListId(
    override val value: String,
) : IdBase {
    override fun toString(): String = value
}

/** Of a [MediaCollection]. */
@JvmInline @Serializable
value class CollectionId(
    override val value: String,
) : IdBase {
    override fun toString(): String = value
}

/** Of the settings of a download client, not of a download in it. */
@JvmInline @Serializable
value class DownloadClientId(
    override val value: String,
) : IdBase {
    override fun toString(): String = value
}

@JvmInline @Serializable
value class QualityProfileId(
    override val value: String,
) : IdBase {
    override fun toString(): String = value
}

/** A version that is wanted of a title: library, folder and quality. */
@JvmInline @Serializable
value class WantedVersionId(
    override val value: String,
) : IdBase {
    override fun toString(): String = value
}

/** A download that the server takes care of. */
@JvmInline @Serializable
value class AcquisitionId(
    override val value: String,
) : IdBase {
    override fun toString(): String = value
}

/** A site that is searched for releases. */
@JvmInline @Serializable
value class ReleaseProviderId(
    override val value: String,
) : IdBase {
    override fun toString(): String = value
}

/** One search for releases, and what is left of its results for a download. */
@JvmInline @Serializable
value class ReleaseSearchId(
    override val value: String,
) : IdBase {
    override fun toString(): String = value
}

/** A replaced file that can still be restored. */
@JvmInline @Serializable
value class RecycledFileId(
    override val value: String,
) : IdBase {
    override fun toString(): String = value
}

/** Another program that something was taken over from. */
@JvmInline @Serializable
value class ImportSourceId(
    override val value: String,
) : IdBase {
    override fun toString(): String = value
}
