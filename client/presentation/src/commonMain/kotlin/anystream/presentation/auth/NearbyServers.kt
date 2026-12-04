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
package anystream.presentation.auth

import anystream.client.DiscoveredServer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** Servers in the local network, to choose one instead of typing its address. */
data class NearbyServers(
    /** Only searches while it is collected, which a screen should stop when it isn't visible. */
    val servers: Flow<List<DiscoveredServer>> = emptyFlow(),
    /** How often the address was replaced by one of the chosen server, the form has to show it then. */
    val replacements: Int = 0,
    val onSelect: (DiscoveredServer) -> Unit = {},
)
