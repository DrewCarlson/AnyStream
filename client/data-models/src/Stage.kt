package anystream.models

import kotlinx.serialization.Serializable

/**
 * Names of the pipeline stages a `MediaLink` flows through.
 *
 * See `docs/development/library-and-metadata-architecture-plan.md` §2.1.
 */
@Serializable
enum class Stage {
    DISCOVER,
    IDENTIFY,
    ANALYZE,
    ENRICH,
    REFRESH_METADATA,
    FETCH_IMAGE,
}
