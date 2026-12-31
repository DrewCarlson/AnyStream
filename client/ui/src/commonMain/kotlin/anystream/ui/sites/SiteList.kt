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
package anystream.ui.sites

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.presentation.settings.things.SiteItemModel
import anystream.presentation.settings.things.SiteSearchModel
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.forms.OptionCorners
import anystream.ui.forms.PressSurface
import anystream.ui.forms.detailColor
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.pages.Chevron
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.keepsFocus
import anystream.ui.util.keepsFocusInside
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.scrollsWithKeys

/** The sites that were found, or why there are none. */
@Composable
internal fun SiteList(
    search: SiteSearchModel,
    modifier: Modifier = Modifier,
) {
    val sites = search.sites
    val failure = search.failure
    val empty = search.empty
    Box(modifier) {
        // Behind the list and always there, so that screen readers tell what each change has found.
        Box(
            Modifier.size(1.dp).semantics {
                contentDescription = search.countText
                liveRegion = LiveRegionMode.Polite
            },
        )
        when {
            failure != null -> ErrorState(failure, search.onRetry)

            sites == null -> Box(Modifier.padding(horizontal = Space.xs)) { LoadingRows(count = 8) }

            empty != null -> EmptyState(
                message = listOfNotNull(empty.title, empty.text).joinToString("\n"),
                icon = Icons.Rounded.SearchOff,
                actionLabel = empty.showAll.orEmpty(),
                onAction = empty.onShowAll,
            )

            else -> Sites(search, sites)
        }
    }
}

@Composable
private fun Sites(
    search: SiteSearchModel,
    sites: List<SiteItemModel>,
) {
    val filters = search.filters.joinToString { it.selected } + search.withoutAccount.isOn
    // What is found starts at the top.
    val state = rememberSaveable(search.text, filters, saver = LazyListState.Saver) { LazyListState() }
    LazyColumn(
        state = state,
        modifier = Modifier
            .fillMaxSize()
            .keepsFocusInside()
            .fadesAtEnds(state, colors.surfaceContainer)
            .scrollsToEnds(state),
        contentPadding = PaddingValues(start = Space.xs, end = Space.xs, bottom = Space.l),
    ) {
        items(sites, key = { it.id }, contentType = { "site" }) { SiteRow(it) }
        search.moreText?.let { text ->
            item(key = "more") {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Space.m, vertical = Space.s),
                )
            }
        }
    }
}

@Composable
private fun SiteRow(site: SiteItemModel) {
    val onChoose = site.onChoose
    if (onChoose == null) {
        SiteContent(site, Modifier.scrollsWithKeys().semantics(mergeDescendants = true) {})
        return
    }
    val currentOnChoose by rememberUpdatedState(onChoose)
    val focusManager = LocalFocusManager.current
    val usesKeys = LocalKeyFocus.current.isShown
    PressSurface(
        pressModifier = Modifier.clickable(onClickLabel = "Add", role = Role.Button) {
            // The keyboard would be there again after Back.
            if (!usesKeys) focusManager.clearFocus()
            currentOnChoose()
        },
        modifier = Modifier.keepsFocus(),
        shape = OptionCorners,
    ) { SiteContent(site) }
}

@Composable
private fun SiteContent(
    site: SiteItemModel,
    modifier: Modifier = Modifier,
) {
    val canAdd = site.onChoose != null
    val access = listOfNotNull(site.languages, site.account).joinToString(" · ")
    val style = MaterialTheme.typography.bodyMedium
    Row(
        modifier = modifier.alpha(if (canAdd) 1f else 0.6f).padding(horizontal = Space.m, vertical = Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(site.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                site.added?.let { AddedMark(it) }
            }
            Text(site.text, style = style, color = detailColor)
            Text(site.problem ?: access, style = style, color = detailColor)
        }
        if (canAdd) Chevron()
    }
}

@Composable
private fun AddedMark(text: String) =
    Row(
        horizontalArrangement = Arrangement.spacedBy(Space.xxs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Check, contentDescription = null, tint = detailColor, modifier = Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = detailColor)
    }
