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
package anystream.acquisition.download

/** What the clients of the server are created with. */
class DownloadClientConfig(
    val id: String,
    val name: String,
    /** Without a slash at the end. */
    val url: String,
    /** Null when the [secret] is an API key. */
    val username: String?,
    /** The password or the API key, not encrypted. */
    val secret: String?,
    /** What the server adds gets this category. */
    val category: String,
    /** Where to save, in the file system of the client. Null for the folder of the category. */
    val folder: String?,
) {
    override fun toString(): String = "DownloadClientConfig($id, $name)"
}
