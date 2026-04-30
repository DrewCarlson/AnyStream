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

/**
 * A canonical identifier for a record from a remote provider.
 *
 * Wraps the canonical wire form `provider:kind:id` for movies and shows, and
 * `provider:kind:id-season` / `provider:kind:id-season-episode` when the id
 * refers to a TV season or episode.
 *
 * The canonical form uses a lowercase kind segment. [parse] accepts either
 * case and normalises to lowercase so legacy stored ids (`wire:tv:1399`) and
 * upper-case input (`wire:tv:1399`) refer to the same record.
 *
 * Examples:
 * - `wire:movie:12345`
 * - `wire:tv:1399`
 * - `wire:tv:1399-1`
 * - `wire:tv:1399-1-3`
 *
 * The constructor does not validate. Use [parse] / [parseOrThrow] to construct
 * an instance from untrusted input.
 */
@JvmInline
@Serializable
value class RemoteId(
    val canonical: String,
) {
    val provider: String
        get() = canonical.substring(0, canonical.indexOf(':'))

    val kind: MediaKind
        get() {
            val first = canonical.indexOf(':')
            val second = canonical.indexOf(':', first + 1)
            return MediaKind.valueOf(canonical.substring(first + 1, second).uppercase())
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
        val kind = MediaKind.valueOf(canonical.substring(first + 1, second).uppercase())
        return parseRest(kind, rest)
    }

    private data class Parsed(
        val id: String,
        val extras: RemoteIdExtras?,
    )

    companion object {
        /**
         * Parse the canonical wire form. Returns `null` for malformed input.
         * The kind segment is case-insensitive on input; the resulting
         * [canonical] always uses the lowercase form.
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

            val kind = runCatching { MediaKind.valueOf(kindRaw.uppercase()) }.getOrNull() ?: return null
            // For TV, validate that any season/episode suffix is well-formed.
            if (kind == MediaKind.TV) {
                val parsed = parseRest(kind, rest)
                if (parsed.id.isEmpty()) return null
            }
            val normalized = "$provider:${kind.name.lowercase()}:$rest"
            return RemoteId(normalized)
        }

        /**
         * Parse the canonical wire form. Throws [IllegalArgumentException] for
         * malformed input.
         */
        fun parseOrThrow(s: String): RemoteId = parse(s) ?: throw IllegalArgumentException("Malformed RemoteId: '$s'")

        private fun parseRest(
            kind: MediaKind,
            rest: String,
        ): Parsed {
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
