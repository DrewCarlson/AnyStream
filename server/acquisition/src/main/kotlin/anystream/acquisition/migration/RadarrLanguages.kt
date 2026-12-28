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
package anystream.acquisition.migration

import anystream.acquisition.decision.AudioLanguage
import kotlinx.serialization.Serializable

@Serializable
class RadarrLanguage(
    val id: Int,
    @Serializable(CleanText::class)
    val name: String = "",
)

private const val ANY = -1
private const val ORIGINAL = -2

/** ISO 639-2/T. Variants of a language are the same one here. */
private val CODES = mapOf(
    1 to "eng",
    2 to "fra",
    3 to "spa",
    4 to "deu",
    5 to "ita",
    6 to "dan",
    7 to "nld",
    8 to "jpn",
    9 to "isl",
    10 to "zho",
    11 to "rus",
    12 to "pol",
    13 to "vie",
    14 to "swe",
    15 to "nor",
    16 to "fin",
    17 to "tur",
    18 to "por",
    19 to "nld",
    20 to "ell",
    21 to "kor",
    22 to "hun",
    23 to "heb",
    24 to "lit",
    25 to "ces",
    26 to "hin",
    27 to "ron",
    28 to "tha",
    29 to "bul",
    30 to "por",
    31 to "ara",
    32 to "ukr",
    33 to "fas",
    34 to "ben",
    35 to "slk",
    36 to "lav",
    37 to "spa",
    38 to "cat",
    39 to "hrv",
    40 to "srp",
    41 to "bos",
    42 to "est",
    43 to "tam",
    44 to "ind",
    45 to "tel",
    46 to "mkd",
    47 to "slv",
    48 to "mal",
    49 to "kan",
    50 to "sqi",
    51 to "afr",
    52 to "mar",
    53 to "tgl",
    54 to "urd",
    55 to "roh",
    56 to "mon",
    57 to "kat",
    58 to "gle",
)

/** The code of a language, null for one that isn't known or isn't a single one. */
fun findRadarrLanguage(id: Int): String? = CODES[id]

/** Null when the language isn't known. */
internal fun RadarrLanguage.toAudioLanguage(): AudioLanguage? =
    when (id) {
        ANY -> AudioLanguage.Any
        ORIGINAL -> AudioLanguage.Original
        else -> findRadarrLanguage(id)?.let(AudioLanguage::Chosen)
    }
