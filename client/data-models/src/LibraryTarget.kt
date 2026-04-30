package anystream.models

import kotlinx.serialization.Serializable

/**
 * Target of a library-level command. Variants are nested to avoid colliding
 * with the existing `Library`, `Directory`, and `MediaLink` entity types in
 * `anystream.models`.
 */
@Serializable
sealed interface LibraryTarget {
    @Serializable
    data class Library(
        val id: LibraryId,
        val path: String?,
    ) : LibraryTarget

    @Serializable
    data class Directory(
        val id: DirectoryId,
    ) : LibraryTarget

    @Serializable
    data class MediaLink(
        val id: MediaLinkId,
    ) : LibraryTarget
}
