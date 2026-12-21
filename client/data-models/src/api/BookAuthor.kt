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
package anystream.models.api

import anystream.models.TagId
import kotlinx.serialization.Serializable

/** What is known about somebody who wrote a book, apart from their name in the files. */
@Serializable
data class BookAuthor(
    /** Also of the picture, which has the type `authors`. */
    val id: TagId,
    val name: String,
    /** Can be empty. */
    val biography: String = "",
    val hasPicture: Boolean = false,
)
