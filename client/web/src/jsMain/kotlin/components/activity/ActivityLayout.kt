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
package anystream.components.activity

import androidx.compose.runtime.Composable
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Text

/**
 * Small uppercase header used inside drill-ins. Optional [trailing]
 * content renders right-aligned (count, action group, etc.).
 */
@Composable
fun SectionTitle(
    label: String,
    trailing: (@Composable () -> Unit)? = null,
) {
    Div({ classes("as-activity-section-title") }) {
        H3({ classes("as-activity-section-title-text") }) { Text(label) }
        if (trailing != null) {
            Div({ classes("as-activity-section-title-trailing") }) { trailing() }
        }
    }
}
