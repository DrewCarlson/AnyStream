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
package anystream.presentation.settings.things

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClientException
import anystream.presentation.core.LastLoaded
import anystream.presentation.settings.pages.SettingFeedback
import anystream.presentation.settings.pages.startToFinish
import anystream.presentation.settings.pages.toProblem
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope

private const val STILL_BUSY = "Something else is still running. Try again in a moment."
private const val FAILED = "That didn't work. Try again."

/**
 * What all [ThingsPresenter]s need: loads the things again after each change, and keeps what is asked and told.
 *
 * @param gone like "This webhook no longer exists."
 */
@Composable
fun <T : Any> rememberThings(
    props: ThingsProps,
    gone: String,
    load: suspend () -> T,
): ThingsState<T> {
    val scope = rememberCoroutineScope()
    val currentLoad by rememberUpdatedState(load)
    val state = remember { ThingsState<T>(scope, props.lastLoaded, gone) }
    state.onClose = props.onClose
    LaunchedEffect(state.reloads) { state.load(currentLoad) }
    // A question or topic of one thing isn't for the next.
    LaunchedEffect(props.openId) { state.leave(props.openId) }
    return state
}

@Stable
class ThingsState<T : Any> internal constructor(
    private val scope: CoroutineScope,
    private val lastLoaded: LastLoaded,
    private val gone: String,
) {
    internal var onClose: () -> Unit = {}
    internal var reloads by mutableIntStateOf(0)
        private set

    /** The thing that is open now, for what ends later. */
    internal var openId: String? by mutableStateOf(null)
        private set
    private val busy = mutableStateMapOf<String, Unit>()
    private val problems = mutableStateMapOf<String, String>()
    private var asked: Asked? by mutableStateOf(null)

    /** Null until it is loaded. */
    @Suppress("UNCHECKED_CAST")
    var content: T? by mutableStateOf(lastLoaded.content as T?)
        private set
    var hasFailed by mutableStateOf(false)
        private set
    var isForbidden by mutableStateOf(false)
        private set
    var feedback: SettingFeedback? by mutableStateOf(null)
        private set

    /** The topic of the open thing whose form is shown. */
    var topic: String? by mutableStateOf(null)

    val question: ThingQuestion?
        // While it's busy another thing can be opened, which it isn't about.
        get() = asked?.takeIf { it.openId == openId }?.run {
            ThingQuestion(
                title = title,
                text = text,
                confirm = confirm,
                isDangerous = isDangerous,
                isBusy = isBusy(QUESTION),
                busyText = busyText,
                error = problems[QUESTION],
                onConfirm = {
                    run(QUESTION) {
                        action()
                        asked = null
                    }
                },
                onDismiss = { if (!isBusy(QUESTION)) asked = null },
            )
        }

    private class Asked(
        val openId: String?,
        val title: String,
        val text: String?,
        val confirm: String,
        val isDangerous: Boolean,
        val busyText: String?,
        val action: suspend () -> Unit,
    )

    fun reload() {
        reloads += 1
    }

    internal suspend fun load(load: suspend () -> T) {
        try {
            val loaded = load()
            content = loaded
            lastLoaded.content = loaded
            hasFailed = false
            isForbidden = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            isForbidden = e.status == HttpStatusCode.Forbidden
            if (isForbidden) {
                content = null
                lastLoaded.content = null
            }
            hasFailed = true
        }
    }

    /** Shows what a request answered before everything is loaded again. */
    fun update(change: (T) -> T) {
        val changed = change(content ?: return)
        content = changed
        lastLoaded.content = changed
    }

    fun isBusy(id: String): Boolean = id in busy

    /** Why the last [run] with this id failed. */
    fun findProblem(id: String): String? = problems[id]

    fun tell(
        text: String,
        isError: Boolean = false,
    ) {
        lateinit var next: SettingFeedback
        next = SettingFeedback(text, isError = isError) { if (feedback === next) feedback = null }
        feedback = next
    }

    fun tellProblem(text: String) = tell(text, isError = true)

    /**
     * @param busyText why it can take long.
     * @param action is the confirmed one. When it fails the question stays with the reason.
     */
    fun ask(
        title: String,
        text: String?,
        confirm: String,
        isDangerous: Boolean = true,
        busyText: String? = null,
        action: suspend () -> Unit,
    ) {
        if (isBusy(QUESTION)) return tellProblem(STILL_BUSY)
        problems.remove(QUESTION)
        asked = Asked(openId, title, text, confirm, isDangerous, busyText, action)
    }

    /**
     * Runs a change to its end, also when the page is left, and loads everything again. A second one with the same [id] does
     * nothing meanwhile.
     */
    fun run(
        id: String,
        failure: String = FAILED,
        onDone: () -> Unit = {},
        action: suspend () -> Unit,
    ) {
        if (id in busy) return
        busy[id] = Unit
        problems.remove(id)
        val startedAt = openId
        scope.startToFinish {
            try {
                action()
                if (openId == startedAt) onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                when {
                    leaveWhenGone(e, startedAt) -> {
                        asked = null
                    }

                    openId == startedAt -> {
                        problems[id] = e.toProblem(failure)
                    }

                    // Nobody sees the place where it belongs any more.
                    else -> {
                        if (id == QUESTION) asked = null
                        tell(e.toProblem(failure), isError = true)
                    }
                }
            } finally {
                busy.remove(id)
                reload()
            }
        }
    }

    /**
     * For what isn't started with [run], for example the saving of a form. True when the thing was deleted meanwhile.
     *
     * @param startedAt see [close].
     */
    fun leaveWhenGone(
        error: Throwable,
        startedAt: String? = openId,
    ): Boolean {
        if (error.status != HttpStatusCode.NotFound) return false
        close(gone, isError = true, startedAt)
        return true
    }

    /**
     * Leads back to the list, when the page of a thing is open.
     *
     * @param startedAt what was open when it began. Another one that was opened meanwhile stays.
     */
    fun close(
        text: String? = null,
        isError: Boolean = false,
        startedAt: String? = openId,
    ) {
        if (text != null) tell(text, isError)
        reload()
        if (openId != null && openId == startedAt) onClose()
    }

    internal fun leave(openId: String?) {
        if (this.openId == openId) return
        this.openId = openId
        topic = null
        problems.clear()
        if (!isBusy(QUESTION)) asked = null
    }

    private companion object {
        const val QUESTION = "?"
    }
}

private val Throwable.status: HttpStatusCode? get() = (this as? AnyStreamClientException)?.response?.status
