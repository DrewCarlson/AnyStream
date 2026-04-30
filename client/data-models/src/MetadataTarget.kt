package anystream.models

import kotlinx.serialization.Serializable

/**
 * Target of a metadata-level command. Variants are nested for symmetry with
 * [LibraryTarget].
 */
@Serializable
sealed interface MetadataTarget {
    @Serializable
    data class Show(val id: MetadataId) : MetadataTarget

    @Serializable
    data class Season(val id: MetadataId) : MetadataTarget

    @Serializable
    data class Episode(val id: MetadataId) : MetadataTarget

    @Serializable
    data class Movie(val id: MetadataId) : MetadataTarget
}
