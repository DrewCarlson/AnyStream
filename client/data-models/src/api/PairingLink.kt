/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.models.api

private const val MAX_LENGTH = 512
private val CODE = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")

/** For [toServerAddress]. Names in other alphabets could look like the ones of another server. */
private val SERVER = Regex("(https?)://([a-z0-9.-]{1,253}|\\[[0-9a-f:.]{2,45}\\])(?::([0-9]{1,5}))?/?")
private val WEB_LINK = Regex("([^/]+://[^/]+)/pair/?#(.*)")
private val APP_LINK = Regex("anystream://pair/?\\?(.*)")

/** What [toServerAddress] can contain and links can't. */
private val ESCAPES = mapOf(":" to "%3A", "/" to "%2F", "[" to "%5B", "]" to "%5D")

/**
 * What a device shows as a QR code while it waits for a phone, so that the camera of the phone opens the app. It can be written by
 * anyone. Knowing the code signs nobody in, a user has to approve it.
 */
data class PairingLink(
    val code: String,
    /** Where the device wants to sign in. Only to be shown, the app always asks its own server. */
    val server: String,
) {
    /** A page of the [server]. What is behind the `#` isn't sent to it, and doesn't end up in any log. */
    fun toWebUrl(): String = "$server/pair#c=$code"

    fun toAppUrl(): String =
        "anystream://pair?c=$code&s=${ESCAPES.entries.fold(server) { text, (char, escape) -> text.replace(char, escape) }}"

    companion object {
        /** Null unless everything in [text] is as expected. */
        fun parse(text: String): PairingLink? {
            if (text.length > MAX_LENGTH) return null
            val link = text.lowercase()
            val web = WEB_LINK.matchEntire(link)
            val query = (web ?: APP_LINK.matchEntire(link) ?: return null).groupValues.last()
            val parameters = query.split('&').map { it.substringBefore('=') to it.substringAfter('=', "") }
            if (parameters.map { it.first }.sorted() !in listOf(listOf("c"), listOf("c", "s"))) return null
            val values = parameters.toMap()
            val server = values["s"]?.let { ESCAPES.entries.fold(it) { value, (char, escape) -> value.replace(escape.lowercase(), char) } }
                ?: web?.groupValues?.get(1)
            return PairingLink(
                code = values.getValue("c").takeIf(CODE::matches) ?: return null,
                server = server?.toServerAddress() ?: return null,
            )
        }

        /** The code in [text], which is a link or only the code itself. Null when it is anything else. */
        fun findCode(text: String): String? = parse(text)?.code ?: text.lowercase().takeIf(CODE::matches)

        /** What a device shows for its [code], which is only the code itself when phones can't open the address of the server. */
        fun textFor(
            code: String,
            serverUrl: String?,
        ): String {
            val server = serverUrl?.toServerAddress()
            return if (server == null || isOwnDevice(server)) code else PairingLink(code, server).toWebUrl()
        }

        private fun isOwnDevice(server: String): Boolean {
            val host = server
                .substringAfter(
                    "://",
                ).let { if (it.startsWith('[')) it.substringBefore(']') + "]" else it.substringBefore(':') }
            return host == "localhost" || host.endsWith(".localhost") || host.startsWith("127.") || host == "0.0.0.0" || host == "[::1]"
        }
    }
}

/** Always the same for the same address, or null when it contains anything else than a protocol, host and port. */
fun String.toServerAddress(): String? {
    val (protocol, host, port) = SERVER.matchEntire(lowercase())?.destructured ?: return null
    val defaultPort = if (protocol == "https") "443" else "80"
    return "$protocol://$host" + if (port.isEmpty() || port == defaultPort) "" else ":$port"
}
