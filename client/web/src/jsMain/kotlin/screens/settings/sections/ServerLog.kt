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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.models.api.ServerLogEntry
import anystream.presentation.statistics.toClock
import anystream.util.saveFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement
import org.w3c.files.Blob
import org.w3c.files.BlobPropertyBag
import kotlin.js.Date
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val POLL_INTERVAL = 5.seconds
private const val MAX_ENTRIES = 2_000
private const val PAGE_SIZE = 100

/** The newest messages of the server first. */
@Composable
internal fun ServerLog() {
    val client = LocalAnyStreamClient.current
    var onlyProblems by remember { mutableStateOf(true) }
    var entries by remember(onlyProblems) { mutableStateOf<List<ServerLogEntry>?>(null) }
    var shown by remember(onlyProblems) { mutableStateOf(PAGE_SIZE) }
    var hasFailed by remember { mutableStateOf(false) }

    LaunchedEffect(onlyProblems) {
        while (true) {
            try {
                val known = entries.orEmpty()
                val new = client.admin.getLogs(after = known.lastOrNull()?.id ?: 0, onlyProblems)
                if (new.isNotEmpty() || entries == null) entries = (known + new).takeLast(MAX_ENTRIES)
                hasFailed = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                hasFailed = true
            }
            delay(POLL_INTERVAL)
        }
    }

    SelectRow(
        label = "Messages",
        description = null,
        options = listOf(true to "Warnings and errors", false to "All"),
        selected = onlyProblems,
        isEnabled = true,
    ) { onlyProblems = it }
    if (hasFailed) FormMessage("Couldn't load the log.", isError = true)
    val loaded = entries ?: return
    if (loaded.isEmpty()) {
        P({ classes("as-setting-hint", "mt-3") }) { Text(if (onlyProblems) "No warnings or errors" else "No messages") }
        return
    }
    Ul({
        classes("list-unstyled", "mt-3", "mb-3", "small")
        attr("aria-label", "Server messages")
    }) {
        loaded.asReversed().take(shown).forEach { entry -> key(entry.id.toString()) { LogRow(entry) } }
    }
    Div({
        classes("d-flex", "flex-wrap")
        style { gap(10.px) }
    }) {
        if (loaded.size > shown) SettingsButton("Show older messages") { shown += PAGE_SIZE }
        SettingsButton("Download log") {
            saveFile(Blob(arrayOf(loaded.joinToString("\n") { it.toText() }), BlobPropertyBag("text/plain")), "anystream-log.txt")
        }
    }
}

@Composable
private fun LogRow(entry: ServerLogEntry) {
    val color = when (entry.level) {
        "ERROR" -> "text-danger"
        "WARN" -> "text-warning"
        else -> "text-secondary"
    }
    Li({
        classes("border-bottom", "py-2")
        style { property("overflow-wrap", "anywhere") }
    }) {
        Div({ classes(color) }) { Text("${entry.level} · ${entry.timestamp.toLocalText()} · ${entry.logger}") }
        Div({ style { property("white-space", "pre-wrap") } }) { Text(entry.message) }
        entry.stackTrace?.let { stackTrace ->
            TagElement<HTMLElement>("details", null) {
                TagElement<HTMLElement>("summary", null) { Text("Details") }
                Pre({
                    classes("mb-0")
                    // Reachable with the keyboard, as it can be wider than the page.
                    tabIndex(0)
                }) { Text(stackTrace) }
            }
        }
    }
}

private fun ServerLogEntry.toText(): String = listOfNotNull("$timestamp $level $logger - $message", stackTrace).joinToString("\n")

private fun Instant.toLocalText(): String {
    val date = Date(toEpochMilliseconds())
    return "${date.toLocaleDateString()}, ${toClock()}:${date.getSeconds().toString().padStart(2, '0')}"
}
