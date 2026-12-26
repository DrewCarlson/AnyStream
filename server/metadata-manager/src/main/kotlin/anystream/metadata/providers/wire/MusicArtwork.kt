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

import anystream.db.LOOK_UP_MUSIC_SETTING
import anystream.db.MusicDetailsDao
import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.metadata.core.Artwork
import anystream.metadata.core.ArtworkSource
import anystream.models.MediaType
import anystream.models.Metadata
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/** The covers of the editions of an album and the pictures of artists, unless looking up music is turned off and nobody has chosen them. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(scope = ServerScope::class, binding = binding<ArtworkSource>())
@Inject
class MusicArtwork(
    private val dao: MusicDetailsDao,
    private val settings: SettingsDao,
    private val catalog: MusicCatalog,
) : ArtworkSource {
    override suspend fun find(title: Metadata): List<Artwork> {
        val isAlbum = title.mediaType == MediaType.MUSIC_ALBUM
        if (!isAlbum && title.mediaType != MediaType.MUSIC_ARTIST) return emptyList()
        val details = dao.find(title.id)
        val isChosen = details?.isChosen == true
        if (!isChosen && !settings.getBoolean(LOOK_UP_MUSIC_SETTING, default = false)) return emptyList()
        val pictures = if (isAlbum) {
            details?.foundId?.let { catalog.findCovers(it) }
        } else {
            val artistId = details?.foundId?.takeIf { isChosen } ?: dao.findArtistId(title.id) ?: details?.foundId
            artistId?.let { id -> catalog.findArtistPictures(id, title.title.orEmpty().takeUnless { isChosen }) }
        }
        return pictures.orEmpty().map { Artwork(it) { catalog.loadArtwork(it) } }
    }
}
