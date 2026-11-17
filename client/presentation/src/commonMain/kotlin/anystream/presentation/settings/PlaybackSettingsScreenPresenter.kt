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
package anystream.presentation.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.TrackPreferences
import anystream.presentation.core.Presenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data object PlaybackSettingsScreenProps

@SingleIn(AppScope::class)
@Inject
class PlaybackSettingsScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<PlaybackSettingsScreenProps, PlaybackSettingsScreenModel> {
    @Composable
    override fun model(props: PlaybackSettingsScreenProps): PlaybackSettingsScreenModel {
        var retryTick by remember { mutableIntStateOf(0) }
        return key(retryTick) { producePreferences(onRetry = { retryTick += 1 }) }
    }

    @Composable
    private fun producePreferences(onRetry: () -> Unit): PlaybackSettingsScreenModel {
        val scope = rememberCoroutineScope()
        var saved by remember { mutableStateOf<TrackPreferences?>(null) }
        var hasFailedToLoad by remember { mutableStateOf(false) }
        var isSaving by remember { mutableStateOf(false) }
        var hasFailedToSave by remember { mutableStateOf(false) }

        LaunchedEffect(Unit) {
            try {
                saved = client.user.getTrackPreferences()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                hasFailedToLoad = true
            }
        }

        val preferences = saved
            ?: return if (hasFailedToLoad) PlaybackSettingsScreenModel.LoadingFailed(onRetry) else PlaybackSettingsScreenModel.Loading
        return PlaybackSettingsScreenModel.Loaded(
            preferences = preferences,
            isSaving = isSaving,
            hasFailedToSave = hasFailedToSave,
            onPreferencesChanged = { changed ->
                if (!isSaving && changed != saved) {
                    isSaving = true
                    hasFailedToSave = false
                    scope.launch {
                        try {
                            // Leaving the screen right after a choice must not discard it.
                            saved = withContext(NonCancellable) { client.user.updateTrackPreferences(changed) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            hasFailedToSave = true
                        } finally {
                            isSaving = false
                        }
                    }
                }
            },
        )
    }
}
