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

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.api.HouseholdApiClient
import anystream.client.api.SwitchProfileResult
import anystream.models.api.Profile
import anystream.presentation.profile.PinPrompt
import anystream.presentation.profile.failure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

/** The user changed their mind, so nothing is saved and there is nothing to tell. */
internal class NotConfirmed : Exception()

/** Asks for the PIN before something is changed that protects the user. */
class SettingsPinPrompt(
    val prompt: PinPrompt,
    val isChecking: Boolean,
)

/** What a setting is waiting for, one at a time. */
@Stable
internal class PinQuestion(
    private val household: HouseholdApiClient,
) {
    private var answer: CompletableDeferred<String?>? = null
    var shown: SettingsPinPrompt? by mutableStateOf(null)
        private set

    /** Returns once the right PIN was entered, and throws [NotConfirmed] when the user closes the question. */
    suspend fun ask(profile: Profile) {
        var error: String? = null
        try {
            while (true) {
                val next = CompletableDeferred<String?>()
                answer = next
                val prompt = PinPrompt(profile, error, onConfirm = { next.complete(it) }, onDismiss = { next.complete(null) })
                shown = SettingsPinPrompt(prompt, isChecking = false)
                val pin = next.await() ?: throw NotConfirmed()
                shown = SettingsPinPrompt(prompt.copy(error = null), isChecking = true)
                val result = try {
                    household.confirmPin(pin)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    SwitchProfileResult.Unreachable
                }
                error = result.failure(profile) ?: return
            }
        } finally {
            shown = null
        }
    }

    /** Has to be called when nobody can answer any more. */
    fun close() {
        answer?.complete(null)
    }
}
