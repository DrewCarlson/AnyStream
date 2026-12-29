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
package anystream.screens.settings.overview

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.models.Permission
import anystream.models.api.ActivitySnapshot
import anystream.presentation.server.ActivityCardModel
import anystream.presentation.server.AttentionItem
import anystream.presentation.server.OverviewModel
import anystream.presentation.server.OverviewRow
import anystream.routing.OverviewPage
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.renderComposable
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val REFUSED = "You can't change these settings"
private const val MISSING = "Page not found"

class OverviewPagesTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val router = FakeRouter()
    private var composition: Composition? = null
    private val text get() = root.textContent.orEmpty()

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun show(content: @Composable () -> Unit) {
        composition?.dispose()
        composition = renderComposable(root) { FakeApp(server.client, router) { content() } }
    }

    @Test
    fun whatNeedsAttentionIsSaidOnceAtTheTop() =
        runTest {
            show {
                OverviewContent(
                    OverviewModel(
                        activity = ActivityCardModel(ActivitySnapshot(1), showsAttention = false, needsAttention = true),
                        pages = listOf(OverviewRow(OverviewPage.FILES, badge = 14), OverviewRow(OverviewPage.STORAGE, text = "2 TB free")),
                        attention = listOf(AttentionItem(OverviewPage.FILES, 14, "14 files need attention")),
                    ),
                )
            }
            assertEquals(listOf("Server overview"), root.all("h1").map { it.textContent })
            val attention = root.all("[aria-label='Needs attention'] a").single()
            assertEquals("14 files need attention", attention.textContent)
            assertEquals("/settings/overview/files", attention.getAttribute("href"))
            assertEquals(1, Regex("need attention").findAll(text).count())
            assertContains(text, "Nothing is running")
            assertFalse("Up to date" in text)

            val rows = root.all(".as-overview-pages a")
            assertEquals(listOf("/settings/overview/files", "/settings/overview/storage"), rows.map { it.getAttribute("href") })
            assertEquals("Files, needs attention: 14", rows.first().getAttribute("aria-label"))
            assertContains(rows.last().textContent.orEmpty(), "2 TB free")
        }

    @Test
    fun thePlaceOfAStateIsKeptWhileItLoads() =
        runTest {
            fun hints(row: OverviewRow): Int {
                show { OverviewContent(OverviewModel(pages = listOf(row))) }
                return root.all(".as-overview-pages .as-setting-hint").size
            }
            assertEquals(1, hints(OverviewRow(OverviewPage.STORAGE, isLoading = true)))
            assertEquals(1, hints(OverviewRow(OverviewPage.STORAGE, text = "2 TB free")))
            assertEquals(0, hints(OverviewRow(OverviewPage.FILES)))
        }

    @Test
    fun aServerWithoutProblemsHasNoCardForThem() =
        runTest {
            show { OverviewContent(OverviewModel(activity = ActivityCardModel(ActivitySnapshot(1), showsAttention = false))) }
            assertTrue(root.all("[aria-label='Needs attention']").isEmpty())
            assertContains(text, "Up to date")
        }

    @Test
    fun pagesAreOnlyShownToThoseWhoMaySeeThem() =
        runTest {
            server.session.writePermissions(setOf(Permission.ManageCollection))
            show { OverviewPages(listOf("health")) }
            waitUntil { REFUSED in text }
            assertContains(text, REFUSED)

            listOf(listOf("nothing"), listOf("storage", "1"), listOf("playing"), listOf("files", "folders", "1", "2")).forEach { parts ->
                show { OverviewPages(parts) }
                waitUntil { MISSING in text }
                assertContains(text, MISSING, message = parts.toString())
            }

            show { OverviewPages(listOf("storage")) }
            waitUntil { root.all("h1").isNotEmpty() }
            assertEquals(listOf("Storage"), root.all("h1").map { it.textContent })
            assertEquals("/settings/overview", root.all(".as-back-link").single().getAttribute("href"))
        }
}
