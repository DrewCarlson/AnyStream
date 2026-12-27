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
package anystream.screens

import androidx.compose.runtime.Composable
import anystream.components.ErrorState
import anystream.components.IconButton
import anystream.components.PageHeader
import anystream.components.PosterCover
import anystream.components.TextSkeleton
import anystream.components.activity.BiIcon
import anystream.components.goBack
import anystream.models.MetadataId
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/** A page with a list that isn't a library, like playlists or problems. */
@Composable
internal fun ListPage(
    title: String,
    count: String? = null,
    hasBackButton: Boolean = false,
    actions: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Div({ classes("as-list-page") }) {
        PageHeader(title, count, hasBackButton, actions)
        Div({ classes("as-list-body") }) { content() }
    }
}

/** @param message why nothing can be shown, as a sentence. */
@Composable
internal fun ListPageError(
    title: String,
    message: String,
    hasBackButton: Boolean = false,
    onRetry: () -> Unit,
) {
    ListPage(title, hasBackButton = hasBackButton) { ErrorState(message.removeSuffix("."), body = null, onRetry) }
}

@Composable
internal fun Loading(skeleton: @Composable () -> Unit) {
    Div({
        attr("role", "status")
        attr("aria-label", "Loading")
    }) { skeleton() }
}

/** In place of rows, with room for their picture if [hasPicture]. */
@Composable
internal fun ListRowsSkeleton(hasPicture: Boolean = true) {
    repeat(6) {
        Div({
            classes("as-list-row")
            attr("aria-hidden", "true")
        }) {
            if (hasPicture) Div({ classes("as-list-picture", "as-shimmer") })
            Div({ classes("as-list-text") }) { TextSkeleton(2) }
        }
    }
}

/** The top of the page of one playlist or collection. */
@Composable
internal fun ListHeader(
    title: String,
    details: String,
    posterIds: List<MetadataId>,
    icon: String,
    description: String? = null,
    actions: @Composable () -> Unit,
) {
    Div({ classes("as-list-header") }) {
        ListBackButton()
        Div({ classes("as-list-cover") }) { PosterCover(posterIds, icon) }
        Div({ classes("as-list-heading") }) {
            H1 { Text(title) }
            P { Text(details) }
            if (description != null) P({ classes("as-list-description") }) { Text(description) }
            Div({ classes("as-list-actions") }) { actions() }
        }
    }
}

@Composable
internal fun ListHeaderSkeleton() {
    Div({ classes("as-list-header") }) {
        ListBackButton()
        Div({ classes("as-list-cover", "as-shimmer") })
        Div({ classes("as-list-heading") }) {
            Div({ classes("as-title-skeleton", "as-shimmer") })
            TextSkeleton(1)
        }
    }
}

@Composable
private fun ListBackButton() {
    val router = Router.current
    IconButton("bi-chevron-left", "Back", tooltipPlacement = "bottom") { goBack(router) }
}

/** The one thing to do with all titles of the list. */
@Composable
internal fun PlayAllButton(
    label: String,
    isEnabled: Boolean = true,
    onClick: () -> Unit,
) {
    Button({
        classes("as-btn-primary")
        type(ButtonType.Button)
        if (!isEnabled) disabled()
        onClick { onClick() }
    }) {
        BiIcon("bi-play-fill")
        Text(label)
    }
}

/** In the header of a page, to add to its list. */
@Composable
internal fun NewButton(
    label: String,
    isShortOnPhones: Boolean = false,
    onClick: () -> Unit,
) {
    Button({
        classes("as-btn-secondary")
        type(ButtonType.Button)
        if (isShortOnPhones) {
            classes("is-short")
            attr("aria-label", label)
        }
        onClick { onClick() }
    }) {
        BiIcon("bi-plus-lg")
        Span { Text(label) }
    }
}
