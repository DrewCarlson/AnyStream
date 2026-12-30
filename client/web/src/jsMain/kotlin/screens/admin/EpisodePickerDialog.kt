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
package anystream.screens.admin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.CardImage
import anystream.components.DialogError
import anystream.components.DialogFrame
import anystream.components.LocalToaster
import anystream.components.PosterImage
import anystream.components.ToastAction
import anystream.components.ToastLevel
import anystream.components.activity.BiIcon
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.MatchedEpisodes
import anystream.presentation.manage.MatchOption
import anystream.presentation.media.toDateString
import anystream.presentation.server.EpisodeChoice
import anystream.presentation.server.EpisodePickerModel
import anystream.presentation.server.label
import anystream.presentation.server.produceEpisodePicker
import anystream.screens.CancelButton
import anystream.screens.settings.fileAddress
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.onSubmit
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.selected
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.CheckboxInput
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextInput
import org.w3c.dom.HTMLElement

private const val PICTURE_WIDTH = 320
private const val ALL = "all"

/** Lets the user choose which episodes [file] has. */
@Composable
internal fun EpisodePickerDialog(
    file: MediaLinkId,
    fileName: String,
    onDone: suspend () -> Unit,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val model = produceEpisodePicker(
        client = client,
        fileId = file,
        fileName = fileName,
        onDone = { chosen ->
            toaster.show("Matching $fileName", ToastLevel.Info, chosen, ToastAction("View file status", fileAddress(file.value)))
            scope.launch {
                onDone()
                onClose()
            }
        },
        onDismiss = onClose,
    )
    EpisodePickerDialog(model)
}

@Composable
internal fun EpisodePickerDialog(model: EpisodePickerModel) {
    val search = model.showSearch
    val isSearchShown = search != null
    val title = if (search == null) "Choose episode" else "Choose show"
    var heading by remember { mutableStateOf<HTMLElement?>(null) }
    var field by remember { mutableStateOf<HTMLElement?>(null) }
    var wasSearchShown by remember { mutableStateOf(false) }
    LaunchedEffect(isSearchShown) {
        // What had the focus is gone.
        if (isSearchShown) {
            field?.focus()
        } else if (wasSearchShown) {
            heading?.focus()
        }
        wasSearchShown = isSearchShown
    }
    DialogFrame(title, model.onDismiss, attrs = { classes("as-form-dialog", "as-picker") }) {
        Div({ classes("as-form") }) {
            Div({ classes("as-form-header") }) {
                H2({
                    tabIndex(-1)
                    ref {
                        heading = it
                        onDispose { heading = null }
                    }
                }) { Text(title) }
                P({ classes("as-setting-hint") }) { Text(model.fileName) }
                if (search == null) ShowTitle(model)
            }
            if (search == null) Episodes(model) else ShowSearch(search, model, onField = { field = it })
        }
    }
}

@Composable
private fun ShowTitle(model: EpisodePickerModel) {
    if (model.showTitle == null && !model.canChangeShow) return
    Div({ classes("as-picker-show") }) {
        Span { model.showTitle?.let { Text(it) } }
        SecondaryButton("Choose another show", isEnabled = model.canChangeShow) { model.onChangeShow() }
    }
}

@Composable
private fun ShowSearch(
    search: EpisodePickerModel.ShowSearch,
    model: EpisodePickerModel,
    onField: (HTMLElement?) -> Unit,
) {
    Div({ classes("as-form-body", "as-match-search") }) {
        Form(attrs = {
            classes("as-match-query")
            onSubmit {
                it.preventDefault()
                search.onSearch()
            }
        }) {
            Div {
                Label(null) {
                    Text("Name of the show")
                    TextInput(search.query) {
                        placeholder("Search shows…")
                        ref {
                            onField(it)
                            onDispose { onField(null) }
                        }
                        onInput { search.onQueryChange(it.value) }
                    }
                }
            }
            Button({
                type(ButtonType.Submit)
                if (search.isSearching || search.query.isBlank()) disabled()
            }) { Text("Search") }
        }
        Problem(model)
        Div({
            classes("as-match-results")
            attr("aria-busy", search.isSearching.toString())
            attr("aria-live", "polite")
        }) {
            if (search.isSearching) Loading()
            search.options.orEmpty().forEach { ShowOption(it, isEnabled = !search.isSearching) }
        }
    }
    Div({ classes("as-form-footer") }) {
        search.onBack?.let { onBack -> SecondaryButton("Back") { onBack() } }
        CancelButton(model.onDismiss)
    }
}

@Composable
private fun Problem(model: EpisodePickerModel) {
    model.message?.let { P { Text(it) } }
    model.error?.let { DialogError(it) }
    model.onRetry?.let { onRetry -> SecondaryButton("Try again") { onRetry() } }
}

@Composable
private fun SecondaryButton(
    label: String,
    isEnabled: Boolean = true,
    onClick: () -> Unit,
) {
    Button({
        classes("as-btn-secondary")
        type(ButtonType.Button)
        if (!isEnabled) disabled()
        onClick { onClick() }
    }) { Text(label) }
}

@Composable
private fun ShowOption(
    option: MatchOption,
    isEnabled: Boolean,
) {
    Button({
        classes("as-match-candidate")
        type(ButtonType.Button)
        attr("aria-label", "Select ${option.title}")
        if (!isEnabled) disabled()
        onClick { option.onChoose() }
    }) {
        MatchPoster(option.pictureUrl)
        Span({ classes("as-match-copy") }) {
            Span({ classes("as-match-title") }) { Text(option.title) }
            if (option.isCurrent) Span({ classes("as-match-meta") }) { Text("Current show") }
            Span({ classes("as-match-overview") }) { Text(option.detail.ifEmpty { "No summary available." }) }
        }
        BiIcon("bi-chevron-right")
    }
}

@Composable
private fun Episodes(model: EpisodePickerModel) {
    val hasEpisodes = model.hasEpisodes && !model.isLoading
    Div({
        classes("as-form-body")
        attr("aria-busy", (model.isLoading || model.isSaving).toString())
    }) {
        if (model.isLoading) Loading()
        if (hasEpisodes) {
            if (model.filter.isBlank()) {
                EpisodeGroup("Current match", model.current, model)
                EpisodeGroup("Suggested", model.suggested, model)
            }
            Div({ classes("as-picker-controls") }) {
                SeasonSelect(model)
                Input(InputType.Search) {
                    classes("form-control")
                    placeholder("Search by title or number")
                    attr("aria-label", "Search all seasons by title or number")
                    value(model.filter)
                    onInput { model.onFilterChange(it.value) }
                }
            }
            model.episodes.forEach { episode -> EpisodeRow(episode, model.isMultiple, ALL) }
            if (model.hasMore) SecondaryButton("Show more") { model.onShowMore() }
        }
        if (hasEpisodes) model.message?.let { P { Text(it) } } else Problem(model)
    }
    Div({ classes("as-form-footer") }) {
        // The episodes can be scrolled.
        if (hasEpisodes) model.error?.let { Div({ classes("as-picker-error") }) { DialogError(it) } }
        Div({
            classes("as-picker-chosen")
            attr("aria-live", "polite")
        }) { model.chosenLabel?.let { Text(it) } }
        if (hasEpisodes) {
            Label(null, { classes("as-picker-multiple") }) {
                CheckboxInput(checked = model.isMultiple) {
                    classes("form-check-input")
                    onChange { model.onMultipleChange(it.value) }
                }
                Text("Several episodes in this file")
            }
        }
        Span({ classes("as-form-space") })
        model.extraLabel?.let { label -> SecondaryButton(label, isEnabled = !model.isSaving && !model.isLoading) { model.onSaveAsExtra() } }
        CancelButton(model.onDismiss)
        Button({
            classes("as-btn-primary")
            type(ButtonType.Button)
            if (!model.canSave) disabled()
            onClick { model.onSave() }
        }) { Text(model.saveLabel) }
    }
}

@Composable
private fun SeasonSelect(model: EpisodePickerModel) {
    if (model.seasons.size < 2) return
    Select({
        classes("form-select")
        attr("aria-label", "Season")
        onChange { event ->
            val number = event.value?.toIntOrNull()
            model.seasons
                .firstOrNull { it.number == number }
                ?.onSelect
                ?.invoke()
        }
    }) {
        model.seasons.forEach { season ->
            Option(season.number.toString(), { if (season.isSelected) selected() }) { Text(season.name) }
        }
    }
}

@Composable
private fun EpisodeGroup(
    name: String,
    episodes: List<EpisodeChoice>,
    model: EpisodePickerModel,
) {
    if (episodes.isEmpty()) return
    H3 { Text(name) }
    episodes.forEach { EpisodeRow(it, model.isMultiple, name) }
}

@Composable
private fun EpisodeRow(
    episode: EpisodeChoice,
    isMultiple: Boolean,
    group: String,
) {
    Label(null, {
        classes("as-picker-episode")
        if (episode.isChosen) classes("is-chosen")
    }) {
        val details = listOfNotNull(episode.airDate, "Current match".takeIf { episode.isCurrent && group == ALL }, episode.otherFiles)
        Input(if (isMultiple) InputType.Checkbox else InputType.Radio) {
            classes("form-check-input")
            attr("aria-label", (listOf("${episode.number} ${episode.title}") + details).joinToString())
            // The same episode can be in several groups.
            if (!isMultiple) attr("name", "episode-$group")
            checked(episode.isChosen)
            onChange { episode.onChoose() }
        }
        EpisodePicture(episode.metadataId, episode.pictureUrl)
        Span({ classes("as-match-copy") }) {
            Span({ classes("as-match-title") }) { Text("${episode.number} · ${episode.title}") }
            if (details.isNotEmpty()) Span({ classes("as-match-meta") }) { Text(details.joinToString(" · ")) }
            episode.overview?.let { Span({ classes("as-match-overview") }) { Text(it) } }
        }
    }
}

@Composable
private fun EpisodePicture(
    id: MetadataId?,
    providerUrl: String? = null,
) {
    Span(
        { classes("as-picker-picture") },
    ) { PosterImage(listOfNotNull(id?.let(::CardImage)), "", PICTURE_WIDTH, providerUrl = providerUrl) }
}

@Composable
private fun Loading() {
    Div({ classes("as-match-loading") }) {
        Div({ classes("spinner-border", "spinner-border-sm") })
        Text("Loading…")
    }
}

/** What a file is matched with, to compare it with the name of the file. */
@Composable
internal fun MatchedEpisodesCard(match: MatchedEpisodes) {
    Div({ classes("as-matched-episodes") }) {
        match.episodes.forEach { episode ->
            Div({ classes("as-matched-episode") }) {
                EpisodePicture(episode.metadataId)
                Div({ classes("as-match-copy") }) {
                    Div({ classes("as-match-title") }) { Text("${episode.label} · ${episode.title}") }
                    Div({ classes("as-match-meta") }) {
                        Text(listOfNotNull(match.showTitle.ifEmpty { null }, episode.airDate?.toDateString()).joinToString(" · "))
                    }
                    episode.overview?.let { P({ classes("as-match-overview") }) { Text(it) } }
                }
            }
        }
    }
}
