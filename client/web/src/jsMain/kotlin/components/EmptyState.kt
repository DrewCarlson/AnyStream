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
package anystream.components

import androidx.compose.runtime.Composable
import org.jetbrains.compose.web.dom.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class EmptyStateKind(
    val icon: String,
    val tone: String,
) {
    LIBRARY("bi-folder2-open", "#00afaa"),
    MOVIES("bi-film", "#ff6b3d"),
    SERIES("bi-tv", "#5ec8ff"),
    MUSIC("bi-music-note-beamed", "#a78bfa"),
    REQUESTS("bi-cloud-arrow-down", "#f27cb4"),
}

data class EmptyAction(
    val label: String,
    val icon: String? = null,
    val onClick: (() -> Unit)? = null,
)

/**
 * Reusable empty-state shell: decorative art, eyebrow, headline, body, and
 * up to two action buttons. Gate any action that requires elevated
 * permissions on the caller side — pass `primary = null` when the user
 * can't perform it.
 */
@Composable
fun EmptyState(
    kind: EmptyStateKind,
    title: String,
    body: String? = null,
    eyebrow: String? = null,
    primary: EmptyAction? = null,
    secondary: EmptyAction? = null,
    content: (@Composable () -> Unit)? = null,
) {
    Div({ classes("as-empty-state") }) {
        EmptyArt(kind)
        if (eyebrow != null) {
            Div({ classes("as-empty-eyebrow") }) { Text(eyebrow) }
        }
        H1({ classes("as-empty-title") }) { Text(title) }
        if (body != null) {
            P({ classes("as-empty-body") }) { Text(body) }
        }
        if (primary != null || secondary != null) {
            Div({ classes("as-empty-actions") }) {
                primary?.let { EmptyActionButton(it, primary = true) }
                secondary?.let { EmptyActionButton(it, primary = false) }
            }
        }
        content?.invoke()
    }
}

@Composable
private fun EmptyActionButton(
    action: EmptyAction,
    primary: Boolean,
) {
    Button(attrs = {
        classes(if (primary) "as-empty-primary" else "as-empty-secondary")
        action.onClick?.let { handler -> onClick { handler() } }
    }) {
        if (action.icon != null) {
            I({ classes("bi", action.icon, "me-2") })
        }
        Text(action.label)
    }
}

@Composable
private fun EmptyArt(kind: EmptyStateKind) {
    val tone = kind.tone
    Div({
        classes("as-empty-art")
        style {
            property("--as-empty-tone", tone)
        }
    }) {
        // Concentric decorative rings.
        Div({ classes("as-empty-art-glow") })
        Div({ classes("as-empty-art-ring-outer") })
        Div({ classes("as-empty-art-ring-inner") })
        Div({ classes("as-empty-art-ring-fade") })

        // Rain dots distributed around the outer ring.
        repeat(8) { i ->
            val angle = (i / 8.0) * 2.0 * PI
            val radius = 70.0
            val x = 90.0 + cos(angle) * radius
            val y = 90.0 + sin(angle) * radius
            val accent = i % 3 == 0
            val size = if (i % 2 == 0) 6 else 4
            Div({
                classes("as-empty-art-dot")
                if (accent) classes("accent")
                style {
                    property("left", "${x - size / 2.0}px")
                    property("top", "${y - size / 2.0}px")
                    property("width", "${size}px")
                    property("height", "${size}px")
                }
            })
        }

        Div({ classes("as-empty-art-chip") }) {
            I({ classes("bi", kind.icon) })
        }
    }
}

@Composable
fun EmptyStepCard(
    number: Int,
    icon: String,
    title: String,
    description: String,
) {
    Div({ classes("as-empty-step-card") }) {
        Div({ classes("as-empty-step-head") }) {
            Div({ classes("as-empty-step-num") }) { Text(number.toString()) }
            I({ classes("bi", icon, "as-empty-step-icon") })
        }
        Div({ classes("as-empty-step-title") }) { Text(title) }
        Div({ classes("as-empty-step-desc") }) { Text(description) }
    }
}

/** Small green-checked feature rows used below movies/series/music empty states. */
@Composable
fun EmptyFeatureRow(features: List<String>) {
    Div({ classes("as-empty-features") }) {
        features.forEach { feature ->
            Span({ classes("as-empty-feature") }) {
                I({ classes("bi", "bi-check-lg") })
                Span({ classes("ms-1") }) { Text(feature) }
            }
        }
    }
}
