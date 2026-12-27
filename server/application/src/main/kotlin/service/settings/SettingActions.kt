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
package anystream.service.settings

import anystream.di.ServerScope
import anystream.models.api.SettingActionResult
import anystream.service.scrobble.LastFm
import anystream.service.scrobble.Trakt
import anystream.service.subtitles.OpenSubtitles
import anystream.settings.ServerSettings
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** What the buttons of the settings do. */
@SingleIn(ServerScope::class)
@Inject
class SettingActions(
    private val openSubtitles: OpenSubtitles,
    private val lastFm: LastFm,
    private val trakt: Trakt,
) {
    /** @param values those of all fields next to the button, which don't have to be saved. */
    internal suspend fun run(
        action: String,
        values: Map<String, String>,
    ): SettingActionResult =
        when (action) {
            TEST_OPENSUBTITLES -> {
                val key = values.getValue(ServerSettings.OpenSubtitlesKey.key)
                val user = values.getValue(ServerSettings.OpenSubtitlesUser.key)
                val password = values.getValue(ServerSettings.OpenSubtitlesPassword.key)
                when {
                    key.isEmpty() -> failure("Enter an API key first.")
                    user.isEmpty() != password.isEmpty() -> failure("Enter both the username and the password, or neither.")
                    else -> resultOf(openSubtitles.findProblem(key, user, password), "The connection works.")
                }
            }

            TEST_LASTFM -> {
                val key = values.getValue(ServerSettings.LastFmKey.key)
                val secret = values.getValue(ServerSettings.LastFmSecret.key)
                if (key.isEmpty() || secret.isEmpty()) {
                    failure("Enter the API key and the shared secret first.")
                } else {
                    resultOf(lastFm.findProblem(key, secret), "The connection works.")
                }
            }

            TEST_TRAKT -> {
                val id = values.getValue(ServerSettings.TraktId.key)
                if (id.isEmpty()) {
                    failure("Enter the client ID first.")
                } else {
                    // Trakt has no request for it without an account.
                    resultOf(trakt.findProblem(id), "The client ID works. The secret is checked when somebody connects their account.")
                }
            }

            else -> {
                failure("The server can't do this.")
            }
        }

    private fun failure(text: String) = SettingActionResult(isSuccessful = false, text)

    private fun resultOf(
        problem: String?,
        success: String,
    ) = SettingActionResult(problem == null, problem ?: success)
}
