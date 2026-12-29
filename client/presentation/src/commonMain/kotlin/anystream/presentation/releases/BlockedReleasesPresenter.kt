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
package anystream.presentation.releases

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.util.CursorPage
import anystream.client.util.CursorPager
import anystream.models.api.BlockedRelease
import anystream.presentation.core.Presenter
import anystream.presentation.server.acquisitionExplanation
import anystream.presentation.server.text
import anystream.presentation.settings.pages.startToFinish
import anystream.presentation.settings.things.toDateText
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

data object BlockedReleasesProps

class BlockedReleasesModel(
    /** Null until they are loaded. */
    val releases: List<BlockedReleaseModel>?,
    val hasMore: Boolean,
    val isLoading: Boolean,
    val hasFailed: Boolean,
    /** Why the last one is still blocked. */
    val error: String?,
    val onLoadMore: () -> Unit,
    val onRetry: () -> Unit,
)

class BlockedReleaseModel(
    val id: Int,
    val name: String,
    /** Like "Varnholm · The video is only a sample · Until 27 January". */
    val details: List<String>,
    val isBusy: Boolean,
    val onAllow: () -> Unit,
)

/** Releases that aren't downloaded again, after they failed or somebody didn't want them. */
@SingleIn(AppScope::class)
@Inject
class BlockedReleasesPresenter(
    private val client: AnyStreamClient,
) : Presenter<BlockedReleasesProps, BlockedReleasesModel> {
    @Composable
    override fun model(props: BlockedReleasesProps): BlockedReleasesModel {
        val scope = rememberCoroutineScope()
        val pager = remember {
            CursorPager<BlockedRelease, String> { cursor ->
                client.acquisitions.getBlocked(cursor).run { CursorPage(releases, nextCursor) }
            }
        }
        val page by pager.state.collectAsState()
        var isLoaded by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(emptySet<Int>()) }
        var error by remember { mutableStateOf<String?>(null) }

        suspend fun refresh() {
            pager.refresh()
            if (!pager.state.value.failed) isLoaded = true
        }
        LaunchedEffect(pager) { refresh() }

        fun allow(release: BlockedRelease) {
            if (release.id in busy) return
            busy += release.id
            error = null
            scope.startToFinish {
                try {
                    client.acquisitions.unblock(release.id)
                    pager.remove { it.id == release.id }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    error = e.acquisitionExplanation()
                    refresh()
                } finally {
                    busy -= release.id
                }
            }
        }
        return BlockedReleasesModel(
            releases = if (!isLoaded) {
                null
            } else {
                page.items.map { release ->
                    BlockedReleaseModel(
                        id = release.id,
                        name = release.releaseTitle,
                        details = release.details,
                        isBusy = release.id in busy,
                        onAllow = { allow(release) },
                    )
                }
            },
            hasMore = page.hasMore,
            isLoading = page.loading,
            hasFailed = page.failed,
            error = error,
            onLoadMore = { if (!page.loading) scope.launch { pager.loadMore() } },
            onRetry = { scope.launch { if (isLoaded) pager.loadMore() else refresh() } },
        )
    }
}

private val BlockedRelease.details: List<String>
    get() = listOfNotNull(
        title ?: "For all titles".takeIf { metadataId == null },
        reason?.text(protocol = protocol),
        expiresAt?.let { "Until ${it.toDateText()}" },
    )
