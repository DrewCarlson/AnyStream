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
package anystream.components.settings

import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.LibraryId
import anystream.models.api.RenameChange
import anystream.models.api.RenameItem
import anystream.models.api.RenameKind
import anystream.models.api.RenameMode
import anystream.models.api.RenamePage
import anystream.models.api.RenameResponse
import anystream.models.api.RenameReview
import anystream.models.api.RenameScope
import anystream.models.api.RenameTab
import anystream.presentation.rename.rememberRenameBrowser
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import kotlin.test.Test
import kotlin.test.assertTrue

class RenameDialogTest {
    @Test
    fun reviewRequiresSelectionAndDoesNotApplyChanges() =
        runTest {
            val server = FakeServer()
            val root = document.createElement("div").also { document.body!!.appendChild(it) }
            val base = "/api/library/renames"
            val item = RenameItem("file", "/movies", "Alen.mkv", "Alien", "Alien.mkv", RenameKind.VIDEO, RenameTab.READY)
            val counts = mapOf(RenameTab.READY to 1)
            val page = RenamePage("plan", 0, RenameMode.TITLES, emptyList(), listOf(item), counts, 1, emptySet(), 0, 1, 0)
            val selected = page.copy(revision = 1, selected = setOf(item.key), selectedCount = 1, selectedFiles = 1)
            val review = RenameReview("review", listOf(RenameChange(item.root, item.path, item.proposed, false)), 1, 0)
            server.results["$base/plans"] = json.encodeToString(RenameResponse(page = page))
            server.results["$base/page"] = json.encodeToString(RenameResponse(page = selected))
            server.results["$base/review"] = json.encodeToString(RenameResponse(review = review))
            val composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) {
                    RenameDialog(rememberRenameBrowser(server.client, RenameScope(LibraryId("movies"))) {})
                }
            }
            try {
                fun button(label: String) = root.all("button").firstOrNull { it.textContent == label }
                waitUntil { button("Select page") != null }
                assertTrue(button("Review changes") == null)
                button("Select page")!!.click()
                waitUntil { button("Review changes") != null }
                button("Review changes")!!.click()
                waitUntil { button("Rename") != null }
                assertTrue(root.textContent.orEmpty().contains(item.proposed))
                assertTrue(server.requests.none { it.contains("$base/apply") })
            } finally {
                composition.dispose()
                root.remove()
            }
        }
}
