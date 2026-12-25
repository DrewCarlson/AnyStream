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
package anystream.service.subtitles

import anystream.di.ServerScope
import anystream.models.api.OnlineSubtitle
import anystream.service.plugins.Plugins
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** Finds subtitles at the provider of the server and those of plugins. */
@SingleIn(ServerScope::class)
@Inject
class SubtitleProviders(
    private val builtIn: SubtitleProvider,
    private val plugins: Plugins,
) {
    /** What an administrator has to do before any of them can be used, null when nothing is missing. */
    suspend fun findProblem(): String? = if (plugins.subtitleProviders.isEmpty()) builtIn.findProblem() else null

    /**
     * What all of them have, exact matches first and then those of the server.
     *
     * @throws SubtitleProviderException when nothing was found and not all of them answered.
     */
    suspend fun search(query: SubtitleQuery): List<OnlineSubtitle> {
        // The one of the server also tells what is missing when there is no other.
        val usable = (listOf(builtIn) + plugins.subtitleProviders).filter { it.findProblem() == null }.ifEmpty { listOf(builtIn) }
        val results = coroutineScope { usable.map { async { searchAt(it, query) } }.awaitAll() }
        val subtitles = results.flatMap { it.getOrDefault(emptyList()) }
        if (subtitles.isEmpty()) results.firstNotNullOfOrNull { it.exceptionOrNull() }?.let { throw it }
        return subtitles.sortedByDescending { it.isExactMatch }
    }

    private suspend fun searchAt(
        provider: SubtitleProvider,
        query: SubtitleQuery,
    ): Result<List<OnlineSubtitle>> =
        try {
            Result.success(provider.search(query))
        } catch (e: SubtitleProviderException) {
            Result.failure(e)
        }

    /** @throws SubtitleProviderException with a text for users. */
    suspend fun download(subtitle: OnlineSubtitle): ByteArray {
        val provider = (listOf(builtIn) + plugins.subtitleProviders).firstOrNull { it.id == subtitle.provider }
            ?: throw SubtitleProviderException("These subtitles are no longer available.")
        return provider.download(subtitle.fileId)
    }
}
