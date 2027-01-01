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
package anystream.ui.playlist

import anystream.models.USERNAME_LENGTH_MAX
import anystream.models.api.PlaylistBody
import anystream.presentation.playlist.PlaylistPeopleModel
import anystream.ui.settings.pages.phone
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class PlaylistNameDialogTest :
    FunSpec({
        test("a username is as long as the server allows") {
            val invited = mutableListOf<String>()
            val model = PlaylistPeopleModel(people = emptyList(), canInvite = true, onInvite = { invited += it })
            phone { PlaylistPeople(model) }.use { screen ->
                screen.click("Share with another user")
                screen.enterText("a".repeat(USERNAME_LENGTH_MAX + 6))
                screen.click("Share")
            }
            invited shouldBe listOf("a".repeat(USERNAME_LENGTH_MAX))
        }

        test("a playlist can have a longer name") {
            val created = mutableListOf<String>()
            phone { PlaylistNameDialog("New playlist", "Create", { created += it }, {}) }.use { screen ->
                screen.enterText("a".repeat(PlaylistBody.MAX_NAME_LENGTH + 1))
                screen.click("Create")
            }
            created shouldBe listOf("a".repeat(PlaylistBody.MAX_NAME_LENGTH))
        }
    })
