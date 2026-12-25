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
package anystream.ui.login

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.LifecycleStartEffect
import anystream.client.DiscoveredServer
import anystream.presentation.auth.NearbyServers
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.keepsFocus
import kotlinx.coroutines.launch

/** Shows nothing until a server is found. */
@Composable
internal fun NearbyServerList(
    nearbyServers: NearbyServers,
    isEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    var servers by remember { mutableStateOf(emptyList<DiscoveredServer>()) }
    val scope = rememberCoroutineScope()
    // The search needs power, and Android doesn't recompose what isn't visible, so an effect with a state would continue.
    LifecycleStartEffect(nearbyServers.servers) {
        val search = scope.launch { nearbyServers.servers.collect { servers = it } }
        onStopOrDispose { search.cancel() }
    }
    if (servers.isEmpty()) return
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Text(
            text = "On your network",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        servers.forEach { server ->
            // More addresses are found later, which must not take the focus away.
            key(server.name, server.urls.first()) {
                Surface(
                    onClick = { nearbyServers.onSelect(server) },
                    modifier = Modifier.fillMaxWidth().keepsFocus(),
                    enabled = isEnabled,
                    shape = Corners.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    Column(Modifier.padding(horizontal = Space.m, vertical = Space.s)) {
                        Text(
                            text = server.name,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        // The name can be wrong, the address tells where the password would go.
                        Text(
                            text = server.urls.first(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
