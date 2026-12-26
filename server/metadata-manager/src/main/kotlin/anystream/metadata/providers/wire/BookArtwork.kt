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
package anystream.metadata.providers.wire

import anystream.db.BookDetailsDao
import anystream.db.LOOK_UP_BOOKS_SETTING
import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.metadata.core.Artwork
import anystream.metadata.core.ArtworkSource
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.providers.openlibrary.coverUrl
import anystream.models.ImageType
import anystream.models.MediaType
import anystream.models.Metadata
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/** The covers of the editions of books and audiobooks, unless looking up books is turned off. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(scope = ServerScope::class, binding = binding<ArtworkSource>())
@Inject
class BookArtwork(
    private val dao: BookDetailsDao,
    private val settings: SettingsDao,
    private val catalog: BookCatalog,
) : ArtworkSource {
    override suspend fun find(title: Metadata): List<Artwork> {
        if (title.mediaType != MediaType.BOOK && title.mediaType != MediaType.AUDIOBOOK) return emptyList()
        if (!settings.getBoolean(LOOK_UP_BOOKS_SETTING, default = false)) return emptyList()
        val workId = dao.find(title.id)?.workId ?: return emptyList()
        return catalog.findCovers(workId).map { (id, language) ->
            val image = ProviderImageSource(coverUrl(id), ImageType.POSTER, thumbnailUrl = coverUrl(id, 'M'), language = language)
            Artwork(image) { catalog.loadCover(id) }
        }
    }
}
