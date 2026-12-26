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
package anystream.presentation.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MIN_LETTER_TITLES
import anystream.presentation.core.latest
import kotlinx.coroutines.CancellationException

/**
 * Where each letter starts among the titles of [query]. Null until it's known, so that there can be room for them. Empty when a
 * letter leads nowhere, and with older servers.
 *
 * @param query null when something else than titles is listed.
 * @param version loads them again when it changes.
 */
@Composable
internal fun AnyStreamClient.loadLetters(
    libraryId: LibraryId,
    query: LibraryQuery?,
    total: Int,
    version: Any,
): Map<String, Int>? {
    if (query == null || query.sort != LibrarySort.TITLE || total < MIN_LETTER_TITLES) return emptyMap()
    val request = library.letters(libraryId, query)
    var hasFailed by remember(request) { mutableStateOf(false) }
    LaunchedEffect(request, total, version) {
        try {
            request.refresh()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // The list can be used without them.
            hasFailed = true
        }
    }
    return request.latest() ?: if (hasFailed) emptyMap() else null
}
