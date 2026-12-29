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
import kotlinx.datetime.DayOfWeek
import platform.Foundation.NSCalendar
import platform.Foundation.NSLocale
import platform.Foundation.NSLocaleDecimalSeparator
import platform.Foundation.NSLocaleGroupingSeparator
import platform.Foundation.currentLocale
import platform.Foundation.preferredLanguages

internal actual fun findLanguage(): String? = NSLocale.preferredLanguages.firstOrNull() as? String

actual fun findNumberStyle(): NumberStyle {
    val locale = NSLocale.currentLocale

    fun find(key: String?): Char? = (key?.let(locale::objectForKey) as? String)?.firstOrNull()
    return NumberStyle(find(NSLocaleDecimalSeparator) ?: '.', find(NSLocaleGroupingSeparator))
}

/** The system counts from 1 for Sunday. */
actual fun findFirstDayOfWeek(): DayOfWeek = DayOfWeek((NSCalendar.currentCalendar.firstWeekday.toInt() + 5) % 7 + 1)
