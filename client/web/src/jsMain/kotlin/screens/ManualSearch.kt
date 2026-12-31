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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.api.AcquisitionsException
import anystream.components.Chips
import anystream.components.ChoiceChip
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.settings.focusInPlace
import anystream.models.DownloadProtocol
import anystream.models.api.AcquisitionInfo
import anystream.presentation.releases.DownloadTargetState
import anystream.presentation.releases.ManualSearchModel
import anystream.presentation.releases.ManualSearchPresenter
import anystream.presentation.releases.ManualSearchProps
import anystream.presentation.releases.ManualSearchResults
import anystream.presentation.releases.ManualSearchSession
import anystream.presentation.releases.NO_SITES
import anystream.presentation.releases.RefusedModel
import anystream.presentation.releases.ReleaseAction
import anystream.presentation.releases.ReleaseFilter
import anystream.presentation.releases.ReleaseModel
import anystream.presentation.releases.releaseExplanation
import anystream.presentation.releases.toRefusedModel
import anystream.presentation.server.label
import anystream.screens.settings.sections.LoadingText
import kotlinx.browser.document
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.HTMLInputElement

/** Searches the sites for anything. What is found can be downloaded for a title, or without one. */
@Composable
internal fun ManualSearch(
    session: ManualSearchSession,
    canConfigure: Boolean,
    onAdded: (AcquisitionInfo) -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val model = remember(client) { ManualSearchPresenter(client) }.model(ManualSearchProps(session))
    var openId by remember { mutableStateOf<String?>(null) }
    var chosen by remember { mutableStateOf<ReleaseModel?>(null) }
    val sites = model.sites
    when {
        sites == null && model.haveSitesFailed -> {
            ErrorBar("Couldn't load the sites.", model.onRetrySites)
            return
        }

        sites == null -> {
            LoadingText()
            return
        }

        sites.isEmpty() -> {
            val text = if (canConfigure) "Add the sites that you want to search, or turn them on." else ASK_FOR_SITE
            EmptyState("bi-search", NO_SITES, text)
            if (canConfigure) Div({ classes("as-release-setup") }) { SiteSettingsLink() }
            return
        }
    }
    SearchForm(model)
    val results = model.results
    if (results == null) {
        EmptyState("bi-search", "Search for releases", "Enter the name of a movie, a show or anything else.")
        return
    }
    var addedId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(addedId) {
        // The button that was pressed is gone.
        addedId?.let { document.body?.findRelease(it)?.focusInPlace() }
    }
    Results(results, canConfigure, onOpen = { openId = it.id }, onDownload = { chosen = it })
    results.releases.find { it.id == openId }?.let { release ->
        ReleaseDetailsDialog(
            release = release,
            error = null,
            downloadLabel = "Download",
            onDownload = { _, _ ->
                openId = null
                chosen = release
            },
            onClose = { openId = null },
        )
    }
    chosen?.let { release ->
        FoundReleaseDialog(
            release = release,
            model = model,
            canConfigure = canConfigure,
            onAdded = {
                addedId = release.id
                chosen = null
                onAdded(it)
            },
            onClose = { chosen = null },
        )
    }
    model.fileChoice?.let { ReleaseFileDialog(it) }
}

@Composable
private fun SearchForm(model: ManualSearchModel) {
    val sites = model.sites.orEmpty()
    var field by remember { mutableStateOf<HTMLInputElement?>(null) }
    Form(attrs = {
        classes("as-manual-search")
        attr("role", "search")
        attr("aria-label", "Sites")
        addEventListener("submit") {
            it.preventDefault()
            // A button that is off wouldn't say what is missing.
            if (field?.value.isNullOrBlank()) field?.focus() else model.onSearch()
        }
    }) {
        Div({ classes("as-manual-search-text") }) {
            Input(InputType.Search) {
                classes("form-control")
                value(model.text)
                attr("aria-label", "Search for")
                attr("autocomplete", "off")
                attr("autocapitalize", "off")
                attr("spellcheck", "false")
                attr("enterkeyhint", "search")
                placeholder("Search sites")
                onInput { model.onTextChange(it.value) }
                ref {
                    field = it
                    onDispose { field = null }
                }
            }
            if (model.categories.size > 1) {
                DialogSelect(
                    label = "Category",
                    options = listOf(null to "All categories") + model.categories.map { it to it.label },
                    selected = model.category,
                    isLabelShown = false,
                    onSelect = model.onCategoryChange,
                )
            }
            Button({
                classes("as-btn-primary")
                type(ButtonType.Submit)
            }) { Text("Search") }
        }
        if (sites.size > 1) {
            Chips("Sites to search") {
                sites.forEach { site ->
                    ChoiceChip(if (site.isPaused) "${site.name} · Paused" else site.name, site.isChosen) { site.onChange(!site.isChosen) }
                }
            }
            if (sites.none { it.isChosen }) P({ classes("as-setting-hint") }) { Text("Choose at least one site.") }
        }
    }
}

@Composable
private fun Results(
    results: ManualSearchResults,
    canConfigure: Boolean,
    onOpen: (ReleaseModel) -> Unit,
    onDownload: (ReleaseModel) -> Unit,
) {
    ReleaseSearchStatus(results.status)
    results.empty?.let {
        NoReleases(it, canConfigure)
        return
    }
    if (results.totalCount == 0) return
    Div({ classes("as-manual-search-results") }) {
        H2 {
            val count = if (results.totalCount == 1) "1 result" else "${results.totalCount} results"
            Text(if (results.filter.isActive) "${results.releases.size} of $count" else count)
            Span({ classes("visually-hidden") }) { Text(" for ${results.text}") }
        }
        var areFiltersShown by remember { mutableStateOf(false) }
        // Only shown on phones, where the fields would fill half of the page.
        Button({
            classes("as-btn-secondary")
            type(ButtonType.Button)
            attr("aria-expanded", areFiltersShown.toString())
            onClick { areFiltersShown = !areFiltersShown }
        }) { Text("Filters") }
        FilterFields(results, areFiltersShown)
    }
    if (results.releases.isEmpty()) {
        P({ classes("as-setting-hint") }) { Text("No result matches the filters.") }
        Button({
            classes("as-btn-secondary")
            type(ButtonType.Button)
            onClick { results.onFilterChange(ReleaseFilter()) }
        }) { Text("Clear filters") }
        return
    }
    ReleaseItems(results.releases, results.filter to results.sorting.order) { release, _ ->
        ReleaseRow(release, isNamed = true, onOpen = { onOpen(release) }, onDownload = { onDownload(release) })
    }
}

@Composable
private fun FilterFields(
    results: ManualSearchResults,
    isOpen: Boolean,
) {
    val filter = results.filter
    Div({
        classes("as-manual-search-filters")
        if (isOpen) classes("is-open")
    }) {
        Input(InputType.Search) {
            classes("form-control")
            value(filter.text)
            attr("aria-label", "Filter results")
            attr("autocomplete", "off")
            placeholder("Filter")
            onInput { results.onFilterChange(filter.copy(text = it.value)) }
        }
        if (results.qualities.isNotEmpty()) {
            val options = listOf(null to "All qualities") + results.qualities.map { it to it }
            DialogSelect("Quality", options, filter.quality, isLabelShown = false) { results.onFilterChange(filter.copy(quality = it)) }
        }
        if (results.sites.isNotEmpty()) {
            DialogSelect("Site", listOf(null to "All sites") + results.sites, filter.siteId, isLabelShown = false) {
                results.onFilterChange(filter.copy(siteId = it))
            }
        }
        if (results.protocols.isNotEmpty()) {
            val options = listOf(null to "All types") + results.protocols.map { it to it.pluralLabel }
            DialogSelect("Type", options, filter.protocol, isLabelShown = false) { results.onFilterChange(filter.copy(protocol = it)) }
        }
        ReleaseSortFields(results.sorting)
    }
}

private val DownloadProtocol.pluralLabel: String get() = if (this == DownloadProtocol.TORRENT) "Torrents" else "Usenet"

/** Asks what the release is for. */
@Composable
private fun FoundReleaseDialog(
    release: ReleaseModel,
    model: ManualSearchModel,
    canConfigure: Boolean,
    onAdded: (AcquisitionInfo) -> Unit,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val target = remember { DownloadTargetState(null) }
    var added by remember { mutableStateOf<AcquisitionInfo?>(null) }
    var refused by remember { mutableStateOf<RefusedModel?>(null) }
    DownloadDialog(
        heading = "Download release",
        confirmLabel = (refused?.let { it.action ?: ReleaseAction.DOWNLOAD_ANYWAY } ?: ReleaseAction.DOWNLOAD).label,
        target = target,
        canConfirm = refused?.action != null || refused == null,
        onConfirm = {
            try {
                added = model.download(release, target.toTarget(client), target.replacedFiles, refused)
            } catch (e: AcquisitionsException) {
                // Without a reason, nobody can change it the second time.
                val isNew = refused == null || e.refused != null
                refused = e.toRefusedModel()?.takeIf { isNew && target.title != null }
                throw e
            }
        },
        onDone = { added?.let(onAdded) },
        onClose = onClose,
        explain = { error ->
            val question = refused
            when {
                question == null -> error.releaseExplanation()
                question.release == null -> "This release doesn't suit ${target.title?.name}, for example by its name or quality."
                question.release?.isSuitable == true -> "This release would replace a file in your library."
                else -> "This release doesn't suit ${target.title?.name}."
            }
        },
    ) { isEnabled, onChange ->
        P({ classes("as-download-release", "mb-3") }) { ReleaseName(release.name) }
        DownloadTargetFields(target, isFixed = false, isEnabled, canConfigure, release.name) {
            refused = null
            onChange()
        }
        refused?.release?.let { question ->
            if (question.reasons.isNotEmpty()) {
                Ul({ classes("as-release-reasons", "mt-3") }) { question.reasons.forEach { reason -> Li { Text(reason) } } }
            }
            if (question.action != null) question.note?.let { P({ classes("as-setting-hint", "mt-3") }) { Text(it) } }
            FileNames(question.replacedFiles)
        }
        if (target.title == null) {
            P({ classes("as-setting-hint", "mt-3", "mb-0") }) {
                Text("With a title, it's added to your library when it's finished. Without one, it only stays in the download client.")
            }
        }
    }
}
