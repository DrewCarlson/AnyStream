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
package anystream.ui.together

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import anystream.client.together.GROUP_START_FAILED
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.GroupMember
import anystream.models.api.OnlineUser
import anystream.models.api.WatchGroup
import anystream.models.api.WatchGroupId
import anystream.ui.ScreenFixture
import anystream.ui.components.BottomSheet
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds

private val group = WatchGroup(
    id = WatchGroupId("group"),
    metadataId = MetadataId("movie"),
    mediaLinkId = MediaLinkId("file"),
    title = "Movie",
    revision = 1,
    position = ZERO,
    time = 0,
    isPlaying = true,
    isMoving = false,
    members = listOf(GroupMember("Anna", isYou = true)),
)
private val users = listOf("Ben", "Carla", "Dana", "Emil", "Finn").map { OnlineUser(UserId(it), it) }

/** Also the second line of a row. */
private val ScreenFixture.texts: List<String>
    get() = nodes.flatMap { node ->
        node.config
            .getOrNull(SemanticsProperties.Text)
            .orEmpty()
            .map { it.text }
    }

class TogetherSheetTest :
    FunSpec({
        test("a new group goes on to the invitation with a remote control") {
            var current by mutableStateOf<WatchGroup?>(null)
            var starts = 0
            val invited = mutableListOf<String>()
            ScreenFixture {
                BottomSheet(onDismiss = {}) {
                    when (val shown = current) {
                        null -> StartGroup(MutableSharedFlow()) { true.also { starts++ } }
                        else -> CurrentGroup(shown, users, url = null, onInvite = { invited += it.value }, onLeave = {})
                    }
                }
            }.use { screen ->
                screen.focused shouldBe "Start a group"
                screen.press(Key.DirectionCenter, times = 2)
                starts shouldBe 1
                screen.texts shouldContain "Starting…"
                current = group
                screen.advance(500.milliseconds)
                // Pressing once more must not leave it.
                screen.focusedNode?.id shouldBe screen.fields.single().id
                screen.names shouldContain "Invite Emil"
                screen.names shouldNotContain "Invite Finn"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Invite Ben"
                screen.press(Key.DirectionCenter)
                invited shouldBe listOf("Ben")
                screen.texts shouldContain "Invited"

                screen.press(Key.DirectionUp)
                screen.press(Key.DirectionCenter)
                screen.enterText("fin")
                screen.names.filter { it.startsWith("Invite ") && it != "Invite by name" } shouldBe listOf("Invite Finn")
                screen.enterText("Zoe")
                screen.names shouldContain "No one online with this name can watch this."
            }
        }

        test("it is told why there is no group") {
            val notices = MutableSharedFlow<String>(extraBufferCapacity = 1)
            var isConnected = true
            ScreenFixture(isTelevision = false, hasTabs = false) {
                BottomSheet(onDismiss = {}) { StartGroup(notices) { isConnected } }
            }.use { screen ->
                screen.click("Start a group")
                notices.tryEmit("This title isn't available")
                screen.advance(500.milliseconds)
                screen.texts shouldContain "This title isn't available"
                isConnected = false
                screen.click("Start a group")
                screen.texts shouldContain GROUP_START_FAILED
            }
        }
    })
