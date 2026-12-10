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
package anystream.plugin.example

import anystream.plugin.api.MetadataProvider
import anystream.plugin.api.Picture
import anystream.plugin.api.PictureType
import anystream.plugin.api.Title
import anystream.plugin.api.TitleKind
import anystream.plugin.api.TitleMatch
import anystream.plugin.api.TitleQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readBytes
import kotlin.io.path.reader

/** What the server accepts, see [Title.id]. */
private val ID = Regex("[A-Za-z0-9._]{1,200}")

/**
 * Knows movies from text files in the [folder], for home videos that no website knows. The file `birthday.properties`
 * has lines like `name=Birthday` and `year=2024`, and next to it can be the picture `birthday.jpg`.
 * Names of files with spaces are ignored.
 */
internal class FolderMetadata(
    private val folder: Path,
) : MetadataProvider {
    override val kinds = setOf(TitleKind.MOVIE)

    override suspend fun search(query: TitleQuery): List<TitleMatch> =
        withContext(Dispatchers.IO) {
            if (!folder.isDirectory()) return@withContext emptyList()
            folder
                .listDirectoryEntries("*.properties")
                .map { it.nameWithoutExtension }
                .filter { ID.matches(it) }
                .mapNotNull { read(it) }
                .filter { it.name.contains(query.name, ignoreCase = true) }
                .sortedByDescending { it.year == query.year }
                .map { title ->
                    TitleMatch(title.id, title.name).apply {
                        year = title.year
                        overview = title.overview
                    }
                }
        }

    override suspend fun load(
        kind: TitleKind,
        id: String,
    ): Title? = withContext(Dispatchers.IO) { read(id) }

    /** The address is the one from [read]. */
    override suspend fun loadPicture(address: String): ByteArray? = withContext(Dispatchers.IO) { find(address)?.readBytes() }

    private fun read(id: String): Title? {
        val file = find("$id.properties") ?: return null
        val values = Properties().apply { file.reader().use { load(it) } }
        val name = values.getProperty("name") ?: return null
        val picture = "$id.jpg"
        return Title(id, name).apply {
            year = values.getProperty("year")?.trim()?.toIntOrNull()
            overview = values.getProperty("overview")
            genres = values
                .getProperty("genres")
                .orEmpty()
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (find(picture) != null) pictures = listOf(Picture(PictureType.POSTER, picture))
        }
    }

    /** Ids come from the outside, so they must not lead out of the [folder]. */
    private fun find(name: String): Path? = folder.resolve(name).takeIf { it.normalize().parent == folder.normalize() && it.exists() }
}
