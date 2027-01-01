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
package anystream.service.logs

import anystream.acquisition.KnownSecrets
import anystream.config.AnyStreamConfig
import anystream.di.ServerScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.encodeURLParameter

private const val HIDDEN = "***"

/** Shorter ones would also hide common words. */
private const val MIN_SECRET_LENGTH = 4

/** Sessions, invites, pairing codes and the addresses of streams, while ids are shorter. */
private val TOKEN = Regex("(?<![0-9a-zA-Z])[0-9a-fA-F]{48,}(?![0-9a-zA-Z])")
private val COOKIE = Regex("(cookie[\"']?\\s*[:=])[^\\n]+", RegexOption.IGNORE_CASE)

/** A quoted value can contain escaped quotes. When the text was cut before its end, the rest of the line belongs to it. */
private val NAMED_SECRET = Regex(
    "((?:password|passwd|secret|token|api[_-]?key|authorization|as-user-session)[\"']?\\s*[:=]\\s*)" +
        "(?:\"(?:[^\"\\\\]|\\\\.)*+\"|'(?:[^'\\\\]|\\\\.)*+'|[\"'][^\\n]*|" +
        "(?:bearer |basic |digest )?[^\\s\"'&,;)}\\]]+)",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)
private val LOGIN_PARAMETER = Regex("([?&](?:code|state)=)[^&\\s\"']+", RegexOption.IGNORE_CASE)
private val ADDRESS_LOGIN = Regex("(://)[^/\\s@]+@")

/** Removes what somebody could sign in with, as people send their logs to others. */
@SingleIn(ServerScope::class)
@Inject
class LogRedactor(
    config: AnyStreamConfig,
) : KnownSecrets {
    /** The longest first, as one can be a part of another. */
    @Volatile
    private var secrets = emptyList<String>()

    init {
        listOfNotNull(config.qbittorrent?.password, config.oidc.provider?.clientSecret).forEach(::hide)
    }

    /** Also where it's part of an address. */
    @Synchronized
    override fun hide(secret: String) {
        if (secret.length < MIN_SECRET_LENGTH) return
        secrets = (secrets + secret + secret.encodeURLParameter()).distinct().sortedByDescending(String::length)
    }

    fun redact(text: String): String =
        secrets
            .fold(text) { result, secret -> result.replace(secret, HIDDEN) }
            .replace(COOKIE, "$1 $HIDDEN")
            .replace(NAMED_SECRET, "$1$HIDDEN")
            .replace(LOGIN_PARAMETER, "$1$HIDDEN")
            .replace(ADDRESS_LOGIN, "$1$HIDDEN@")
            .replace(TOKEN, HIDDEN)
}
