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
package anystream.presentation.imports

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.api.CatalogSite
import anystream.models.api.ProgramPreviewItem
import anystream.presentation.account.count
import anystream.presentation.settings.things.SiteIndex
import anystream.presentation.settings.things.obstacle
import anystream.presentation.settings.things.siteContentText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** One of the ways to connect to a site that a person can choose for one of the other program. */
class ImportSite(
    /** Of the connection. */
    val id: String,
    val name: String,
    /** Like "Torrents \u00b7 Movies, shows". */
    val text: String?,
)

/** Everything that can be added. Loaded once, when the server doesn't know what one of the sites is. */
internal class ImportSiteCatalog(
    private val client: AnyStreamClient,
) {
    private var index: SiteIndex? = null

    suspend fun load(): SiteIndex =
        index ?: SiteIndex(
            client.releaseProviders
                .getCatalog()
                ?.sites
                .orEmpty()
                .filter { it.usableRoutes.isNotEmpty() },
        ).also { index = it }
}

private val CatalogSite.usableRoutes get() = routes.filter { it.obstacle == null }

/** Finds out what a site of the other program is, by its name. */
@Stable
class ImportSiteSearch internal constructor(
    val item: ProgramPreviewItem,
    private val catalog: ImportSiteCatalog,
    private val scope: CoroutineScope,
) {
    private var index by mutableStateOf<SiteIndex?>(null)
    var text by mutableStateOf("")
        private set
    var hasFailed by mutableStateOf(false)
        private set

    /** Null while loading. */
    var sites by mutableStateOf<List<ImportSite>?>(null)
        private set

    /** Below the last one, null when all are shown. */
    var moreText by mutableStateOf<String?>(null)
        private set

    /** Like "12 sites", for screen readers. */
    var countText by mutableStateOf("")
        private set

    init {
        load()
    }

    fun load() {
        hasFailed = false
        scope.launch {
            try {
                val loaded = catalog.load()
                index = loaded
                // It often has the same name, or a similar one.
                if (text.isEmpty() && loaded.find(item.title, filter = null).count > 0) text = item.title
                find()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                hasFailed = true
            }
        }
    }

    fun search(text: String) {
        this.text = text
        find()
    }

    private fun find() {
        val found = index?.find(text, filter = null) ?: return
        sites = found.sites.flatMap { site ->
            val routes = site.usableRoutes
            routes.map { route ->
                ImportSite(
                    id = route.id,
                    name = if (site.routes.size == 1) site.name else "${site.name} (${route.name})",
                    text = siteContentText(route.protocol, route.categories),
                )
            }
        }
        moreText = "${found.sites.size} of ${found.count} sites. Search to find more.".takeIf { found.count > found.sites.size }
        countText = if (found.count == 0) "No sites found" else count(found.count.toLong(), "site")
    }
}
