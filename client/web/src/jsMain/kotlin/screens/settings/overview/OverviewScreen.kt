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
package anystream.screens.settings.overview

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import anystream.LocalAnyStreamClient
import anystream.components.CardLink
import anystream.components.HintSkeleton
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.activity.ActivityCard
import anystream.components.activity.BiIcon
import anystream.components.settings.SettingsHeading
import anystream.models.PlaybackSessionId
import anystream.presentation.core.LastLoaded
import anystream.presentation.newepisodes.toBadge
import anystream.presentation.server.AttentionItem
import anystream.presentation.server.OverviewModel
import anystream.presentation.server.OverviewProps
import anystream.presentation.server.OverviewRow
import anystream.presentation.server.OverviewText
import anystream.presentation.server.ServerFeedback
import anystream.presentation.server.serverOverview
import anystream.routing.OverviewPage
import anystream.screens.settings.PageMissing
import anystream.screens.settings.PageRefused
import anystream.screens.settings.navigateTo
import anystream.screens.settings.overviewAddress
import anystream.screens.settings.sections.NowPlaying
import anystream.screens.settings.sections.PlayingDetails
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import kotlin.random.Random

/** @param parts of the address after the one of the overview. */
@Composable
internal fun OverviewPages(parts: List<String>) {
    val client = LocalAnyStreamClient.current
    val permissions by remember(client) { client.user.permissions }.collectAsState(client.user.userPermissions())
    val path = parts.firstOrNull() ?: return ServerOverview()
    val below = parts.drop(1)
    if (path == "playing") {
        val id = below.singleOrNull() ?: return PageMissing()
        return key(id) { PlayingDetails(PlaybackSessionId(id)) }
    }
    val page = OverviewPage.find(path)
    when {
        page == null -> PageMissing()
        !page.isAllowed(permissions.orEmpty()) -> PageRefused()
        page == OverviewPage.FILES -> FilesPages(below)
        below.isNotEmpty() -> PageMissing()
        page == OverviewPage.ACTIVITY -> ActivityPage()
        page == OverviewPage.STORAGE -> StoragePage()
        page == OverviewPage.OPTIMIZED -> OptimizedPage()
        page == OverviewPage.PROBLEMS -> ProblemsPage()
        page == OverviewPage.HEALTH -> HealthPage()
    }
}

/** What the server does right now, and the way to everything else about it. */
@Composable
private fun ServerOverview() {
    val router = Router.current
    val lastLoaded = remember { LastLoaded() }
    val model = serverOverview(LocalAnyStreamClient.current, OverviewProps(lastLoaded, { router.navigateTo(overviewAddress(it)) }))
    OverviewContent(model)
}

@Composable
internal fun OverviewContent(model: OverviewModel) {
    SettingsHeading(OverviewText.TITLE)
    if (model.attention.isNotEmpty()) AttentionCard(model.attention)
    model.playing?.let { NowPlaying(it) }
    model.activity?.let { ActivityCard(it) }
    Ul({
        classes("list-unstyled", "as-overview-pages")
        attr("aria-label", "More about the server")
    }) {
        model.pages.forEach { row -> key(row.page) { Li { PageRow(row) } } }
    }
}

@Composable
private fun AttentionCard(items: List<AttentionItem>) {
    Ul({
        classes("list-unstyled", "as-overview-attention")
        attr("aria-label", "Needs attention")
    }) {
        items.forEach { item ->
            key(item.page) {
                Li {
                    CardLink(overviewAddress(item.page), {}) {
                        BiIcon("bi-exclamation-circle")
                        Span { Text(item.text) }
                        BiIcon("bi-chevron-right")
                    }
                }
            }
        }
    }
}

private val OverviewPage.icon: String
    get() = when (this) {
        OverviewPage.ACTIVITY -> "bi-activity"
        OverviewPage.FILES -> "bi-file-earmark-text"
        OverviewPage.STORAGE -> "bi-device-hdd"
        OverviewPage.OPTIMIZED -> "bi-stars"
        OverviewPage.PROBLEMS -> "bi-flag"
        OverviewPage.HEALTH -> "bi-heart-pulse"
    }

@Composable
private fun PageRow(row: OverviewRow) {
    val badge = row.badge.toBadge()
    CardLink(overviewAddress(row.page), {
        if (badge != null) attr("aria-label", "${row.page.title}, needs attention: $badge")
    }) {
        BiIcon(row.page.icon)
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) { Text(row.page.title) }
            if (row.isLoading) HintSkeleton() else row.text?.let { Div({ classes("as-setting-hint") }) { Text(it) } }
        }
        if (badge != null) Span({ classes("badge", "text-bg-primary") }) { Text(badge) }
        BiIcon("bi-chevron-right")
    }
}

/** A page below the overview, with the way back to it. */
@Composable
internal fun OverviewPageFrame(
    page: OverviewPage,
    note: String? = null,
    actions: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    BackLink(overviewAddress(), OverviewText.TITLE)
    SettingsHeading(page.title, note, actions)
    content()
}

@Composable
internal fun BackLink(
    address: String,
    title: String,
) {
    CardLink(address, { classes("as-back-link") }) {
        BiIcon("bi-chevron-left")
        Text(title)
    }
}

/** Shows what an action of the page answered, once. */
@Composable
internal fun ServerFeedbackToast(feedback: ServerFeedback) {
    val toaster = LocalToaster.current
    LaunchedEffect(feedback.message) {
        val message = feedback.message ?: return@LaunchedEffect
        toaster.show(message, if (feedback.isError) ToastLevel.Error else ToastLevel.Success)
        feedback.onShown()
    }
}

/** Something of a page that belongs together. */
@Composable
internal fun PageGroup(
    title: String,
    hint: String? = null,
    content: @Composable () -> Unit,
) {
    val titleId = remember { "group-${Random.nextInt(Int.MAX_VALUE)}" }
    Section({
        classes("as-settings-group")
        attr("aria-labelledby", titleId)
    }) {
        Div({ classes("as-settings-group-heading") }) { H2({ id(titleId) }) { Text(title) } }
        if (hint != null) P({ classes("as-setting-hint") }) { Text(hint) }
        content()
    }
}
