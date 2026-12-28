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
package anystream.acquisition.provider

/** Lets the [guard] decide about everything that asks the site. */
internal class GuardedProvider(
    private val provider: ReleaseProvider,
    private val guard: Guard,
) : ReleaseProvider by provider {
    interface Guard {
        suspend fun <T> ask(
            isDownload: Boolean,
            request: suspend () -> T,
        ): T
    }

    override suspend fun search(query: ReleaseQuery): List<ReleaseMatch> {
        if (!abilities.canSearch(query)) return emptyList()
        return guard.ask(isDownload = false) { provider.search(query) }
    }

    override suspend fun findLatest(
        category: ReleaseCategory,
        page: Int,
    ): List<ReleaseMatch> {
        if (category !in abilities.latestCategories || (page > 1 && !abilities.hasLatestPages)) return emptyList()
        return guard.ask(isDownload = false) { provider.findLatest(category, page) }
    }

    override suspend fun open(release: ReleaseMatch): DownloadSource {
        // Nothing has to be loaded, so it also works while the site doesn't.
        if (release.link?.let(::isMagnetLink) == true) return provider.open(release)
        return guard.ask(isDownload = true) { provider.open(release) }
    }
}
