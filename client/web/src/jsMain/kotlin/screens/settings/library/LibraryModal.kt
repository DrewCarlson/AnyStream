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
package anystream.screens.settings.library

import androidx.compose.runtime.Composable
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*

@Composable
fun LibraryModal(
    title: String,
    subtitle: String? = null,
    width: Int = 680,
    onClose: () -> Unit,
    icon: @Composable (() -> Unit)? = null,
    footer: @Composable (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Div({
        classes("as-modal-backdrop")
        onClick { onClose() }
    }) {
        Div({
            classes("as-modal", "d-flex", "flex-column")
            attr("role", "dialog")
            attr("aria-modal", "true")
            attr("aria-label", title)
            style { maxWidth(width.px) }
            onClick { it.stopPropagation() }
        }) {
            Div({
                classes("d-flex", "align-items-center", "border-bottom")
                style {
                    gap(14.px)
                    padding(22.px, 24.px)
                }
            }) {
                icon?.invoke()
                Div({ classes("flex-grow-1", "overflow-hidden") }) {
                    Div({
                        classes("text-truncate")
                        style {
                            fontSize(20.px)
                            fontWeight(600)
                            letterSpacing((-0.3).px)
                        }
                    }) { Text(title) }
                    if (subtitle != null) {
                        Div({
                            style {
                                fontSize(12.px)
                                opacity(0.55)
                                marginTop(3.px)
                            }
                        }) { Text(subtitle) }
                    }
                }
                A(attrs = {
                    classes("as-iconbtn")
                    onClick { onClose() }
                }) { I({ classes("bi", "bi-x-lg") }) }
            }
            Div({
                classes("flex-grow-1", "overflow-auto")
                style { padding(20.px, 24.px) }
            }) { content() }
            if (footer != null) {
                Div({
                    classes("d-flex", "border-top", "justify-content-end")
                    style {
                        padding(14.px, 24.px)
                        gap(10.px)
                        backgroundColor(rgba(0, 0, 0, 0.2))
                    }
                }) { footer() }
            }
        }
    }
}

@Composable
fun PrimaryButton(
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Button(attrs = {
        classes("as-btn-primary")
        if (!enabled) {
            classes("disabled")
            disabled()
        }
        onClick { if (enabled) onClick() }
    }) { Text(label) }
}

@Composable
fun SecondaryButton(
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Button(attrs = {
        classes("as-btn-secondary")
        if (!enabled) {
            classes("disabled")
            disabled()
        }
        onClick { if (enabled) onClick() }
    }) { Text(label) }
}
