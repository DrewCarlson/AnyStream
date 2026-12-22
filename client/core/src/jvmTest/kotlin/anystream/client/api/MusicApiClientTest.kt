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
package anystream.client.api

import anystream.client.json
import anystream.models.MusicPreferences
import anystream.models.UserId
import anystream.models.UserPublic
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

class MusicApiClientTest :
    FunSpec({
        test("another user doesn't hear the preferences of the one before") {
            val preferences = MusicPreferences(crossfade = 4.seconds)
            val (core, _) = fakeCore { respondJson(json.encodeToString(preferences)) }
            core.sessionManager.writeUser(UserPublic(UserId("a"), "a", "A"))
            val music = MusicApiClient(core)
            music.getPreferences()
            music.preferences.value shouldBe preferences
            core.sessionManager.writeUser(UserPublic(UserId("b"), "b", "B"))
            withTimeout(5.seconds) { music.preferences.first { it == MusicPreferences() } }
        }
    })
