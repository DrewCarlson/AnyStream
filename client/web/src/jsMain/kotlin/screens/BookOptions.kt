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
import anystream.components.CardLink
import anystream.components.SectionHeader
import anystream.components.activity.BiIcon
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.TagElement
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement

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
