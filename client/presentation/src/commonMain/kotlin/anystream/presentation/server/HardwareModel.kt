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
package anystream.presentation.server

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.api.HardwareStatus
import anystream.models.api.Notification
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

private val CHECK_INTERVAL = 3.seconds

/** The server’s video accelerators. The settings for them are described by the server. */
data class HardwareModel(
    /** Null until it is loaded. */
    val hardware: HardwareStatus? = null,
    val hasFailed: Boolean = false,
    /** Why they couldn't be checked again. */
    val problem: String? = null,
    val onCheckAgain: () -> Unit = {},
    val onRetry: () -> Unit = {},
)

@Composable
fun hardware(client: AnyStreamClient): HardwareModel {
    val scope = rememberCoroutineScope()
    val content = remember(client) { ServerContent(client.admin::getHardware) }
    var problem by remember(client) { mutableStateOf<String?>(null) }
    KeepUpToDate(client, content) { it is Notification.PlaybackSessionsUpdate || it == Notification.SettingsChanged }
    val isDetecting = content.value?.isDetecting == true
    LaunchedEffect(isDetecting) {
        while (isDetecting) {
            delay(CHECK_INTERVAL)
            content.load()
        }
    }
    return HardwareModel(
        hardware = content.value,
        hasFailed = content.hasFailed,
        problem = problem,
        onCheckAgain = {
            scope.launch {
                problem = try {
                    content.replace(client.admin.detectHardware())
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    "Couldn't check your hardware. Try again."
                }
            }
        },
        onRetry = { scope.launch { content.load() } },
    )
}
