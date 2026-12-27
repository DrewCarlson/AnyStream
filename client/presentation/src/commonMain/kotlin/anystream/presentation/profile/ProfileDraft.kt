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

import anystream.client.api.AddProfileResult
import anystream.client.api.HouseholdApiClient
import anystream.models.AvatarColor
import anystream.models.ContentAccess
import anystream.models.api.Profile
import anystream.models.api.ProfileBody

internal const val REMOVE_ACCOUNT_TEXT =
    "The account keeps its history and permissions. Devices of the household that are using it are signed out."

/** A profile as it is edited. */
data class ProfileDraft(
    val name: String = "",
    /** Null for the standard color. */
    val avatarColor: AvatarColor? = null,
    /** Only for managed profiles. */
    val limits: ContentAccess = ContentAccess.All,
) {
    constructor(profile: Profile) : this(
        name = profile.user.displayName,
        avatarColor = profile.user.avatarColor,
        limits = profile.limits ?: ContentAccess.All,
    )
}

/**
 * Adds a profile, or changes it.
 *
 * @param profile null for a new one.
 * @param ownPin for a new one, when the user has no PIN yet.
 * @return why it was refused, null when it was saved.
 */
suspend fun HouseholdApiClient.saveProfile(
    profile: Profile?,
    draft: ProfileDraft,
    ownPin: String? = null,
): String? {
    val name = draft.name.trim()
    if (profile == null) {
        val result = createProfile(ProfileBody(name, draft.avatarColor, draft.limits, ownPin))
        return (result as? AddProfileResult.Refused)?.error?.message
    }
    val limits = draft.limits.takeIf { it != profile.limits && profile.user.isManaged }
    updateProfile(profile.user.id, ProfileBody(name, draft.avatarColor, limits))
    return null
}
