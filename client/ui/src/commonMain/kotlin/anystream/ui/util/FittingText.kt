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
package anystream.ui.util

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/** Keeps what fits of something that was typed or pasted. The text behind the cursor was there before and stays. */
internal fun TextFieldValue.fittingInto(maxLength: Int): TextFieldValue {
    val excess = text.length - maxLength
    if (excess <= 0) return this
    val end = selection.end
    val start = (end - excess).coerceAtLeast(0)
    // Never a half of an emoji.
    val cursor = if (start > 0 && text[start - 1].isHighSurrogate()) start - 1 else start
    return TextFieldValue(text.removeRange(cursor, end).take(maxLength), TextRange(cursor))
}
