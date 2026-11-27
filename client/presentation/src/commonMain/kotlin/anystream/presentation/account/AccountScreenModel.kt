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
package anystream.presentation.account

import anystream.models.PASSWORD_LENGTH_MAX
import anystream.models.PASSWORD_LENGTH_MIN
import anystream.models.UpdateUserError
import anystream.models.api.UserDevice
import anystream.presentation.core.ScreenModel
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

data class AccountScreenModel(
    /** The current one is first, null until they are loaded. */
    val devices: List<UserDevice>? = null,
    val hasFailedToLoad: Boolean = false,
    val hasFailedToSignOut: Boolean = false,
    /** Managed profiles never have one. */
    val hasPassword: Boolean = true,
    val isChangingPassword: Boolean = false,
    /** Another object for each attempt. */
    val passwordResult: PasswordResult? = null,
    val onRetry: () -> Unit = {},
    val onSignOutDevice: (UserDevice) -> Unit = {},
    val onSignOutOthers: () -> Unit = {},
    val onChangePassword: (currentPassword: String, newPassword: String) -> Unit = { _, _ -> },
) : ScreenModel

class PasswordResult(
    val message: String,
    val isChanged: Boolean = false,
)

internal val UpdateUserError.PasswordError.message: String
    get() = when (this) {
        UpdateUserError.PasswordError.INCORRECT -> "The current password is wrong."
        UpdateUserError.PasswordError.TOO_SHORT -> "The new password must be at least $PASSWORD_LENGTH_MIN characters."
        UpdateUserError.PasswordError.TOO_LONG -> "The new password must be $PASSWORD_LENGTH_MAX or fewer characters."
        UpdateUserError.PasswordError.NO_PASSWORD -> "Your account has no password here, you sign in with another service."
    }

internal fun tooManyAttemptsMessage(
    wait: Duration,
    secrets: String = "passwords",
): String =
    "Too many wrong $secrets. Try again " +
        if (wait <= 1.minutes) "in a minute." else "in ${(wait + 59.seconds).inWholeMinutes} minutes."

val UserDevice.title: String
    get() = name ?: client ?: "Unknown device"

/** Who uses it and with which app, and when it was used, like "Lea · Android · 3 hours ago". */
fun UserDevice.details(now: Instant): String {
    val lastSeenAt = lastSeenAt
    val age = now - (lastSeenAt ?: signedInAt)
    val time = when {
        isCurrent -> "This device"

        // The server only remembers the time every few minutes.
        age < 10.minutes -> "Just now"

        age < 1.hours -> "${age.inWholeMinutes} minutes ago"

        age < 1.days -> ago(age.inWholeHours, "hour")

        else -> ago(age.inWholeDays, "day")
    }
    val used = if (isCurrent || lastSeenAt != null) time else "Signed in ${time.replaceFirstChar(Char::lowercase)}"
    return listOfNotNull(profileName, client.takeIf { name != null }, used).joinToString(" · ")
}

private fun ago(
    count: Long,
    unit: String,
) = "$count $unit${if (count == 1L) "" else "s"} ago"
