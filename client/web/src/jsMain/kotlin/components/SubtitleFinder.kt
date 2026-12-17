/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.components

import androidx.compose.runtime.Composable
import anystream.components.media.MediaIcon
import anystream.components.media.MediaLoading
import anystream.models.api.details
import anystream.models.languageName
import anystream.presentation.subtitles.SubtitleFinderModel
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.selected
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/** Lets the user find subtitles at an online provider and download them to the server. */
@Composable
internal fun SubtitleFinder(
    model: SubtitleFinderModel,
    onClose: () -> Unit,
) {
    Dialog("Find subtitles", onClose) {
        model.language?.let { language ->
            Label(null, { classes("as-dialog-field") }) {
                Text("Language")
                Select({
                    classes("form-select")
                    onChange { model.onSelectLanguage(it.value!!) }
                }) {
                    model.languages.forEach { (code, name) ->
                        Option(code, { if (code == language) selected() }) { Text(name) }
                    }
                }
            }
        }
        model.message?.let { DialogError(it) }
        if (model.isSearching) MediaLoading("Searching for subtitles")
        model.results.orEmpty().forEach { subtitle ->
            val isDownloaded = model.isDownloaded(subtitle)
            Button({
                classes("as-playlist-choice")
                if (model.downloading != null) disabled()
                onClick { model.onDownload(subtitle) }
            }) {
                Span { Text(subtitle.release ?: languageName(subtitle.language)) }
                Span({ classes("as-media-muted") }) {
                    if (isDownloaded) MediaIcon("check-lg")
                    Text(
                        when {
                            subtitle == model.downloading -> "Downloading…"
                            isDownloaded -> " Downloaded · ${subtitle.details}"
                            else -> subtitle.details
                        },
                    )
                }
            }
        }
        if (model.downloaded.isNotEmpty()) H3 { Text("Downloaded") }
        model.downloaded.forEach { subtitle ->
            val name = subtitle.title ?: languageName(subtitle.language)
            Div({ classes("as-playlist-choice") }) {
                Span { Text(name) }
                Span({ classes("as-media-muted") }) { Text(languageName(subtitle.language)) }
                Button({
                    classes("as-btn-secondary")
                    attr("aria-label", "Remove $name")
                    onClick { model.onDelete(subtitle) }
                }) { Text("Remove") }
            }
        }
        Div({ classes("as-dialog-actions") }) {
            model.onRetry?.let { onRetry ->
                Button({
                    classes("as-btn-secondary")
                    onClick { onRetry() }
                }) { Text("Try again") }
            }
            Button({
                classes("as-btn-secondary")
                onClick { onClose() }
            }) { Text("Close") }
        }
    }
}
