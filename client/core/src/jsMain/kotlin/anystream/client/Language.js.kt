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
package anystream.client

import anystream.models.api.NumberStyle
import kotlinx.browser.window

private external interface NumberPart {
    val type: String
    val value: String
}

internal actual fun findLanguage(): String? = window.navigator.language.ifEmpty { null }

actual fun findNumberStyle(): NumberStyle = findNumberStyle(findLanguage())

/** @param language null for the one of the browser. */
fun findNumberStyle(language: String?): NumberStyle {
    val tag = language ?: undefined
    // Some languages only separate thousands from five digits on.
    // It is called without "new", which Kotlin would take for all of the expression.
    val parts = js("Intl.NumberFormat(tag).formatToParts(1234567.5)").unsafeCast<Array<NumberPart>>()

    fun find(type: String): Char? = parts.find { it.type == type }?.value?.firstOrNull()
    return NumberStyle(find("decimal") ?: '.', find("group"))
}
