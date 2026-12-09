/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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

import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/**
 * [Descriptor] identifies the file contents of a [MediaLink].
 */
enum class Descriptor {
    /**
     * A video file of any type, identified as usable based
     * on the file extension and known video file extensions.
     */
    VIDEO,

    /**
     * A video file of any type, identified as usable based
     * on the file extension and known audio file extensions.
     */
    AUDIO,

    /**
     * A subtitle file of any type, identified as usable based
     * on the file extension and known subtitle file extensions.
     */
    SUBTITLE,

    /**
     * An image file of any type, identified as usable based
     * on the file extension and known image file extensions.
     */
    IMAGE,

    /** A book or comic to read. */
    BOOK,

    ;

    fun isMediaFileLink(): Boolean {
        return this == AUDIO || this == VIDEO || this == BOOK
    }
}

/** The folders with the videos of DVDs and Blu-rays. */
internal val DISC_FOLDERS = setOf("VIDEO_TS", "BDMV")

/** Whether it is the folder of a DVD or Blu-ray, which is played like a file. */
val MediaLink.isDisc: Boolean
    get() = filePath.orEmpty().lastSegment().uppercase() in DISC_FOLDERS && descriptor == Descriptor.VIDEO

/** Discs are named after the folder around them, as their own is always called the same. */
val MediaLink.filename: String
    get() {
        val name = (filePath ?: "(no name)").lastSegment()
        return if (isDisc) {
            filePath
                .orEmpty()
                .dropLast(name.length + 1)
                .lastSegment()
                .ifEmpty { name }
        } else {
            name
        }
    }

internal fun String.lastSegment(): String = substringAfterLast('/').substringAfterLast('\\')

val MediaLink.fileExtension: String?
    get() = filename
        .substringAfterLast('.', "")
        .takeIf(String::isNotBlank)

fun MediaLink.typed(): MediaLinkTyped {
    return when (type) {
        MediaLinkType.DOWNLOAD -> LocalMediaLink(
            id = id,
            metadataId = metadataId,
            rootMetadataId = rootMetadataId,
            directoryId = directoryId,
            type = type,
            createdAt = createdAt,
            updatedAt = updatedAt,
            mediaKind = mediaKind,
            descriptor = descriptor,
            filePath = checkNotNull(filePath),
        )

        MediaLinkType.LOCAL -> LocalMediaLink(
            id = id,
            metadataId = metadataId,
            rootMetadataId = rootMetadataId,
            directoryId = directoryId,
            type = type,
            createdAt = createdAt,
            updatedAt = updatedAt,
            mediaKind = mediaKind,
            descriptor = descriptor,
            filePath = checkNotNull(filePath),
        )
    }
}

sealed class MediaLinkTyped {
    abstract val id: MediaLinkId
    abstract val metadataId: MetadataId?
    abstract val rootMetadataId: MetadataId?
    abstract val directoryId: DirectoryId
    abstract val createdAt: Instant
    abstract val mediaKind: MediaKind
    abstract val type: MediaLinkType
    abstract val updatedAt: Instant?
    abstract val filePath: String?
    abstract val descriptor: Descriptor
}

/**
 * A [MediaLink] that refers to a [filePath] on disk or network storage.
 */
@Poko
@Serializable
class LocalMediaLink(
    override val id: MediaLinkId,
    override val metadataId: MetadataId?,
    override val rootMetadataId: MetadataId? = null,
    override val directoryId: DirectoryId,
    override val type: MediaLinkType,
    override val createdAt: Instant,
    override val updatedAt: Instant,
    // override val addedByUserId: Int,
    override val mediaKind: MediaKind,
    override val descriptor: Descriptor,
    override val filePath: String,
) : MediaLinkTyped()

/**
 * A [MediaLink] that refers to a [fileIndex] within a
 * torrent, identified by the [infoHash].
 */
@Poko
@Serializable
class DownloadMediaLink(
    override val id: MediaLinkId,
    override val metadataId: MetadataId?,
    override val rootMetadataId: MetadataId? = null,
    override val directoryId: DirectoryId,
    override val type: MediaLinkType,
    override val createdAt: Instant,
    override val updatedAt: Instant,
    // override val addedByUserId: Int,
    override val mediaKind: MediaKind,
    override val descriptor: Descriptor,
    val infoHash: String,
    val fileIndex: Int?,
    override val filePath: String?,
) : MediaLinkTyped()
