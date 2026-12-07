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
package anystream.service.dlna

import anystream.di.DATA_PATH
import anystream.di.ServerScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.SingleIn
import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.createParentDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

internal const val DLNA_PATH = "/api/dlna"
internal const val DEVICE_TYPE = "urn:schemas-upnp-org:device:MediaServer:1"
internal const val CONTENT_DIRECTORY = "urn:schemas-upnp-org:service:ContentDirectory:1"
internal const val CONNECTION_MANAGER = "urn:schemas-upnp-org:service:ConnectionManager:1"

/** What TVs know this server as. */
@SingleIn(ServerScope::class)
@Inject
class DlnaDevice(
    @param:Named(DATA_PATH)
    private val dataPath: Path,
) {
    /** Stays the same, otherwise TVs would list the server again after every start. */
    val id: UUID by lazy {
        val file = dataPath.resolve("dlna-id")
        val stored = if (file.exists()) runCatching { UUID.fromString(file.readText().trim()) }.getOrNull() else null
        stored ?: UUID.randomUUID().also { file.createParentDirectories().writeText(it.toString()) }
    }

    /** @param serverUrl where the TV reached the server. */
    fun describe(serverUrl: String): String =
        """
        <?xml version="1.0" encoding="utf-8"?>
        <root xmlns="urn:schemas-upnp-org:device-1-0" xmlns:dlna="urn:schemas-dlna-org:device-1-0">
          <specVersion><major>1</major><minor>0</minor></specVersion>
          <device>
            <deviceType>$DEVICE_TYPE</deviceType>
            <friendlyName>AnyStream</friendlyName>
            <manufacturer>AnyStream</manufacturer>
            <manufacturerURL>https://github.com/DrewCarlson/AnyStream</manufacturerURL>
            <modelName>AnyStream</modelName>
            <modelNumber>1</modelNumber>
            <UDN>uuid:$id</UDN>
            <dlna:X_DLNADOC>DMS-1.50</dlna:X_DLNADOC>
            <presentationURL>${escapeXml(serverUrl)}</presentationURL>
            <serviceList>
              ${describeService(CONTENT_DIRECTORY, "ContentDirectory", "content-directory")}
              ${describeService(CONNECTION_MANAGER, "ConnectionManager", "connection-manager")}
            </serviceList>
          </device>
        </root>
        """.trimIndent()

    /** There are no events, which some TVs only accept with an empty address for them. */
    private fun describeService(
        type: String,
        name: String,
        path: String,
    ): String =
        "<service><serviceType>$type</serviceType><serviceId>urn:upnp-org:serviceId:$name</serviceId>" +
            "<SCPDURL>$DLNA_PATH/$path.xml</SCPDURL><controlURL>$DLNA_PATH/$path</controlURL><eventSubURL></eventSubURL></service>"
}
