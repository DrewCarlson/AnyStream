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
package anystream.presentation.app

import anystream.routing.Routes
import kotlin.time.Instant

/** What a message tells the user. */
data class AppNotice(
    val title: String,
    val text: String? = null,
    val opens: Routes,
    /** Identifies it together with the user and what it is about. Later news are another one. */
    val until: Instant,
)

/** A message above all screens. Most aren't shown before a player is closed. */
data class AppMessage(
    val notice: AppNotice,
    /** Whether something else has told it meanwhile, like another tab of the browser. */
    val wasTold: () -> Boolean = { false },
    /** Each one is only shown once on a device, whether or not somebody looks at it. */
    val onShown: () -> Unit = {},
    val onOpen: () -> Unit = {},
    /** What [onOpen] does. */
    val openLabel: String = "Open",
    /** For what has to be seen in time, which is also shown while something plays. Null for news, which disappear by themselves. */
    val onDismiss: (() -> Unit)? = null,
)
