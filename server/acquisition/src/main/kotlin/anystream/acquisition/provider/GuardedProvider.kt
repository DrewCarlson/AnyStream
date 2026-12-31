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

/**
 * Lets the [guard] decide about everything that asks the site.
 *
 * @param provider only says what the site can do. The guard gives the one that is asked, as its account can have changed.
 */
internal class GuardedProvider(
    override val id: String,
    /** What people call the account. */
    override val name: String,
    private val provider: ReleaseProvider,
    private val guard: Guard,
) : ReleaseProvider by provider {
    interface Guard {
        /** @param releaseKey of the release whose file is wanted, null for a search. */
        suspend fun <T> ask(
            releaseKey: String?,
            request: suspend (ReleaseProvider) -> T,
        ): T
    }

    override suspend fun search(query: ReleaseQuery): ReleasePage {
        if (!provider.canSearch(query)) return ReleasePage(emptyList())
        return guard.ask(releaseKey = null) { it.search(query) }
    }

    override suspend fun findLatest(
        category: ReleaseCategory,
        page: Int,
    ): ReleasePage {
        if (category !in abilities.latestCategories || (page > 1 && !abilities.hasLatestPages)) return ReleasePage(emptyList())
        return guard.ask(releaseKey = null) { it.findLatest(category, page) }
    }

    override suspend fun open(
        release: ReleaseMatch,
        fileId: String?,
    ): DownloadSource {
        // Nothing has to be loaded, so it also works while the site doesn't.
        if (release.link?.let(::isMagnetLink) == true) return provider.open(release, fileId)
        return guard.ask(release.id) { it.open(release, fileId) }
    }

    /** The session belongs to the account, others can still use it. */
    override fun close() {}
}
