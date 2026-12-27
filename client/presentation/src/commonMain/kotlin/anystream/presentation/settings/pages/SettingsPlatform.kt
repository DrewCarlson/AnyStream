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
package anystream.presentation.settings.pages

import anystream.client.LeaveAction
import anystream.client.RefreshRateMode

/** What this client has, as the shared code can't find it out. Each platform provides its own. */
data class SettingsPlatform(
    val isBrowser: Boolean = false,
    val isTelevision: Boolean = false,
    /** Whether the device can be on a metered network. */
    val hasMobileData: Boolean = false,
    /** Empty where there is no choice. */
    val leaveActions: List<LeaveAction> = emptyList(),
    /** Empty where the display can't be switched. */
    val refreshRateModes: List<RefreshRateMode> = emptyList(),
    /** Whether the system has settings for captions that the app can follow. */
    val hasSystemCaptions: Boolean = false,
    /** Whether Google Cast has to be turned on first. */
    val asksForGoogleCast: Boolean = false,
)
