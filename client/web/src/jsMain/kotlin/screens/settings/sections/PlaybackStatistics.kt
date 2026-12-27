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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import anystream.LocalAnyStreamClient
import anystream.models.Permission
import anystream.screens.statistics.StatisticsPage

/** What everyone on the server has played, only for administrators. */
@Composable
fun PlaybackStatisticsSection() {
    val client = LocalAnyStreamClient.current
    val permissions by remember { client.user.permissions }.collectAsState(null)
    if (Permission.check(Permission.Global, permissions.orEmpty())) StatisticsPage(isServer = true)
}
