package anystream.models

import kotlinx.serialization.Serializable

@Serializable
enum class ImageType {
    POSTER,
    BACKDROP,
    BANNER,
    LOGO,
    THUMB,
    ART,
    CLEARLOGO,
    PROFILE,
    ;

    companion object {
        /**
         * Map a legacy lowercase string literal (e.g. `"poster"`, `"backdrop"`)
         * onto an [ImageType]. Returns `null` for unrecognised input.
         *
         * Used by the metadata-image migration step to upgrade existing rows
         * that stored image type as a free-form string.
         */
        fun fromLegacyString(s: String): ImageType? {
            return when (s.trim().lowercase()) {
                "poster" -> POSTER
                "backdrop" -> BACKDROP
                "banner" -> BANNER
                "logo" -> LOGO
                "thumb", "thumbnail" -> THUMB
                "art", "fanart" -> ART
                "clearlogo" -> CLEARLOGO
                "profile" -> PROFILE
                else -> null
            }
        }
    }
}
