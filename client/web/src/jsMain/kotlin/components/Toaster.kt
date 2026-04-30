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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import anystream.commands.CommandAcceptance
import kotlinx.coroutines.delay
import org.jetbrains.compose.web.css.DisplayStyle
import org.jetbrains.compose.web.css.FlexDirection
import org.jetbrains.compose.web.css.Position
import org.jetbrains.compose.web.css.display
import org.jetbrains.compose.web.css.flexDirection
import org.jetbrains.compose.web.css.gap
import org.jetbrains.compose.web.css.position
import org.jetbrains.compose.web.css.px
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Text
import kotlin.time.Duration.Companion.seconds

val LocalToaster = compositionLocalOf<Toaster> { error("Toaster not provided") }

enum class ToastLevel { Success, Info, Warning, Error }

data class ToastMessage(
    val id: Long,
    val text: String,
    val level: ToastLevel,
)

class Toaster {
    private val _messages = mutableStateListOf<ToastMessage>()
    val messages: List<ToastMessage> get() = _messages
    private var nextId: Long = 0L

    fun show(
        text: String,
        level: ToastLevel = ToastLevel.Info,
    ) {
        _messages.add(ToastMessage(id = ++nextId, text = text, level = level))
    }

    fun dismiss(id: Long) {
        _messages.removeAll { it.id == id }
    }
}

fun Toaster.show(acceptance: CommandAcceptance) {
    when (acceptance) {
        is CommandAcceptance.Accepted -> {
            show("Job ${acceptance.jobId.value} accepted", ToastLevel.Success)
        }

        is CommandAcceptance.Coalesced -> {
            show("Coalesced into existing job ${acceptance.jobId.value}", ToastLevel.Info)
        }

        is CommandAcceptance.Replaced -> {
            show(
                "Replaced job ${acceptance.supersededJobId.value} with ${acceptance.jobId.value}",
                ToastLevel.Warning,
            )
        }

        is CommandAcceptance.Rejected -> {
            show("Rejected: ${acceptance.reason::class.simpleName}", ToastLevel.Error)
        }
    }
}

@Composable
fun ToasterContainer(
    toaster: Toaster,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalToaster provides toaster) {
        content()
        Div({
            style {
                position(Position.Fixed)
                property("bottom", "20px")
                property("right", "20px")
                property("z-index", "2000")
                display(DisplayStyle.Flex)
                flexDirection(FlexDirection.Column)
                gap(8.px)
                property("max-width", "360px")
                property("pointer-events", "none")
            }
        }) {
            toaster.messages.forEach { message ->
                key(message.id) {
                    ToastView(message, onDismiss = { toaster.dismiss(message.id) })
                }
            }
        }
    }
}

@Composable
private fun ToastView(
    message: ToastMessage,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(message.id) {
        delay(5.seconds)
        onDismiss()
    }
    Div({
        classes("alert", message.level.alertClass, "shadow")
        style {
            property("pointer-events", "auto")
            property("margin", "0")
            display(DisplayStyle.Flex)
            property("align-items", "center")
            gap(12.px)
        }
    }) {
        Div({ style { property("flex-grow", "1") } }) { Text(message.text) }
        Button(attrs = {
            classes("btn-close")
            attr("aria-label", "Close")
            onClick { onDismiss() }
        })
    }
}

private val ToastLevel.alertClass: String
    get() = when (this) {
        ToastLevel.Success -> "alert-success"
        ToastLevel.Info -> "alert-info"
        ToastLevel.Warning -> "alert-warning"
        ToastLevel.Error -> "alert-danger"
    }
