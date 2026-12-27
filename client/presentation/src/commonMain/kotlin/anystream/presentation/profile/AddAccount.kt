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
package anystream.presentation.profile

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import anystream.models.api.CreateSessionResponse
import anystream.models.api.HouseholdError
import anystream.models.api.MANAGED_PROFILES_MAX
import anystream.presentation.auth.login.message

val HouseholdError.message: String
    get() = when (reason) {
        HouseholdError.Reason.OWNER_PIN_REQUIRED -> "Set a PIN for yourself first."
        HouseholdError.Reason.PIN_REQUIRED -> "This account needs a PIN."
        HouseholdError.Reason.LOGIN_REFUSED -> (login ?: CreateSessionResponse.Error()).message
        HouseholdError.Reason.TOO_MANY_PROFILES -> "You can only have $MANAGED_PROFILES_MAX profiles. Delete one first."
        HouseholdError.Reason.IN_HOUSEHOLD -> "This account is already in a household."
        HouseholdError.Reason.HAS_PROFILES -> "This account has its own profiles. Delete them first."
        HouseholdError.Reason.NOT_ALLOWED -> "You can't add profiles here."
    }
