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
package anystream.presentation.music

import anystream.client.json
import anystream.models.LoudnessMode
import anystream.models.Lyrics
import anystream.models.LyricsLine
import anystream.models.MediaLinkId
import anystream.models.MusicPreferences
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlin.time.Duration.Companion.seconds

private const val PREFERENCES = "/api/music/preferences"

class MusicSettingsTest :
    FunSpec({
        test("a choice is saved on the server and used by the players") {
            val server = FakeServer()
            server.bodies[PREFERENCES] = { json.encodeToString(MusicPreferences()) }
            val music = server.client().music
            present({ rememberMusicSettings(music) ?: Unit }) { models ->
                val settings = models.awaitModel<MusicSettings> { !it.isSaving }
                settings.preferences shouldBe MusicPreferences()
                val changed = MusicPreferences(LoudnessMode.ALBUM, crossfade = 4.seconds)
                server.bodies[PREFERENCES] = { json.encodeToString(changed) }
                settings.onPreferencesChanged(changed)
                models.awaitModel<MusicSettings> { it.preferences == changed && !it.isSaving }.hasFailedToSave shouldBe false
                music.preferences.value shouldBe changed
                server.requests.mapNotNull { request -> request.method.takeIf { request.url.encodedPath == PREFERENCES } } shouldBe
                    listOf(HttpMethod.Get, HttpMethod.Put)
            }
        }

        test("a choice that can't be saved isn't shown") {
            val server = FakeServer()
            server.bodies[PREFERENCES] = { json.encodeToString(MusicPreferences()) }
            val music = server.client().music
            present({ rememberMusicSettings(music) ?: Unit }) { models ->
                val settings = models.awaitModel<MusicSettings>()
                server.statuses[PREFERENCES] = HttpStatusCode.InternalServerError
                settings.onPreferencesChanged(MusicPreferences(LoudnessMode.OFF))
                models.awaitModel<MusicSettings> { it.hasFailedToSave }.preferences shouldBe MusicPreferences()
                music.preferences.value shouldBe MusicPreferences()
            }
        }

        test("lyrics are loaded from this device or the server, or tell why there are none") {
            val server = FakeServer()
            val lyrics = Lyrics(listOf(LyricsLine("One", 1.seconds)))
            server.bodies["/api/music/tracks/known/lyrics"] = { json.encodeToString(lyrics) }
            server.bodies["/api/music/tracks/silent/lyrics"] = { json.encodeToString(Lyrics()) }
            val music = server.client().music
            present({ rememberLyrics(music, MediaLinkId("known")) { null } }) { models ->
                val state = models.awaitModel<LyricsState.Loaded>()
                state.lyrics shouldBe lyrics
                state.message shouldBe null
            }
            present({ rememberLyrics(music, MediaLinkId("silent")) { null } }) { models ->
                models.awaitModel<LyricsState.Loaded>().message shouldBe "This track has no lyrics."
            }
            present({ rememberLyrics(music, MediaLinkId("broken")) { null } }) { models -> models.awaitModel<LyricsState.Failed>() }
            present({ rememberLyrics(music, MediaLinkId("broken")) { lyrics } }) { models ->
                models.awaitModel<LyricsState.Loaded>().lyrics shouldBe lyrics
            }
        }
    })
