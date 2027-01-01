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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.DialogFrame
import anystream.components.ErrorState
import anystream.components.IconButton
import anystream.components.activity.BiIcon
import anystream.components.settings.findWith
import anystream.presentation.policies.ReleaseScoreModel
import anystream.presentation.releases.KEPT_FILE_CHOICES
import anystream.presentation.releases.ReleaseAction
import anystream.presentation.releases.ReleaseLink
import anystream.presentation.releases.ReleaseModel
import anystream.presentation.releases.ReleaseOrder
import anystream.presentation.releases.ReleaseSorting
import anystream.presentation.releases.SearchStatus
import anystream.presentation.releases.SuggestedReleaseModel
import anystream.presentation.releases.releaseNameWords
import anystream.screens.settings.sections.LoadingText
import anystream.screens.settings.sections.SettingsButton
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.A
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.TagElement
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement

/**
 * @param isNamed whether the name of the release comes first, for results that aren't all for the same title.
 * @param isPrimary for the one that is usually the right choice.
 * @param onDownload null to only offer it in the details.
 */
@Composable
internal fun ReleaseRow(
    release: ReleaseModel,
    isNamed: Boolean = false,
    isPrimary: Boolean = false,
    onOpen: () -> Unit,
    onDownload: (() -> Unit)?,
) {
    // In a list of all kinds of titles, the name says more.
    val score = release.score.takeUnless { isNamed }
    Li({
        classes("as-release")
        if (isPrimary) classes("is-primary")
        if (score != null) classes("has-score")
        attr(RELEASE_ID, release.id)
    }) {
        Div({ classes("as-release-text") }) {
            Button({
                classes("as-release-main")
                type(ButtonType.Button)
                attr("aria-haspopup", "dialog")
                onClick { onOpen() }
            }) {
                if (score == null) {
                    Span({ classes("as-setting-label") }) { if (isNamed) ReleaseName(release.name) else Text(release.quality) }
                    Span({ classes("as-setting-hint") }) {
                        val quality = release.quality.takeIf { isNamed && release.release.quality != null }
                        val part = release.part.takeIf { !isNamed }
                        Text((listOfNotNull(quality, part) + release.details).joinToString(" · "))
                    }
                } else {
                    ScoredHeading(release, score, isPrimary)
                }
                release.reasons.firstOrNull()?.let { Span({ classes("as-release-reason") }) { Text(it) } }
                (release.hints + listOfNotNull(release.warning)).forEach { Span({ classes("as-setting-hint") }) { Text(it) } }
                if (isPrimary) release.note?.let { Span({ classes("as-setting-hint") }) { Text(it) } }
            }
            // Text in a button can't be selected.
            if (!isNamed) P({ classes("as-release-name") }) { ReleaseName(release.name) }
        }
        when {
            release.isAdded -> Span({ classes("as-release-added") }) {
                BiIcon("bi-check-lg")
                Text("Added")
            }

            onDownload != null && isPrimary -> Button({
                classes("as-btn-primary")
                type(ButtonType.Button)
                // It keeps the focus this way.
                if (release.isAdding) attr("aria-disabled", "true")
                onClick { if (!release.isAdding) onDownload() }
            }) { Text(if (release.isAdding) "Adding…" else "Download") }

            onDownload != null && release.isAdding -> Span({
                classes("as-release-added")
                attr("role", "status")
            }) { Text("Adding…") }

            onDownload != null && score != null -> Button({
                classes("as-btn-secondary", "is-short")
                type(ButtonType.Button)
                val label = release.action?.label ?: "Download"
                attr("aria-label", "$label ${release.name}")
                title(label)
                onClick { onDownload() }
            }) {
                BiIcon("bi-download")
                Span { Text(if (release.action == ReleaseAction.DOWNLOAD_ANYWAY) ReleaseAction.DOWNLOAD_ANYWAY.label else "Download") }
            }

            onDownload != null -> IconButton(
                icon = "bi-download",
                label = "Download ${release.name}",
                tooltip = "Download",
            ) { onDownload() }
        }
        if (score != null && release.explanation != null) {
            Div({ classes("as-release-why") }) {
                H3 { Text("Why this one") }
                P { Text(release.explanation.orEmpty()) }
                ReleaseScoreParts(score)
            }
        }
    }
}

/** Who made it and how well it fits, then what is worth to know. */
@Composable
private fun ScoredHeading(
    release: ReleaseModel,
    score: ReleaseScoreModel,
    isBest: Boolean,
) {
    Span({ classes("as-release-heading") }) {
        Span({ classes("as-setting-label") }) { Text(release.heading) }
        // Otherwise the reason below says it.
        if (score.refused == null) {
            Text(" ")
            Span({
                classes("as-score-text")
                if (isBest) classes("is-best")
            }) { Text(if (isBest) "${score.percentText} · Best match" else score.percentText) }
        }
    }
    ReleaseLabels(listOfNotNull(release.part) + release.labels)
    release.sites?.let { Span({ classes("as-setting-hint") }) { Text(it) } }
}

/** In lines that end after a dot or a space. Nothing is added to the text for that, so that it can be copied. */
@Composable
internal fun ReleaseName(name: String) {
    releaseNameWords(name).forEach { word ->
        Text(word)
        TagElement<HTMLElement>("wbr", null, null)
    }
}

private const val RELEASE_ID = "data-release"

/** The button that opens the details of a release in a list. */
internal fun Element.findRelease(id: String): HTMLElement? = findWith(RELEASE_ID, id)?.querySelector(".as-release-main") as? HTMLElement

/** The one that downloads it at once, if there is one. */
internal fun Element.findReleaseDownload(id: String): HTMLElement? =
    findWith(RELEASE_ID, id)?.querySelector(":scope > .as-btn-primary, :scope > .as-btn-secondary, .as-iconbtn") as? HTMLElement

/** Of the row that has [element]. */
internal fun releaseIdAt(element: Element?): String? = element?.closest("[$RELEASE_ID]")?.getAttribute(RELEASE_ID)

/**
 * Which sites have answered, and why others haven't.
 *
 * @param onSearchAgain null when there is another button for it.
 */
@Composable
internal fun ReleaseSearchStatus(
    status: SearchStatus,
    sorting: ReleaseSorting? = null,
    onSearchAgain: (() -> Unit)? = null,
) {
    Div({ classes("as-release-status") }) {
        Div({
            classes("as-setting-text")
            attr("role", "status")
        }) {
            Div({ classes("as-release-progress") }) {
                if (status.isSearching) Span({ classes("spinner-border", "spinner-border-sm") })
                Text(status.text ?: if (status.isSearching) "Searching…" else "")
            }
            status.failures.forEach { Div({ classes("as-setting-hint") }) { Text(it) } }
        }
        sorting?.let { ReleaseSortFields(it) }
        if (!status.isSearching && onSearchAgain != null) SettingsButton("Search again", onClick = onSearchAgain)
    }
}

@Composable
internal fun ReleaseSortFields(sorting: ReleaseSorting) {
    val order = sorting.order
    Div({ classes("as-release-sort") }) {
        DialogSelect("Sort by", sorting.options, order.sort, isLabelShown = false) { sorting.onChange(ReleaseOrder(it)) }
        order.reversed.directionLabel?.let { label ->
            IconButton(if (order.isDescending) "bi-sort-down" else "bi-sort-up", label) { sorting.onChange(order.reversed) }
        }
    }
}

/** The names of files, each in its own line. */
@Composable
internal fun FileNames(names: List<String>) {
    if (names.isNotEmpty()) Ul({ classes("as-release-files") }) { names.forEach { Li { ReleaseName(it) } } }
}

/** @param downloadLabel of the button, null when it isn't possible. */
@Composable
internal fun ReleaseDetailsDialog(
    release: ReleaseModel,
    error: String?,
    downloadLabel: String? = release.action?.label,
    onDownload: (episodeOrder: String?, replacesKept: Boolean) -> Unit,
    onClose: () -> Unit,
) {
    var order by remember(release.id) { mutableStateOf<String?>(null) }
    var replacesKept by remember(release.id) { mutableStateOf(false) }
    val choices = release.episodeChoices
    val label = if (replacesKept && release.action == ReleaseAction.DOWNLOAD) ReleaseAction.REPLACE.label else downloadLabel
    ReleaseDetailsFrame(
        quality = release.quality,
        name = release.name,
        error = error,
        onClose = onClose,
        content = {
            ReleaseDetails(release, canDownload = downloadLabel != null) {
                if (release.keptFiles.isNotEmpty() && downloadLabel != null) {
                    Div({ classes("as-dialog-part") }) {
                        DialogSelect("Files in your library", KEPT_FILE_CHOICES.map { it.second to it.first }, replacesKept) {
                            replacesKept = it
                        }
                        FileNames(release.keptFiles)
                    }
                }
            }
            if (choices.isNotEmpty() && downloadLabel != null) {
                Div({ classes("as-dialog-part") }) {
                    DialogSelect(
                        label = "Episodes",
                        options =
                            listOf<Pair<String?, String>>(null to "Choose how they are counted") + choices.map { it.order to it.label },
                        selected = order,
                    ) { order = it }
                }
            }
        },
        action = {
            if (downloadLabel != null && !release.isAdded) {
                Button({
                    classes(if (release.isAdvised) "as-btn-primary" else "as-btn-secondary")
                    type(ButtonType.Button)
                    if (choices.isNotEmpty() && order == null) disabled()
                    if (release.isAdding) attr("aria-disabled", "true")
                    onClick { if (!release.isAdding) onDownload(order, replacesKept) }
                }) { Text(if (release.isAdding) "Adding…" else label.orEmpty()) }
            }
        },
    )
}

/** What the server suggests for a movie or an episode, before it's downloaded. */
@Composable
internal fun SuggestedReleaseDialog(
    model: SuggestedReleaseModel,
    onDownload: () -> Unit,
    onClose: () -> Unit,
) {
    val release = model.release
    val failure = model.failure
    ReleaseDetailsFrame(
        quality = model.quality,
        name = model.name,
        error = null,
        onClose = onClose,
        content = {
            when {
                release != null -> ReleaseDetails(release, canDownload = release.action != null)
                failure != null -> ErrorState("Couldn't load the release", failure, model.onRetry)
                else -> LoadingText()
            }
        },
        action = {
            release?.action?.let { action ->
                Button({
                    classes("as-btn-primary")
                    type(ButtonType.Button)
                    onClick { onDownload() }
                }) { Text(action.label) }
            }
        },
    )
}

/** @param choices about the files that are there. */
@Composable
private fun ReleaseDetails(
    release: ReleaseModel,
    canDownload: Boolean,
    choices: @Composable () -> Unit = {},
) {
    if (release.reasons.isNotEmpty()) {
        H3 { Text("Not suitable") }
        Ul({ classes("as-release-reasons") }) { release.reasons.forEach { reason -> Li { Text(reason) } } }
    }
    Div({ classes("as-release-effects") }) {
        choices()
        (release.hints + listOfNotNull(release.warning)).forEach { P({ classes("as-setting-hint") }) { Text(it) } }
        if (canDownload) release.note?.let { P({ classes("as-setting-hint") }) { Text(it) } }
        FileNames(release.replacedFiles)
    }
    release.score?.takeIf { it.parts.isNotEmpty() }?.let { score ->
        Div({ classes("as-release-why") }) {
            val refused = score.refused
            val title = when {
                refused != null -> "Not allowed: $refused"
                release.explanation != null -> "Why this one"
                else -> "Fits the policy: ${score.percentText}"
            }
            H3 { Text(title) }
            release.explanation?.let { P { Text(it) } }
            ReleaseScoreParts(score)
        }
    }
    release.facts.forEach { (name, value) ->
        Div({ classes("as-setting-row") }) {
            Div({ classes("as-setting-text", "as-setting-label") }) { Text(name) }
            Span({ classes("as-setting-value") }) { Text(value) }
        }
    }
    release.links.forEach { ReleaseSiteLink(it) }
}

/** @param action next to the button that closes it. */
@Composable
private fun ReleaseDetailsFrame(
    quality: String,
    name: String,
    error: String?,
    onClose: () -> Unit,
    content: @Composable () -> Unit,
    action: @Composable () -> Unit,
) {
    DialogFrame("Release", onClose, attrs = { classes("as-form-dialog") }) {
        Div({ classes("as-form") }) {
            Div({ classes("as-form-header") }) {
                H2({
                    tabIndex(-1)
                    attr("autofocus", "")
                }) { Text(quality) }
                P({ classes("as-release-name") }) { ReleaseName(name) }
            }
            Div({ classes("as-form-body") }) { content() }
            error?.let { ReleaseError(it) }
            Div({ classes("as-form-footer") }) {
                Button({
                    classes("as-btn-secondary")
                    type(ButtonType.Button)
                    onClick { onClose() }
                }) { Text("Close") }
                action()
            }
        }
    }
}

/** Next to the buttons, as the list above can be long. */
@Composable
internal fun ReleaseError(message: String) {
    Div({
        classes("as-form-answer", "is-bad", "as-release-error")
        attr("role", "alert")
    }) {
        BiIcon("bi-exclamation-circle")
        Div { Text(message) }
    }
}

/** To the page of the site about a release. */
@Composable
internal fun ReleaseSiteLink(link: ReleaseLink) {
    A(link.url, {
        classes("as-setting-row")
        attr("target", "_blank")
        // The site doesn't have to know where this server is.
        attr("rel", "noopener noreferrer")
    }) {
        Div({ classes("as-setting-text", "as-setting-label") }) { Text("Open on ${link.siteName}") }
        BiIcon("bi-box-arrow-up-right")
    }
}
