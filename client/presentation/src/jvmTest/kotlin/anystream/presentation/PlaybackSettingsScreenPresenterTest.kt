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
package anystream.presentation

import anystream.client.json
import anystream.models.SubtitleMode
import anystream.models.TrackPreferences
import anystream.presentation.settings.PlaybackSettingsScreenModel
import anystream.presentation.settings.PlaybackSettingsScreenPresenter
import anystream.presentation.settings.PlaybackSettingsScreenProps
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CompletableDeferred

private const val PATH = "/api/track-preferences"
private val stored = TrackPreferences(audioLanguages = listOf("deu"))
private val changed = stored.copy(subtitleMode = SubtitleMode.ALWAYS)

class PlaybackSettingsScreenPresenterTest :
    FunSpec({
        test("preferences load after a retry") {
            val server = FakeServer()
            val presenter = PlaybackSettingsScreenPresenter(server.client())
            present({ presenter.model(PlaybackSettingsScreenProps) }) { models ->
                val failed = models.awaitModel<PlaybackSettingsScreenModel.LoadingFailed>()
                server.bodies[PATH] = { json.encodeToString(stored) }
                failed.onRetry()
                models.awaitModel<PlaybackSettingsScreenModel.Loaded>().preferences shouldBe stored
            }
        }

        test("a change is shown once it is saved and only one is saved at a time") {
            val server = FakeServer()
            server.bodies[PATH] = { json.encodeToString(stored) }
            val presenter = PlaybackSettingsScreenPresenter(server.client())
            present({ presenter.model(PlaybackSettingsScreenProps) }) { models ->
                val loaded = models.awaitModel<PlaybackSettingsScreenModel.Loaded>()
                val answer = CompletableDeferred<String>()
                server.bodies[PATH] = { answer.await() }
                loaded.onPreferencesChanged(changed)
                val saving = models.awaitModel<PlaybackSettingsScreenModel.Loaded> { it.isSaving }
                saving.preferences shouldBe stored
                saving.onPreferencesChanged(TrackPreferences())

                answer.complete(json.encodeToString(changed))
                models.awaitModel<PlaybackSettingsScreenModel.Loaded> { !it.isSaving }.preferences shouldBe changed
            }
            server.requests
                .filter { it.method == HttpMethod.Put }
                .map { json.decodeFromString<TrackPreferences>((it.body as TextContent).text) } shouldBe listOf(changed)
        }

        test("a choice that can't be saved leaves the previous one until the next attempt") {
            val server = FakeServer()
            server.bodies[PATH] = { json.encodeToString(stored) }
            val presenter = PlaybackSettingsScreenPresenter(server.client())
            present({ presenter.model(PlaybackSettingsScreenProps) }) { models ->
                val loaded = models.awaitModel<PlaybackSettingsScreenModel.Loaded>()
                server.bodies.remove(PATH)
                loaded.onPreferencesChanged(changed)
                val failed = models.awaitModel<PlaybackSettingsScreenModel.Loaded> { it.hasFailedToSave && !it.isSaving }
                failed.preferences shouldBe stored

                server.bodies[PATH] = { json.encodeToString(changed) }
                failed.onPreferencesChanged(changed)
                models
                    .awaitModel<PlaybackSettingsScreenModel.Loaded> { it.preferences == changed && !it.isSaving }
                    .hasFailedToSave shouldBe false
            }
        }
    })
