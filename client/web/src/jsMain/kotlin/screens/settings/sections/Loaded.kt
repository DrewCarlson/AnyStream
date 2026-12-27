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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.components.ErrorBar
import anystream.components.TextSkeleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Text
import kotlin.time.Duration

/** Something from the server that can be loaded again, and stays when that fails. */
internal class Loaded<T>(
    private val load: suspend () -> T,
) {
    var value by mutableStateOf<T?>(null)
        private set
    var hasFailed by mutableStateOf(false)
        private set
    val isLoading get() = running > 0
    private var running by mutableStateOf(0)
    private var started = 0

    /** The load whose result is shown. An older one that takes longer is out of date. */
    private var finished = 0

    /** Shows what is known without loading it. What was asked for before is out of date. */
    fun show(value: T) {
        finished = ++started
        this.value = value
    }

    suspend fun load() {
        val number = ++started
        running++
        try {
            val result = load.invoke()
            if (number < finished) return
            finished = number
            value = result
            hasFailed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            if (number < finished) return
            finished = number
            hasFailed = true
        } finally {
            running--
        }
    }
}

/** Loads at once, and again after each [interval]. */
@Composable
internal fun <T> rememberLoaded(
    interval: Duration = Duration.INFINITE,
    load: suspend () -> T,
): Loaded<T> {
    val loaded = remember { Loaded(load) }
    LaunchedEffect(loaded) {
        while (true) {
            loaded.load()
            delay(interval)
        }
    }
    return loaded
}

@Composable
internal fun LoadingState(
    loaded: Loaded<*>,
    failure: String,
) {
    val scope = rememberCoroutineScope()
    if (loaded.hasFailed) {
        ErrorBar(failure) { scope.launch { loaded.load() } }
    } else if (loaded.value == null) {
        LoadingText()
    }
}

/** Takes the place of a few rows until they are loaded. */
@Composable
internal fun LoadingText() {
    Div({
        attr("role", "status")
        attr("aria-label", "Loading")
    }) { TextSkeleton() }
}

/** A row of a list with its actions at the end, which move below the text on phones. */
@Composable
internal fun SettingsRow(
    title: String,
    details: List<String>,
    problem: String? = null,
    label: @Composable () -> Unit = {},
    actions: @Composable () -> Unit = {},
) {
    Li({ classes("as-setting-row") }) {
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) {
                Text(title)
                label()
            }
            details.forEach { Div({ classes("as-setting-hint") }) { Text(it) } }
            if (problem != null) Div({ classes("as-setting-problem") }) { Text(problem) }
        }
        actions()
    }
}
