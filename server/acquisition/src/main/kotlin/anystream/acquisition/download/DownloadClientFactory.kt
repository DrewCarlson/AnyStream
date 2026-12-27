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
package anystream.acquisition.download

import anystream.models.DownloadClientType
import io.ktor.client.engine.HttpClientEngine

/** Creates the client for its settings. */
fun interface DownloadClientFactory {
    fun create(
        type: DownloadClientType,
        config: DownloadClientConfig,
    ): DownloadClient
}

/** The clients that the server comes with. */
class BuiltInDownloadClients(
    private val engine: HttpClientEngine,
) : DownloadClientFactory {
    override fun create(
        type: DownloadClientType,
        config: DownloadClientConfig,
    ): DownloadClient =
        when (type) {
            DownloadClientType.QBITTORRENT -> QBittorrentDownloadClient(config, engine)
            DownloadClientType.SABNZBD -> SabnzbdDownloadClient(config, engine)
        }
}
