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
package anystream.metadata.providers.wire

import wire.models.WireAttribution
import wire.models.WireProvider
import wire.models.WireText

/** Null when nobody has to be named. */
internal fun WireAttribution.toCredit(): String? {
    val license = license?.takeUnless { it.startsWith("CC0") } ?: return null
    val name = author ?: when (provider) {
        WireProvider.WIKIPEDIA -> "Wikipedia"
        WireProvider.WIKIMEDIA_COMMONS -> "Wikimedia Commons"
        else -> provider
    }
    val source = listOfNotNull(name, url).joinToString(", ")
    return "$source ($license${licenseUrl?.let { ", $it" }.orEmpty()})"
}

/** The English one if there is any. Apps show a text as it is, so the credit that its license asks for is a part of it. */
internal fun List<WireText>.toPlainText(): String? {
    val text = firstOrNull { it.language == "en" } ?: firstOrNull() ?: return null
    val credit = text.source.toCredit()
    return if (credit == null) text.text else "${text.text}\n\nSource: $credit"
}
