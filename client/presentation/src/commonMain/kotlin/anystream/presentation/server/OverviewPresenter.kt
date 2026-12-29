/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.presentation.server

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.Attention
import anystream.client.attention
import anystream.models.Permission
import anystream.models.PlaybackSessionId
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.core.ScreenModel
import anystream.routing.OverviewPage
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.delay

data class OverviewProps(
    val lastLoaded: LastLoaded = LastLoaded(),
    val onPageClicked: (OverviewPage) -> Unit = {},
    /** Leads to everything about a task. */
    val onTaskClicked: (id: String) -> Unit = {},
    /** Leads to everything about a stream. */
    val onPlayingClicked: (PlaybackSessionId) -> Unit = {},
)

/** What the server does right now, and the way to everything else about it. */
data class OverviewModel(
    /** Null without the permission to see it. */
    val playing: PlayingModel? = null,
    /** Null when it isn't known. */
    val activity: ActivityCardModel? = null,
    /** Those below the cards. */
    val pages: List<OverviewRow> = emptyList(),
    /** At the top, empty when all is well. Nothing else on the page says it again. */
    val attention: List<AttentionItem> = emptyList(),
    val onPageClicked: (OverviewPage) -> Unit = {},
    val onTaskClicked: (id: String) -> Unit = {},
) : ScreenModel

data class OverviewRow(
    val page: OverviewPage,
    /** Its state in a few words, null when it isn't known or the [badge] is enough. */
    val text: String? = null,
    /** How many need attention, null for none. */
    val badge: Int? = null,
    /** Whether there will be a [text], so that its place can be kept. */
    val isLoading: Boolean = false,
)

data class AttentionItem(
    /** Where something can be done about it. */
    val page: OverviewPage,
    val count: Int,
    /** Like "3 files need attention". */
    val text: String,
)

@SingleIn(AppScope::class)
@Inject
class OverviewPresenter(
    private val client: AnyStreamClient,
) : Presenter<OverviewProps, OverviewModel> {
    @Composable
    override fun model(props: OverviewProps): OverviewModel = serverOverview(client, props)
}

@Composable
fun serverOverview(
    client: AnyStreamClient,
    props: OverviewProps,
): OverviewModel {
    val permissions by remember(client) { client.user.permissions }.collectAsState(client.user.userPermissions())
    val allowed = remember(permissions) { OverviewPage.allowed(permissions.orEmpty()) }
    val waiting by remember(client) { client.attention }.collectAsState(Attention())

    val playing = if (Permission.check(Permission.ConfigureSystem, permissions.orEmpty())) {
        val content = props.lastLoaded.at("playing").rememberServerContent(client.admin::getPlaybackSessions)
        playing(client, content, props.onPlayingClicked).takeUnless { content.isForbidden }
    } else {
        null
    }

    // Each of them is only a line, which is left out when it can't be loaded.
    val last = props.lastLoaded
    val storage = if (OverviewPage.STORAGE in allowed) last.rememberPart("storage", client.storage::overview) else null
    val optimized = if (OverviewPage.OPTIMIZED in allowed) {
        last.rememberPart("optimized") { client.preparedVersions.list(limit = 1) }
    } else {
        null
    }
    val health = if (OverviewPage.HEALTH in allowed) last.rememberPart("health", client.admin::getHealth) else null

    val attention = findAttention(waiting, health?.value)
    val activity = activityCard(client, showsAttention = false)?.copy(needsAttention = attention.isNotEmpty())
    // Its card leads to the page. An older server has only the page.
    var hasNoCard by remember { mutableStateOf(false) }
    LaunchedEffect(activity == null) {
        if (activity == null) delay(LOAD_INTERVAL)
        hasNoCard = activity == null
    }
    return OverviewModel(
        playing = playing,
        activity = activity,
        pages = allowed.filter { it != OverviewPage.ACTIVITY || hasNoCard }.map { page ->
            val badge = attention.find { it.page == page }?.count
            val text = when (page) {
                OverviewPage.STORAGE -> storage?.value?.freeLabel
                OverviewPage.OPTIMIZED -> optimized?.value?.let { it.countsLabel ?: "None" }
                OverviewPage.HEALTH -> health?.value?.summary
                OverviewPage.ACTIVITY, OverviewPage.FILES, OverviewPage.PROBLEMS -> null
            }
            val content = when (page) {
                OverviewPage.STORAGE -> storage
                OverviewPage.OPTIMIZED -> optimized
                OverviewPage.HEALTH -> health
                OverviewPage.ACTIVITY, OverviewPage.FILES, OverviewPage.PROBLEMS -> null
            }
            OverviewRow(page, text.takeIf { badge == null }, badge, isLoading = badge == null && content?.isLoading == true)
        },
        attention = attention,
        onPageClicked = props.onPageClicked,
        onTaskClicked = props.onTaskClicked,
    )
}
