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
package anystream.client.api

import io.ktor.util.generateNonceBlocking
import io.ktor.util.sha256
import kotlin.io.encoding.Base64

private const val CODE_VERIFIER_LENGTH = 64

/** A secret as in RFC 7636. Another app can catch the address that ends a login, but it doesn't know the secret. */
fun createCodeVerifier(): String = generateNonceBlocking(CODE_VERIFIER_LENGTH)

fun codeChallengeOf(codeVerifier: String): String =
    Base64.UrlSafe
        .withPadding(Base64.PaddingOption.ABSENT)
        .encode(sha256(codeVerifier.encodeToByteArray()))
