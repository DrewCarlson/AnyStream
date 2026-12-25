/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.service.torrent

import anystream.config.AnyStreamConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.api.createClientPlugin
import qbittorrent.QBittorrentClient

/** What qBittorrent 5.0 calls differently than the client. */
private val NEW_NAMES = mapOf("pause" to "stop", "resume" to "start")

private val RenamedActions = createClientPlugin("RenamedActions") {
    onRequest { request, _ ->
        val path = request.url.pathSegments
        val name = NEW_NAMES[path.lastOrNull().orEmpty()]
        if (name != null) request.url.pathSegments = path.dropLast(1) + name
    }
}

/** With only the [engine] of the server, as the client brings its own way to read JSON. */
internal fun createQBittorrentClient(
    credentials: AnyStreamConfig.QbittorrentCredentials,
    engine: HttpClientEngine,
): QBittorrentClient =
    QBittorrentClient(
        baseUrl = credentials.url.trimEnd('/'),
        username = credentials.user,
        password = credentials.password,
        httpClient = HttpClient(engine) { install(RenamedActions) },
    )
