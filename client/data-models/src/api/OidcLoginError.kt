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
package anystream.models.api

import anystream.models.USERNAME_LENGTH_MAX
import anystream.models.USERNAME_LENGTH_MIN

/** Why signing in with an identity provider failed. */
enum class OidcLoginError(
    /** What the server adds to the address where the login ends, null when only the app can know the error. */
    val code: String?,
    val message: String,
) {
    /** Also when the provider refused the user, as it says the same for both. */
    CANCELLED("cancelled", "Sign-in was canceled."),

    /** It can't be reached, or isn't set up correctly. */
    PROVIDER_UNAVAILABLE(
        "provider_unavailable",
        "Your identity provider isn't available. Try again later or contact your server administrator.",
    ),
    EXPIRED("expired", "Your sign-in expired. Try again."),
    ACCOUNT_DISABLED("account_disabled", "Your account is disabled. Contact your server administrator."),
    NOT_ALLOWED("not_allowed", "Your account can't use this server. Ask your server administrator for access."),
    USERNAME_TAKEN(
        "username_taken",
        "This server already has another account with your username. Contact your server administrator.",
    ),
    USERNAME_INVALID(
        "username_invalid",
        "Your username must be $USERNAME_LENGTH_MIN to $USERNAME_LENGTH_MAX characters long. Contact your server administrator.",
    ),
    ADMINISTRATOR_REQUIRED("administrator_required", "An administrator needs to sign in to this server first."),
    SERVER_UNREACHABLE(null, "Couldn't reach the server. Check your connection and try again."),
    NO_BROWSER(null, "Couldn't open a browser to sign in."),
    FAILED("failed", "Couldn't sign you in. Try again."),
    ;

    companion object {
        /** Newer servers can send codes that this version doesn't know. */
        fun fromCode(code: String): OidcLoginError = entries.firstOrNull { it.code == code } ?: FAILED
    }
}
