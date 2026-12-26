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
import anystream.components.CardLink
import anystream.components.ContextMenuItem
import anystream.components.IconButton
import anystream.components.LocalToaster
import anystream.components.OverflowMenu
import anystream.components.ProblemDialog
import anystream.components.SectionHeader
import anystream.components.activity.BiIcon
import anystream.components.media.ArtworkDialog
import anystream.components.media.ArtworkFormat
import anystream.components.media.BookMatchDialog
import anystream.components.media.EditDetailsDialog
import anystream.components.media.RatingDialog
import anystream.components.show
import anystream.models.MetadataId
import anystream.models.PersonalRating
import anystream.presentation.books.BookOptions
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.TagElement
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement

/** The rating, and in the menu everything that isn't done often. Books and audiobooks have the same after their own buttons. */
@Composable
internal fun BookOptionButtons(
    id: MetadataId,
    title: String,
    author: String,
    options: BookOptions,
    artwork: ArtworkFormat,
    /** What only fits to this book. */
    first: List<ContextMenuItem>,
) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    var isRating by remember { mutableStateOf(false) }
    var isEditing by remember { mutableStateOf(false) }
    var isChoosingArtwork by remember { mutableStateOf(false) }
    var isMatching by remember { mutableStateOf(false) }
    LaunchedEffect(options.feedback) {
        val feedback = options.feedback ?: return@LaunchedEffect
        toaster.show(feedback, title)
        options.onFeedbackShown()
    }
    options.rating?.let { rating ->
        val value = rating.value
        IconButton(
            icon = if (value == null) "bi-star" else "bi-star-fill",
            label = if (value == null) "Rate" else "Change your rating, $value of ${PersonalRating.MAX}",
            isActive = value != null,
        ) { isRating = true }
        if (isRating) RatingDialog(title, rating, options.onRate, onClose = { isRating = false })
    }
    val managing = options.onRefresh?.let { onRefresh ->
        listOf(
            ContextMenuItem.action("Edit details", icon = "bi-pencil") { isEditing = true },
            ContextMenuItem.action("Change artwork", icon = "bi-image") { isChoosingArtwork = true },
            ContextMenuItem.action("Fix match", icon = "bi-search") { isMatching = true },
            ContextMenuItem.action("Refresh metadata", icon = "bi-arrow-repeat", onClick = onRefresh),
        )
    }
    val report = ContextMenuItem.action("Report a problem", icon = "bi-flag", onClick = options.onReportProblem)
    OverflowMenu(listOf(first, listOf(report), managing.orEmpty()))
    if (isEditing) EditDetailsDialog(id, onChanged = client.books::onChanged, onClose = { isEditing = false })
    if (isChoosingArtwork) {
        ArtworkDialog(
            id,
            onClose = {
                isChoosingArtwork = false
                // The first cover also has to appear.
                client.books.onChanged()
            },
            format = artwork,
        )
    }
    if (isMatching) BookMatchDialog(id, title, author, onClose = { isMatching = false })
    options.problemForm?.let { ProblemDialog(it) }
}

/** The other edition of a work, to read or to listen to. */
@Composable
internal fun OtherEditionLink(
    url: String,
    label: String,
    icon: String,
) {
    CardLink(url, { classes("as-btn-secondary") }) {
        BiIcon(icon)
        Text(label)
    }
}

@Composable
internal fun BookFacts(facts: List<Pair<String, String>>) {
    if (facts.isEmpty()) return
    SectionHeader("Details")
    TagElement<HTMLElement>("dl", { classes("as-media-facts") }) {
        facts.forEach { (label, value) ->
            Div {
                TagElement<HTMLElement>("dt", {}) { Text(label) }
                TagElement<HTMLElement>("dd", {}) { Text(value) }
            }
        }
    }
}

/** Like "Your rating: 8/10", null without one. */
internal val BookOptions.ratingLabel: String? get() = rating?.value?.let { "Your rating: $it/${PersonalRating.MAX}" }
