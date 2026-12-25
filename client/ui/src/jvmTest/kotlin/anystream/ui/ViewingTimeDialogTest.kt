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
package anystream.ui

import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.Profile
import anystream.models.api.ViewingDay
import anystream.models.api.ViewingLimits
import anystream.models.api.ViewingTime
import anystream.presentation.profile.ProfilesScreenModel
import anystream.presentation.profile.ViewingTimeModel
import anystream.ui.profile.ProfilesScreen
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe

class ViewingTimeDialogTest :
    FunSpec({
        test("the time of today can be extended") {
            val owner = Profile(UserPublic(UserId("owner"), "owner", "Owner"), hasPin = true)
            val lea = Profile(UserPublic(UserId("lea"), "lea", "Lea", isManaged = true), hasPin = false)
            val added = mutableListOf<Int>()
            val limits = ViewingLimits(List(7) { ViewingDay(maxMinutes = 60) }, "Europe/Berlin")
            val model = ProfilesScreenModel.Loaded(
                profiles = listOf(owner, lea),
                currentUserId = owner.user.id,
                viewingTime = ViewingTimeModel(
                    name = "Lea",
                    viewingTime = ViewingTime(limits, "Europe/Berlin", watchedMinutes = 60, minutesLeft = 0),
                    days = limits.days,
                    timeZone = "Europe/Berlin",
                    onExtend = { added += it },
                ),
                onShowViewingTime = {},
            )
            ScreenFixture { ProfilesScreen(model, {}) }.use { screen ->
                screen.names shouldContain "Viewing time for Lea"
                screen.names shouldContain "1 h watched today, can't watch right now"
                screen.click("+30 min")
                added shouldBe listOf(30)
            }
        }
    })
