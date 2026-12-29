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
package anystream.ui.books

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import anystream.models.PersonalRating
import anystream.models.UserMediaState
import anystream.presentation.books.BookMarks
import anystream.presentation.books.BookOptions
import anystream.presentation.manage.ManagedTitle
import anystream.ui.components.BottomSheet
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.MenuRow
import anystream.ui.components.MessageBar
import anystream.ui.components.OverflowMenu
import anystream.ui.components.SectionHeader
import anystream.ui.components.SheetTitle
import anystream.ui.manage.ManagementSheets
import anystream.ui.manage.menuGroup
import anystream.ui.media.RatingSheet
import anystream.ui.media.SecondaryTextColor
import anystream.ui.media.UserRatings
import anystream.ui.problem.ProblemDialog
import anystream.ui.theme.Space
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.screenMargin
import anystream.ui.util.takesFocus

/**
 * The menu of a book or an audiobook.
 *
 * @param first what only fits to this one.
 */
@Composable
internal fun BookOptionsMenu(
    managed: ManagedTitle,
    options: BookOptions,
    first: MenuGroup,
) {
    val title = managed.title
    var isRating by rememberSaveable { mutableStateOf(false) }
    val rating = options.rating
    val rate = rating?.let {
        MenuAction(
            label = it.value?.let { value -> "Your rating: ${PersonalRating.starsText(value)}" } ?: "Rate",
            icon = if (it.value == null) Icons.Outlined.StarOutline else Icons.Rounded.Star,
            onClick = { isRating = true },
        )
    }
    OverflowMenu(
        groups = listOf(
            first,
            MenuGroup(rate),
            MenuGroup(MenuAction("Report a problem", Icons.Rounded.Flag, onClick = options.onReportProblem)),
            options.management.menuGroup(managed),
        ),
        title = title,
        isFilled = false,
    )
    if (rating != null && isRating) RatingSheet(title, rating, options.onRate, onDismiss = { isRating = false })
    ManagementSheets(options.management)
    options.problemForm?.let { ProblemDialog(it) }
}

/** What users think of a book or an audiobook. */
@Composable
internal fun BookRatings(
    title: String,
    options: BookOptions,
    alignment: Alignment.Horizontal,
) {
    var isRating by rememberSaveable { mutableStateOf(false) }
    val rating = options.rating ?: return
    UserRatings(options.averageRating, rating.value, onClick = { isRating = true }, alignment = alignment)
    if (isRating) RatingSheet(title, rating, options.onRate, onDismiss = { isRating = false })
}

/** The menu of a card. */
@Composable
internal fun BookMarksSheet(
    title: String,
    state: UserMediaState?,
    isAudiobook: Boolean,
    onChange: (isFinished: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val actions = listOfNotNull(
        MenuAction(if (isAudiobook) "Mark as finished" else "Mark as read", Icons.Outlined.CheckCircle) { onChange(true) }
            .takeIf { state?.isWatched != true },
        MenuAction(if (isAudiobook) "Mark as not started" else "Mark as unread", Icons.Rounded.VisibilityOff) { onChange(false) }
            .takeIf { state != null },
    )
    BottomSheet(onDismiss) {
        SheetTitle(title)
        actions.forEachIndexed { index, action ->
            MenuRow(
                label = action.label,
                icon = action.icon,
                onClick = {
                    onDismiss()
                    action.onClick()
                },
                modifier = Modifier.takesFocus(index == 0),
            )
        }
    }
}

/** What went wrong on a screen with books, or was done there. */
@Composable
internal fun BoxScope.BookMessage(
    message: String?,
    onDismiss: () -> Unit,
) = MessageBar(message, onDismiss, Modifier.align(Alignment.BottomCenter).padding(bottom = navigationBarHeight()))

@Composable
internal fun BoxScope.BookMessage(marks: BookMarks) = BookMessage(marks.message, marks.onMessageShown)

internal val BookOptions.message: String? get() = feedback?.run { listOfNotNull(title, detail).joinToString("\n") }

/** Like the publisher. */
internal fun LazyListScope.bookFacts(facts: List<Pair<String, String>>) {
    if (facts.isEmpty()) return
    item(key = "facts") {
        Column {
            SectionHeader("Details")
            facts.forEach { (label, value) ->
                Text(
                    text = "$label: $value",
                    modifier = Modifier.padding(horizontal = screenMargin, vertical = Space.xxs),
                    color = SecondaryTextColor,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}
