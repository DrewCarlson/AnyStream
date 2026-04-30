package anystream.models

import kotlinx.serialization.Serializable

/**
 * Depth hint controlling how a refresh cascades to descendants.
 *
 * See `docs/development/library-and-metadata-architecture-plan.md` §2.2 / §2.5.
 */
@Serializable
enum class RefreshDepth {
    SELF_ONLY,
    SELF_AND_DIRECT_CHILDREN,
    SELF_AND_DESCENDANTS,
}
