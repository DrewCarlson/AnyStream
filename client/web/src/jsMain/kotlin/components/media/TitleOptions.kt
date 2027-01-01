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
package anystream.components.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.ContextMenuItem
import anystream.components.Dialog
import anystream.components.IconButton
import anystream.components.LinkedText
import anystream.components.LocalToaster
import anystream.components.OverflowMenu
import anystream.components.ProblemDialog
import anystream.components.Toaster
import anystream.components.show
import anystream.presentation.manage.ManagedTitle
import anystream.presentation.manage.TitleFiles
import anystream.presentation.manage.TitleFilesModel
import anystream.presentation.manage.TitleOptions
import anystream.presentation.media.FileModel
import anystream.screens.settings.fileAddress
import anystream.util.shareLink
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.TagElement
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement

/** The rating, and in the menu everything that isn't done often. They come after the buttons that only fit to the title. */
@Composable
internal fun TitleOptionButtons(
    managed: ManagedTitle,
    options: TitleOptions,
    /** What only fits to this title. */
    first: List<List<ContextMenuItem>>,
) {
    val toaster = LocalToaster.current
    var isRating by remember { mutableStateOf(false) }
    options.rating?.let { rating ->
        IconButton(
            icon = if (rating.value == null) "bi-star" else "bi-star-fill",
            label = rating.changeLabel,
            isActive = rating.value != null,
        ) { isRating = true }
        if (isRating) RatingDialog(managed.title, rating, options.onRate, onClose = { isRating = false })
    }
    val share = options.shareUrl?.let { url ->
        ContextMenuItem.action("Share", icon = "bi-share") { shareLink(managed.title, url, toaster) }
    }
    OverflowMenu(first + listOf(listOfNotNull(share) + options.menuItems(managed), options.management.menuItems(managed)))
}

/** Also for a part of the title, like a track. */
internal fun TitleOptions.menuItems(managed: ManagedTitle): List<ContextMenuItem> =
    listOf(
        files.menuItem(managed),
        ContextMenuItem.action("Report a problem", icon = "bi-flag") { onReportProblem(managed.id) },
    )

internal fun TitleFiles.menuItem(managed: ManagedTitle) =
    ContextMenuItem.action("File details", icon = "bi-file-earmark-text") { onShow(managed) }

/** What was opened from a menu, and how it went. */
@Composable
internal fun TitleOptionDialogs(
    title: String?,
    options: TitleOptions,
) {
    val toaster = LocalToaster.current
    LaunchedEffect(options.feedback) {
        toaster.show(options.feedback ?: return@LaunchedEffect, title)
        options.onFeedbackShown()
    }
    ManagementDialogs(options.management)
    TitleFilesDialog(options.files)
    options.problemForm?.let { ProblemDialog(it) }
}

/** What users think of a title. */
@Composable
internal fun TitleRatings(
    title: String,
    options: TitleOptions,
) {
    var isRating by remember { mutableStateOf(false) }
    val rating = options.rating ?: return
    UserRatings(options.averageRating, rating.value, onRate = { isRating = true })
    if (isRating) RatingDialog(title, rating, options.onRate, onClose = { isRating = false })
}

@Composable
internal fun TitleFilesDialog(files: TitleFiles) {
    val model = files.shown ?: return
    Dialog(model.title, model.onClose) { TitleFilesContent(model) }
}

@Composable
private fun TitleFilesContent(model: TitleFilesModel) {
    val files = model.files
    val onRetry = model.onRetry
    when {
        onRetry != null -> {
            P({ attr("role", "alert") }) { Text("Couldn't load the file details. Check your connection and try again.") }
            Button({
                classes("as-btn-secondary")
                attr("type", "button")
                onClick { onRetry() }
            }) { Text("Try again") }
        }

        files == null -> {
            MediaLoading("Loading file details")
        }

        files.isEmpty() -> {
            P({ classes("as-media-muted") }) { Text("There are no files for this title.") }
        }

        else -> {
            Div({ classes("as-media-files") }) {
                files.forEach { TitleFile(it, isOnly = files.size == 1, model.canManage) }
            }
        }
    }
}

@Composable
private fun TitleFile(
    file: FileModel,
    isOnly: Boolean,
    canManage: Boolean,
) {
    val onDownload = rememberFileDownload()
    MediaFile(file.name, isOpen = isOnly, summary = { if (file.summary.isNotEmpty()) Span { Text(file.summary) } }) {
        P({ classes("as-media-file-path") }) { Text(file.path ?: file.name) }
        if (!file.isAnalyzed) P { Text("File details aren't available yet.") }
        MediaTracks("Video", file.video)
        MediaTracks("Audio", file.audio)
        MediaTracks("Subtitles", file.subtitles)
        if (canManage || onDownload != null) {
            Div({ classes("as-media-file-actions") }) {
                onDownload?.let { DownloadFileButton(file.id, it) }
                if (canManage) LinkedText(fileAddress(file.id.value), attrs = { classes("as-btn-secondary") }) { Text("Manage file") }
            }
        }
    }
}

/** The name of a file, that opens its [details]. */
@Composable
internal fun MediaFile(
    name: String,
    isOpen: Boolean = false,
    summary: @Composable () -> Unit,
    details: @Composable () -> Unit,
) {
    TagElement<HTMLElement>("details", {
        classes("as-media-file")
        if (isOpen) attr("open", "")
    }) {
        TagElement<HTMLElement>("summary", {}) {
            Span({
                classes("as-media-filename")
                attr("title", name)
            }) { Text(name) }
            Span({ classes("as-media-file-summary") }) { summary() }
            MediaIcon("chevron-down")
        }
        Div({ classes("as-media-file-details") }) { details() }
    }
}
