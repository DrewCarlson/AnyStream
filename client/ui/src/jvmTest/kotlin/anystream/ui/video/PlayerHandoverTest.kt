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
package anystream.ui.video

import anystream.models.MediaLinkId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes

class PlayerHandoverTest :
    FunSpec({
        val player = StubPlayerHandle(position = 12.minutes)
        val handover = PlayerHandover()

        test("another player continues once at the same place") {
            player.pause()
            handover.leave(player)
            handover.take(PLAYED_LINK).shouldNotBeNull().run {
                position shouldBe 12.minutes
                isPlaying shouldBe false
            }
            handover.take(PLAYED_LINK).shouldBeNull()
        }

        test("something else starts as usual") {
            handover.leave(player)
            handover.take(MediaLinkId("other")).shouldBeNull()
        }

        test("the position of a player that has ended or never started isn't used") {
            player.stateFlow.value = PlayerHandle.State.ENDED
            handover.leave(player)
            handover.take(PLAYED_LINK).shouldBeNull()
            player.stateFlow.value = PlayerHandle.State.BUFFERING
            player.durationFlow.value = ZERO
            handover.leave(player)
            handover.take(PLAYED_LINK).shouldBeNull()
        }
    })
