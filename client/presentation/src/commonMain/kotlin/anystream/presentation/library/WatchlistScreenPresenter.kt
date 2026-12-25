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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.MetadataId
import anystream.models.UserMediaState
import anystream.models.api.HomeRowType
import anystream.models.api.Notification
import anystream.models.api.WatchlistItem
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.media.CardFactory
import anystream.presentation.media.WatchedChanges
import anystream.presentation.media.applyTo
import anystream.presentation.music.REFETCH_DEBOUNCE
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter

data class WatchlistScreenProps(
    val changes: WatchedChanges,
    val lastLoaded: LastLoaded = LastLoaded(),
)

@SingleIn(AppScope::class)
@Inject
class WatchlistScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<WatchlistScreenProps, WatchlistScreenModel> {
    private class Content(
        val items: List<WatchlistItem>,
        val userStates: Map<MetadataId, UserMediaState>,
        val isHiddenOnHome: Boolean,
        val revision: Int,
    )

    @Composable
    override fun model(props: WatchlistScreenProps): WatchlistScreenModel {
        val changes = props.changes
        var loads by remember { mutableIntStateOf(0) }
        var content by remember { mutableStateOf(props.lastLoaded.content as? Content) }
        var hasFailed by remember { mutableStateOf(false) }
        var isRefreshing by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf<String?>(null) }
        @OptIn(FlowPreview::class)
        LaunchedEffect(Unit) {
            client.notifications.notifications
                .filter { it is Notification.MediaChanged || it is Notification.SessionReady }
                .debounce(REFETCH_DEBOUNCE)
                .collect { loads += 1 }
        }
        LaunchedEffect(loads, changes.settledRevision) {
            hasFailed = false
            val revision = changes.revision
            try {
                content = load(revision)
                props.lastLoaded.content = content
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                hasFailed = true
                if (isRefreshing) message = "Couldn't refresh."
            }
            isRefreshing = false
        }

        val shown = content ?: return if (hasFailed) {
            WatchlistScreenModel.LoadingFailed(onRetry = { loads += 1 })
        } else {
            WatchlistScreenModel.Loading
        }
        val userStates = changes.since(shown.revision).applyTo(shown.userStates)
        val removedIds = changes.watchlistSince(shown.revision).filterValues { !it }.keys
        return WatchlistScreenModel.Loaded(
            cards = remember(shown, userStates, removedIds) {
                shown.items.filterNot { it.metadataId in removedIds }.mapNotNull(CardFactory(userStates)::watchlistItem)
            },
            isHiddenOnHome = shown.isHiddenOnHome,
            onChange = changes::submit,
            isRefreshing = isRefreshing,
            onRefresh = {
                isRefreshing = true
                loads += 1
            },
            message = message ?: changes.message,
            onMessageShown = { if (message != null) message = null else changes.message = null },
        )
    }

    private suspend fun load(revision: Int): Content {
        val watchlist = client.library.getWatchlist()
        if (watchlist != null) return Content(watchlist.items, watchlist.userStates, isHiddenOnHome = false, revision)
        val home = client.library.getHomeData()
        val isHidden = home.layout.any { it.id == HomeRowType.WATCHLIST.id && it.isHidden }
        return Content(home.watchlist, home.userStates, isHidden, revision)
    }
}
