package anystream.models

import kotlinx.serialization.Serializable
import kotlin.jvm.JvmInline

/**
 * A canonical identifier for a record from a remote provider.
 *
 * Wraps the canonical wire form `provider:kind:id` for movies and shows, and
 * `provider:kind:id-season` / `provider:kind:id-season-episode` when the id
 * refers to a TV season or episode.
 *
 * Examples:
 * - `wire:MOVIE:12345`
 * - `wire:TV:1399`
 * - `wire:TV:1399-1`
 * - `wire:TV:1399-1-3`
 *
 * The constructor does not validate. Use [parse] / [parseOrThrow] to construct
 * an instance from untrusted input.
 */
@JvmInline
@Serializable
value class RemoteId(val canonical: String) {

    val provider: String
        get() = canonical.substring(0, canonical.indexOf(':'))

    val kind: MediaKind
        get() {
            val first = canonical.indexOf(':')
            val second = canonical.indexOf(':', first + 1)
            return MediaKind.valueOf(canonical.substring(first + 1, second))
        }

    val id: String
        get() = parts().id

    val extras: RemoteIdExtras?
        get() = parts().extras

    fun format(): String = canonical

    override fun toString(): String = canonical

    private fun parts(): Parsed {
        val first = canonical.indexOf(':')
        val second = canonical.indexOf(':', first + 1)
        val rest = canonical.substring(second + 1)
        val kind = MediaKind.valueOf(canonical.substring(first + 1, second))
        return parseRest(kind, rest)
    }

    private data class Parsed(val id: String, val extras: RemoteIdExtras?)

    companion object {

        /**
         * Parse the canonical wire form. Returns `null` for malformed input.
         */
        fun parse(s: String): RemoteId? {
            val firstColon = s.indexOf(':')
            if (firstColon <= 0) return null
            val secondColon = s.indexOf(':', firstColon + 1)
            if (secondColon <= firstColon + 1) return null
            // Reject extra colons in the id segment.
            if (s.indexOf(':', secondColon + 1) != -1) return null

            val provider = s.substring(0, firstColon)
            val kindRaw = s.substring(firstColon + 1, secondColon)
            val rest = s.substring(secondColon + 1)
            if (provider.isEmpty() || kindRaw.isEmpty() || rest.isEmpty()) return null

            val kind = runCatching { MediaKind.valueOf(kindRaw) }.getOrNull() ?: return null
            // For TV, validate that any season/episode suffix is well-formed.
            if (kind == MediaKind.TV) {
                val parsed = parseRest(kind, rest)
                if (parsed.id.isEmpty()) return null
            }
            return RemoteId(s)
        }

        /**
         * Parse the canonical wire form. Throws [IllegalArgumentException] for
         * malformed input.
         */
        fun parseOrThrow(s: String): RemoteId =
            parse(s) ?: throw IllegalArgumentException("Malformed RemoteId: '$s'")

        private fun parseRest(kind: MediaKind, rest: String): Parsed {
            if (kind != MediaKind.TV) {
                return Parsed(rest, null)
            }
            // Peel up to two trailing integer suffixes as season / episode.
            val parts = rest.split('-')
            if (parts.isEmpty() || parts.first().isEmpty()) return Parsed("", null)
            val tail = mutableListOf<Int>()
            var cut = parts.size
            while (cut > 1 && tail.size < 2) {
                val candidate = parts[cut - 1]
                val n = candidate.toIntOrNull()
                if (n == null || n < 0 || candidate != n.toString()) break
                tail.add(0, n)
                cut--
            }
            val baseId = parts.subList(0, cut).joinToString("-")
            val extras = when (tail.size) {
                0 -> null
                1 -> RemoteIdExtras.TvShowExtras(seasonNumber = tail[0], episodeNumber = null)
                2 -> RemoteIdExtras.TvShowExtras(seasonNumber = tail[0], episodeNumber = tail[1])
                else -> null
            }
            return Parsed(baseId, extras)
        }
    }
}

@Serializable
sealed interface RemoteIdExtras {
    @Serializable
    data class TvShowExtras(
        val seasonNumber: Int? = null,
        val episodeNumber: Int? = null,
    ) : RemoteIdExtras
}
