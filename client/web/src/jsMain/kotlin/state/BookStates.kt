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
package anystream.state

import anystream.models.MetadataId
import anystream.models.UserMediaState
import anystream.models.api.Audiobook
import anystream.models.api.Book
import anystream.presentation.audiobook.mediaState
import anystream.presentation.books.mediaState

/** For [rememberWatchStates], books bring their own states. */
internal fun List<Book>.bookStates(): Map<MetadataId, UserMediaState> = associate { it.id to (it.mediaState ?: UserMediaState()) }

internal fun List<Audiobook>.audiobookStates(): Map<MetadataId, UserMediaState> =
    associate { it.id to (it.mediaState ?: UserMediaState()) }
