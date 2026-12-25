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
package anystream.ui.media

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FilterListOff
import androidx.compose.runtime.Composable
import anystream.models.MediaKind
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.icon
import anystream.ui.theme.Motion
import anystream.ui.util.prefersReducedMotion

/**
 * Fades from one kind of [model] to another, like from loading to what was loaded. Updates of the same kind don't reset the scroll
 * position.
 */
@Composable
internal fun <T : Any> LibraryStateContent(
    model: T,
    content: @Composable (T) -> Unit,
) {
    val isReduced = prefersReducedMotion()
    AnimatedContent(
        targetState = model,
        contentKey = { it::class },
        transitionSpec = {
            if (isReduced) {
                EnterTransition.None togetherWith ExitTransition.None using null
            } else {
                fadeIn(Motion.enter()) togetherWith fadeOut(Motion.exit()) using null
            }
        },
    ) { content(it) }
}

/** @param onRefresh as desktops can't pull to load it again. */
@Composable
internal fun EmptyLibrary(
    mediaKind: MediaKind,
    onRefresh: (() -> Unit)? = null,
) = EmptyState("There's nothing in this library yet.", mediaKind.icon, actionLabel = "Refresh", onAction = onRefresh)

@Composable
internal fun NoMatches(onClear: () -> Unit) =
    EmptyState("Nothing matches these filters.", Icons.Rounded.FilterListOff, actionLabel = "Clear filters", onAction = onClear)

@Composable
internal fun LibraryFailure(onRetry: () -> Unit) = ErrorState("Couldn't load this library.", onRetry)
