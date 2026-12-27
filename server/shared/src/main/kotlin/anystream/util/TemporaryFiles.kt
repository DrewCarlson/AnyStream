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
package anystream.util

private const val START = ".anystream-"
private const val END = ".tmp"

/** The folder for replaced files in each library folder. */
const val RECYCLE_BIN = ".anystream-bin"

/** For a file that the server only needs for a moment, next to the files of a library. */
fun createTemporaryName(): String = START + ObjectId.next() + END

/** Whether a file or folder is never part of a library, like unfinished files, the recycle bin, and everything in it. */
fun isHiddenFromLibrary(name: String): Boolean = name.startsWith(START, ignoreCase = true) || name.endsWith(END, ignoreCase = true)
