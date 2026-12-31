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
package anystream.ui.manage

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import anystream.models.PersonalRating
import anystream.presentation.manage.ManagedTitle
import anystream.presentation.manage.TitleFiles
import anystream.presentation.manage.TitleOptions
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.OverflowMenu
import anystream.ui.media.FilesSheet
import anystream.ui.media.RatingSheet
import anystream.ui.media.UserRatings
import anystream.ui.media.rememberShareAction
import anystream.ui.problem.ProblemDialog

/**
 * The menu of a book, an audiobook or an album.
 *
 * @param first what only fits to this one.
 * @param onMessage tells how sharing went.
 */
@Composable
internal fun TitleOptionsMenu(
    managed: ManagedTitle,
    options: TitleOptions,
    first: MenuGroup,
    onMessage: (String) -> Unit,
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
    val share = rememberShareAction(title, options.shareUrl, onMessage)
    OverflowMenu(
        groups = listOf(
            first,
            MenuGroup(rate, share?.menuAction()),
            options.menuGroup(managed),
            options.management.menuGroup(managed),
        ),
        title = title,
        isFilled = false,
    )
    if (rating != null && isRating) RatingSheet(title, rating, options.onRate, onDismiss = { isRating = false })
}

/** Also for a part of the title, like a track. */
internal fun TitleOptions.menuGroup(managed: ManagedTitle) =
    MenuGroup(
        files.menuAction(managed),
        MenuAction("Report a problem", Icons.Rounded.Flag) { onReportProblem(managed.id) },
    )

internal fun TitleFiles.menuAction(managed: ManagedTitle) = MenuAction("File details", Icons.Outlined.Info) { onShow(managed) }

/** What was opened from a menu. */
@Composable
internal fun TitleOptionSheets(options: TitleOptions) {
    ManagementSheets(options.management)
    TitleFilesSheet(options.files)
    options.problemForm?.let { ProblemDialog(it) }
}

@Composable
internal fun TitleFilesSheet(files: TitleFiles) {
    files.shown?.let { FilesSheet(it) }
}

/** What users think of a title. */
@Composable
internal fun TitleRatings(
    title: String,
    options: TitleOptions,
    alignment: Alignment.Horizontal,
) {
    var isRating by rememberSaveable { mutableStateOf(false) }
    val rating = options.rating ?: return
    UserRatings(options.averageRating, rating.value, onClick = { isRating = true }, alignment = alignment)
    if (isRating) RatingSheet(title, rating, options.onRate, onDismiss = { isRating = false })
}

internal val TitleOptions.message: String? get() = feedback?.run { listOfNotNull(title, detail).joinToString("\n") }
