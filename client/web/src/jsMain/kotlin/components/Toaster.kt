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
package anystream.components

import androidx.compose.runtime.*
import anystream.client.util.CommandAction
import anystream.client.util.CommandFeedback
import anystream.client.util.FeedbackLevel
import anystream.client.util.commandFeedback
import anystream.commands.CommandAcceptance
import anystream.components.activity.ACTIVITY_PAGE
import anystream.components.activity.BiIcon
import app.softwork.routingcompose.Router
import kotlinx.coroutines.delay
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.Node
import kotlin.time.Duration.Companion.seconds

val LocalToaster = compositionLocalOf<Toaster> { error("Toaster not provided") }

typealias ToastLevel = FeedbackLevel

/** Leads to [href], or does something with [onClick]. */
data class ToastAction(
    val label: String,
    val href: String? = null,
    val onClick: (() -> Unit)? = null,
)

data class ToastMessage(
    val id: Long,
    val text: String,
    val level: ToastLevel,
    val detail: String? = null,
    val action: ToastAction? = null,
)

class Toaster {
    private val _messages = mutableStateListOf<ToastMessage>()
    val messages: List<ToastMessage> get() = _messages
    private var nextId: Long = 0L

    /** The open ones, the last is in front. Nothing outside of it can be seen well or used, so it shows the messages. */
    internal val dialogs = mutableStateListOf<Any>()

    /** The messages are outside of the pages. Without it, their links load the app again and end what plays. */
    internal var router: Router? = null

    fun show(
        text: String,
        level: ToastLevel = ToastLevel.Info,
        detail: String? = null,
        action: ToastAction? = null,
    ) {
        if (_messages.any { it.text == text && it.level == level && it.detail == detail && it.action == action }) return
        _messages.add(ToastMessage(++nextId, text, level, detail, action))
    }

    fun dismiss(id: Long) {
        _messages.removeAll { it.id == id }
    }
}

fun Toaster.show(
    acceptance: CommandAcceptance,
    action: CommandAction,
    subject: String? = null,
    link: ToastAction = ToastAction("View activity", ACTIVITY_PAGE),
) = show(listOf(acceptance), action, subject, link)

fun Toaster.show(
    acceptances: List<CommandAcceptance>,
    action: CommandAction,
    subject: String? = null,
    link: ToastAction = ToastAction("View activity", ACTIVITY_PAGE),
    failedRequests: Int = 0,
) {
    show(commandFeedback(action, acceptances, failedRequests), subject, link)
}

fun Toaster.show(
    feedback: CommandFeedback,
    subject: String? = null,
    link: ToastAction? = ToastAction("View activity", ACTIVITY_PAGE),
) {
    show(feedback.title, feedback.level, listOfNotNull(subject, feedback.detail).joinToString(" · ").ifBlank { null }, link)
}

suspend fun Toaster.submit(
    action: CommandAction,
    subject: String? = null,
    link: ToastAction = ToastAction("View activity", ACTIVITY_PAGE),
    request: suspend () -> CommandAcceptance,
): Boolean {
    try {
        val acceptance = request()
        show(acceptance, action, subject, link)
        return acceptance !is CommandAcceptance.Rejected
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        show(emptyList(), action, subject, link, failedRequests = 1)
        return false
    }
}

@Composable
fun ToasterContainer(
    toaster: Toaster,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalToaster provides toaster) {
        content()
        if (toaster.dialogs.isEmpty()) ToastStack(toaster)
    }
}

@Composable
internal fun ToastStack(toaster: Toaster) {
    Div({
        classes("as-toast-stack")
        attr("aria-label", "Notifications")
    }) {
        toaster.messages.forEach { message ->
            key(message.id) {
                ToastView(message, toaster.router, onDismiss = { toaster.dismiss(message.id) })
            }
        }
    }
}

@Composable
private fun ToastView(
    message: ToastMessage,
    router: Router?,
    onDismiss: () -> Unit,
) {
    var hovered by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(message.id, hovered, focused) {
        if (!hovered && !focused && message.level != ToastLevel.Error && message.level != ToastLevel.Warning) {
            delay(if (message.action != null) 10.seconds else 6.seconds)
            onDismiss()
        }
    }
    Div({
        classes("as-toast", "as-toast-${message.level.name.lowercase()}")
        onMouseEnter { hovered = true }
        onMouseLeave { hovered = false }
        onFocusIn { focused = true }
        onFocusOut { event ->
            focused = (event.relatedTarget as? Node)?.let { (event.currentTarget as? Node)?.contains(it) } == true
        }
    }) {
        Div({ classes("as-toast-icon") }) {
            BiIcon(
                when (message.level) {
                    ToastLevel.Success -> "bi-check-circle-fill"
                    ToastLevel.Info -> "bi-info-circle-fill"
                    ToastLevel.Warning -> "bi-exclamation-triangle-fill"
                    ToastLevel.Error -> "bi-x-circle-fill"
                },
            )
        }
        Div({ classes("as-toast-body") }) {
            Div({
                attr("role", if (message.level == ToastLevel.Error) "alert" else "status")
                attr("aria-atomic", "true")
            }) {
                Span({ classes("visually-hidden") }) { Text("${message.level.name}: ") }
                Div({ classes("as-toast-title") }) { Text(message.text) }
                message.detail?.let { detail -> Div({ classes("as-toast-detail") }) { Text(detail) } }
            }
            message.action?.let { action ->
                action.href?.let { href ->
                    A(href = href, attrs = {
                        classes("as-toast-action")
                        router?.let { navigateOnClick(it, href, afterClick = onDismiss) }
                    }) {
                        Text(action.label)
                        BiIcon("bi-arrow-right")
                    }
                }
                action.onClick?.let { runAction ->
                    Button({
                        classes("as-toast-action")
                        attr("type", "button")
                        onClick {
                            onDismiss()
                            runAction()
                        }
                    }) { Text(action.label) }
                }
            }
        }
        Button({
            classes("as-toast-dismiss")
            attr("aria-label", "Dismiss notification")
            onClick { onDismiss() }
        }) { BiIcon("bi-x-lg") }
    }
}
