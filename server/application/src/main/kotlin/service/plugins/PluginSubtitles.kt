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
package anystream.service.plugins

import anystream.models.api.OnlineSubtitle
import anystream.plugin.api.SubtitleMatch
import anystream.service.subtitles.SubtitleProvider
import anystream.service.subtitles.SubtitleProviderException
import anystream.service.subtitles.SubtitleQuery
import anystream.plugin.api.SubtitleProvider as PluginSubtitleProvider
import anystream.plugin.api.SubtitleQuery as PluginSubtitleQuery

private const val MAX_SIZE = 5 * 1024 * 1024

/** Lets the server use the [provider] of a plugin like its own. */
internal class PluginSubtitles(
    override val id: String,
    private val name: String,
    private val provider: PluginSubtitleProvider,
    private val runner: PluginRunner,
) : SubtitleProvider {
    /** It doesn't start without its settings. */
    override suspend fun findProblem(): String? = null

    override suspend fun search(query: SubtitleQuery): List<OnlineSubtitle> =
        explain("The search for subtitles", "The plugin $name couldn't search for subtitles.") {
            provider.search(query.forPlugin()).map { it.toOnlineSubtitle(query.language) }.distinctBy { it.fileId }
        }

    override suspend fun download(fileId: String): ByteArray {
        val content = explain("The download of a subtitle", "The plugin $name couldn't load the subtitle.") { provider.download(fileId) }
        if (content.size > MAX_SIZE) throw SubtitleProviderException("The file is too large for a subtitle.")
        return content
    }

    /** Only administrators see what exactly failed, as it could contain keys or paths. */
    private suspend fun <T> explain(
        work: String,
        failure: String,
        block: suspend () -> T,
    ): T =
        try {
            runner.call(work, block)
        } catch (e: PluginException) {
            throw SubtitleProviderException(if (e.isForUsers) e.message else failure, cause = e)
        }

    private fun SubtitleQuery.forPlugin(): PluginSubtitleQuery {
        val source = this
        return PluginSubtitleQuery(language, fileName, title).apply {
            year = source.year
            hash = source.hash
            imdbId = source.imdbId
            tmdbId = source.tmdbId
            season = source.season
            episode = source.episode
        }
    }

    private fun SubtitleMatch.toOnlineSubtitle(language: String) =
        OnlineSubtitle(
            provider = this@PluginSubtitles.id,
            fileId = id,
            language = language,
            release = release?.trim()?.ifEmpty { null },
            isExactMatch = isExactMatch,
            isForced = isForced,
            isHearingImpaired = isHearingImpaired,
            isMachineTranslated = isMachineTranslated,
            downloads = downloads,
        )
}
