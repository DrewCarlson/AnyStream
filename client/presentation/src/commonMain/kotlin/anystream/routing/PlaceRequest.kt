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
package anystream.routing

/**
 * Asks a page to show a place, once. It isn't part of what the page is, so all requests are equal and a page that is open
 * already is found.
 *
 * @param id of a group or setting, null for the top.
 */
class PlaceRequest(
    val id: String?,
) {
    override fun equals(other: Any?): Boolean = other is PlaceRequest

    override fun hashCode(): Int = 0

    override fun toString(): String = "PlaceRequest($id)"
}
