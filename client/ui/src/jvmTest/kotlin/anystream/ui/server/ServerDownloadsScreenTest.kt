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
package anystream.ui.server

import anystream.presentation.downloads.ServerDownloadItem
import anystream.presentation.downloads.ServerDownloadsScreenModel
import anystream.presentation.server.DownloadControl
import anystream.presentation.server.ServerDownloadGroup
import anystream.ui.ScreenFixture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe

class ServerDownloadsScreenTest :
    FunSpec({
        test("downloads are paused in their menu, and removing asks first") {
            val calls = mutableListOf<String>()
            val download = ServerDownloadItem(
                id = "a",
                name = "Dune",
                group = ServerDownloadGroup.ACTIVE,
                detail = "0.9 of 1.4 GB",
                progress = .6f,
                control = DownloadControl.PAUSE,
                onControl = { calls += "pause" },
                onRemove = { calls += "remove" },
            )
            ScreenFixture(hasTabs = false) { ServerDownloadsScreen(ServerDownloadsScreenModel(listOf(download)), {}) }.use { screen ->
                screen.focused shouldBe "Dune"
                screen.names shouldContain "Downloading"
                screen.names shouldNotContain "Settings"
                screen.click("More options for Dune")
                screen.click("Pause")
                screen.click("More options for Dune")
                screen.click("Remove")
                calls shouldBe listOf("pause")
                screen.names shouldContain "Remove Dune?"
                screen.click("Remove")
                calls shouldBe listOf("pause", "remove")
            }
        }

        test("what was added elsewhere is closed at the end, and can be changed there") {
            val calls = mutableListOf<String>()
            val own = ServerDownloadItem("a", "Dune", ServerDownloadGroup.ACTIVE, "0.9 of 1.4 GB")
            val other = ServerDownloadItem(
                id = "b",
                name = "Backup",
                group = ServerDownloadGroup.ACTIVE,
                detail = "1 of 2 GB",
                control = DownloadControl.PAUSE,
                onControl = { calls += "pause" },
            )
            val model = ServerDownloadsScreenModel(listOf(own), listOf(other))
            ScreenFixture(hasTabs = false) { ServerDownloadsScreen(model, {}) }.use { screen ->
                screen.names shouldNotContain "Backup"
                screen.click("Other downloads (1)")
                screen.names shouldContain "Backup"
                screen.click("More options for Backup")
                screen.click("Pause")
                calls shouldBe listOf("pause")
            }
            // Nothing else is on the page that a remote could go to.
            val foreign = ServerDownloadsScreenModel(emptyList(), listOf(other))
            ScreenFixture(hasTabs = false) { ServerDownloadsScreen(foreign, {}) }.use { screen ->
                screen.names shouldContain "Nothing is downloading"
                screen.focused shouldBe "Other downloads (1)"
            }
        }

        test("a program that doesn't work isn't shown as an empty list") {
            val model = ServerDownloadsScreenModel(emptyList(), problems = listOf("Couldn't connect to qBittorrent"))
            var opened = 0
            ScreenFixture(hasTabs = false) { ServerDownloadsScreen(model.copy(onSettingsClicked = { opened += 1 }), {}) }.use { screen ->
                screen.names shouldContain "Couldn't connect to qBittorrent"
                screen.names shouldNotContain "Nothing is downloading"
                screen.click("Download settings")
                opened shouldBe 1
            }
            ScreenFixture(hasTabs = false) { ServerDownloadsScreen(ServerDownloadsScreenModel(emptyList()), {}) }.use {
                it.names shouldContain "Nothing is downloading"
            }
        }
    })
