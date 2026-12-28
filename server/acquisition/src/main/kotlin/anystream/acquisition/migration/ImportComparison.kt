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

import anystream.models.api.ProgramPreviewGroup

/** Who has changed a value since the last import. */
enum class ValueChange {
    /** Nobody, or both in the same way. */
    NONE,

    /** Only the other program, so the server takes it over. */
    THERE,

    /** Only somebody here. It stays. */
    HERE,

    /** The value of the server stays, but people should know. */
    BOTH,
}

/**
 * @param known what the other program had the last time.
 * @param present what the server has.
 */
fun <T> compare(
    known: T,
    remote: T,
    present: T,
): ValueChange =
    when {
        remote == present -> ValueChange.NONE
        remote == known -> ValueChange.HERE
        present == known -> ValueChange.THERE
        else -> ValueChange.BOTH
    }

/**
 * What becomes of a value.
 *
 * @property value what the server has afterwards.
 * @property known what to remember of the other program. After changes on both sides it's the old one, so that people still see
 * the difference the next time.
 */
class MergedValue<T>(
    val change: ValueChange,
    val value: T,
    val known: T,
)

fun <T> merge(
    known: T,
    remote: T,
    present: T,
): MergedValue<T> =
    when (val change = compare(known, remote, present)) {
        ValueChange.NONE, ValueChange.HERE -> MergedValue(change, present, remote)
        ValueChange.THERE -> MergedValue(change, remote, remote)
        ValueChange.BOTH -> MergedValue(change, present, known)
    }

/** Of everything that belongs to one title. What can be taken over counts more than what can't. */
fun Collection<ValueChange>.toGroup(): ProgramPreviewGroup =
    when {
        ValueChange.THERE in this -> ProgramPreviewGroup.CHANGED
        ValueChange.BOTH in this -> ProgramPreviewGroup.BOTH_CHANGED
        else -> ProgramPreviewGroup.UNCHANGED
    }

private const val MISSING_ALLOWED = 0.1
private const val SAME_IDS_NEEDED = 0.5

/**
 * Whether so many movies are gone or have another id in the program that it's probably another one, or has lost its database.
 *
 * @param known the ids of the program by those of the movies, from the last import.
 * @param remote the same as it is now.
 */
fun looksLikeOtherProgram(
    known: Map<Int, Int>,
    remote: Map<Int, Int>,
): Boolean {
    if (known.isEmpty()) return false
    val missing = known.keys.count { it !in remote }
    val same = known.count { (movie, id) -> remote[movie] == id }
    return missing > known.size * MISSING_ALLOWED || same < known.size * SAME_IDS_NEEDED
}
