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
package anystream.ui.platform

import androidx.compose.runtime.Composable

/** Writes a file to a place that the user chooses. */
internal class FileSaving(
    /**
     * Gets a name to suggest, and what writes the file part by part, so that it is never held in memory. False when the user
     * didn't choose a place. When it fails, no part of the file stays.
     */
    val save: suspend (name: String, write: suspend (onPart: suspend (ByteArray) -> Unit) -> Unit) -> Boolean,
)

/** Null where the system has no place for files to choose. */
@Composable
internal expect fun rememberFileSaving(): FileSaving?
