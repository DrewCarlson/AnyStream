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
package anystream.components.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.ChoiceChip
import anystream.components.DialogFrame
import anystream.components.EmptyAction
import anystream.components.EmptyState
import anystream.components.ErrorState
import anystream.components.TextSkeleton
import anystream.components.activity.BiIcon
import anystream.presentation.settings.things.AddSiteModel
import anystream.presentation.settings.things.SiteItemModel
import anystream.presentation.settings.things.SiteSearchModel
import anystream.screens.DialogSelect
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.HTMLElement

/** Finds a site, and has the form of the chosen one in place of the search. */
@Composable
internal fun AddSiteDialog(model: AddSiteModel) {
    // Going back leads to where the user was in the list.
    var lastId by remember { mutableStateOf<String?>(null) }
    val form = model.form
    if (form == null) {
        SearchDialog(model.title, model.search, returnTo = lastId, onChosen = { lastId = it }, onClose = model.onClose)
    } else {
        StepsDialog(form, onBack = form.onBack)
    }
}

@Composable
private fun SearchDialog(
    title: String,
    search: SiteSearchModel,
    returnTo: String?,
    onChosen: (id: String) -> Unit,
    onClose: () -> Unit,
) {
    var field by remember { mutableStateOf<HTMLElement?>(null) }
    var body by remember { mutableStateOf<HTMLElement?>(null) }
    LaunchedEffect(search.text, search.filters.map { it.selected }, search.withoutAccount.isOn) { body?.scrollTop = 0.0 }
    LaunchedEffect(Unit) { if (returnTo != null) body?.focusRow(returnTo) }
    DialogFrame(title, onClose, attrs = { classes("as-form-dialog", "as-site-search") }) {
        Div({ classes("as-form") }) {
            Div({ classes("as-form-header") }) {
                H2 { Text(title) }
                Input(InputType.Search) {
                    classes("form-control")
                    value(search.text)
                    placeholder(search.hint)
                    attr("aria-label", search.hint)
                    attr("autofocus", "")
                    attr("enterkeyhint", "search")
                    hasNoWords()
                    onInput { search.onTextChange(it.value) }
                    ref {
                        field = it
                        onDispose { field = null }
                    }
                }
                // There is nothing to filter before.
                if (search.sites != null) Filters(search)
            }
            Div({
                classes("as-form-body")
                ref {
                    body = it
                    onDispose { body = null }
                }
            }) {
                // Always there, as a new one with its text often isn't read.
                Div({
                    classes("visually-hidden")
                    attr("role", "status")
                }) { Text(search.countText) }
                // The buttons in it are gone once they were pressed.
                SearchResults(search, onChosen, onReplaced = { field?.focus() })
            }
            Div({ classes("as-form-footer") }) { FooterButton("Close", onClick = onClose) }
        }
    }
}

@Composable
private fun Filters(search: SiteSearchModel) {
    Div({
        classes("as-site-filters")
        attr("role", "group")
        attr("aria-label", "Filters")
    }) {
        search.filters.forEach { filter ->
            key(filter.id) {
                DialogSelect(
                    label = filter.title,
                    options = filter.options.map { it.value to it.title },
                    selected = filter.selected,
                    isLabelShown = false,
                    onSelect = filter.onSelect,
                )
            }
        }
        val withoutAccount = search.withoutAccount
        ChoiceChip(withoutAccount.title, withoutAccount.isOn) { withoutAccount.onChange(!withoutAccount.isOn) }
    }
}

/** @param onReplaced when something else is shown in place of the button that was pressed. */
@Composable
private fun SearchResults(
    search: SiteSearchModel,
    onChosen: (id: String) -> Unit,
    onReplaced: () -> Unit,
) {
    val failure = search.failure
    val empty = search.empty
    val sites = search.sites
    when {
        failure != null -> {
            val onRetry = search.onRetry?.let { retry ->
                {
                    onReplaced()
                    retry()
                }
            }
            ErrorState(failure, body = null, onRetry)
        }

        sites == null -> {
            Div({
                classes("as-loading")
                attr("role", "status")
                attr("aria-label", "Loading")
            }) { TextSkeleton(lines = 6) }
        }

        empty != null -> {
            val showAll = empty.showAll?.let { label ->
                EmptyAction(label) {
                    onReplaced()
                    empty.onShowAll?.invoke()
                }
            }
            EmptyState("bi-search", empty.title, empty.text, showAll)
        }

        else -> {
            Ul({ classes("as-things") }) { sites.forEach { site -> key(site.id) { SiteView(site, onChosen) } } }
            search.moreText?.let { P({ classes("as-setting-hint", "as-site-more") }) { Text(it) } }
        }
    }
}

@Composable
private fun SiteView(
    site: SiteItemModel,
    onChosen: (id: String) -> Unit,
) {
    val onChoose = site.onChoose
    Li({
        classes("as-thing")
        if (onChoose == null) classes("is-off")
    }) {
        if (onChoose == null) {
            Div({ classes("as-thing-main") }) { SiteText(site) }
        } else {
            Button({
                classes("as-thing-main")
                attr("type", "button")
                attr(ROW_ID, site.id)
                onClick {
                    onChosen(site.id)
                    onChoose()
                }
            }) {
                SiteText(site)
                Span({
                    classes("as-site-account")
                    if (site.needsAccount) classes("is-needed")
                }) { Text(site.account) }
                BiIcon("bi-chevron-right", listOf("as-row-chevron"))
            }
        }
    }
}

@Composable
private fun SiteText(site: SiteItemModel) {
    Span({ classes("as-setting-text") }) {
        Span({ classes("as-site-name") }) {
            Span({ classes("as-setting-label") }) { Text(site.name) }
            site.added?.let { added ->
                Span({ classes("as-release-added") }) {
                    BiIcon("bi-check-lg")
                    Text(added)
                }
            }
        }
        Span({ classes("as-setting-hint") }) { Text(listOfNotNull(site.text, site.languages).joinToString(" \u00b7 ")) }
        site.problem?.let { Span({ classes("as-setting-hint") }) { Text(it) } }
    }
}
