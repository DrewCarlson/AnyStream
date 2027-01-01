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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.components.ContextMenuItem
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.activity.ActivityTaskList
import anystream.components.activity.BiIcon
import anystream.components.activity.SeenProblems
import anystream.components.activity.rememberActivityRequests
import anystream.components.activity.rememberActivitySnapshot
import anystream.components.activity.toPlannedTime
import anystream.components.rememberContextMenuState
import anystream.models.Permission
import anystream.models.api.ActivityPauseRequest
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityState
import anystream.routing.OverviewPage
import anystream.screens.settings.TASK_PARAMETER
import anystream.screens.settings.overview.OverviewPageFrame
import io.ktor.client.call.NoTransformationFoundException
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement
import kotlin.js.Date
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val MORNING = 8

/**
 * Everything the server does and did, and what somebody has to decide.
 *
 * @param end after all of it, also when it can't be loaded.
 */
@Composable
fun ActivitySection(end: @Composable () -> Unit = {}) {
    val client = LocalAnyStreamClient.current
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    val canConfigure = Permission.check(Permission.ConfigureSystem, permissions.orEmpty())
    val page = rememberActivityPage()
    val snapshot = rememberActivitySnapshot() ?: page.loaded
    LaunchedEffect(snapshot?.attentionAt) { snapshot?.let(SeenProblems::markSeen) }

    OverviewPageFrame(
        page = OverviewPage.ACTIVITY,
        note = snapshot?.pauseText(),
        actions = { if (snapshot != null && canConfigure) PauseButton(snapshot.isPaused) },
    ) {
        when {
            snapshot != null -> {
                ActivityOverview(snapshot, canConfigure)
            }

            page.isOutdated -> {
                EmptyState("bi-arrow-up-circle", "Update the server", "This page needs a newer version of AnyStream on the server.")
            }

            page.hasFailed -> {
                ErrorBar("Couldn't load the activity.") { page.attempt += 1 }
            }

            else -> {
                LoadingText()
            }
        }
        end()
    }
}

private class ActivityPage {
    /** Only used as long as the server doesn't send the state by itself. */
    var loaded by mutableStateOf<ActivitySnapshot?>(null)
    var hasFailed by mutableStateOf(false)
    var isOutdated by mutableStateOf(false)
    var attempt by mutableIntStateOf(0)
}

@Composable
private fun rememberActivityPage(): ActivityPage {
    val client = LocalAnyStreamClient.current
    val page = remember { ActivityPage() }
    val live by client.activityStatus.snapshot.collectAsState()
    val isMissing = live == null
    LaunchedEffect(isMissing, page.attempt) {
        while (isMissing) {
            try {
                page.loaded = client.activity.now()
                page.hasFailed = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                page.isOutdated = e.isUnknownAddress
                page.hasFailed = !e.isUnknownAddress
                if (page.isOutdated) return@LaunchedEffect
            }
            delay(5.seconds)
        }
    }
    return page
}

/** Servers that also have the web client answer with its page. */
internal val Throwable.isUnknownAddress: Boolean
    get() = this is NoTransformationFoundException || (this as? AnyStreamClientException)?.response?.status == HttpStatusCode.NotFound

private fun ActivitySnapshot.pauseText(): String? {
    if (!isPaused) return null
    val until = pausedUntil?.let { " until ${it.toPlannedTime()}" }.orEmpty()
    return "Background work is paused$until. Scans continue."
}

@Composable
private fun ActivityOverview(
    snapshot: ActivitySnapshot,
    canConfigure: Boolean,
) {
    val (waiting, running) = snapshot.tasks.partition { it.state == ActivityState.WAITING }
    if (snapshot.tasks.isEmpty() && snapshot.attentionCount == 0) {
        P({ classes("as-health-ok") }) {
            BiIcon("bi-check2-circle")
            Text("Everything is up to date")
        }
    }
    val opened = remember { Url(window.location.href).parameters[TASK_PARAMETER] }
    if (running.isNotEmpty()) ActivityGroup("Running") { ActivityTaskList(running, "Running", opened) }
    if (waiting.isNotEmpty()) ActivityGroup("Waiting") { ActivityTaskList(waiting, "Waiting", opened) }
    if (snapshot.attentionCount > 0) ActivityProblems(snapshot)
    // The server only shows it to those who configure it.
    if (canConfigure) RecentActivity(snapshot.historyAt)
}

/** @param trailing Leads to more of the same, at the end of the line with the title. */
@Composable
internal fun ActivityGroup(
    title: String,
    trailing: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val titleId = remember { "activity-${Random.nextInt(Int.MAX_VALUE)}" }
    Section({
        classes("as-activity-group")
        attr("aria-labelledby", titleId)
    }) {
        Div({ classes("as-activity-group-header") }) {
            H2({ id(titleId) }) { Text(title) }
            trailing()
        }
        content()
    }
}

@Composable
private fun PauseButton(isPaused: Boolean) {
    val client = LocalAnyStreamClient.current
    val requests = rememberActivityRequests()
    val menu = rememberContextMenuState()

    fun pause(until: Instant?) =
        requests.run("Couldn't pause background work") { client.activity.setPause(ActivityPauseRequest(isPaused = true, until = until)) }

    Button({
        classes("as-btn-secondary", "flex-shrink-0")
        type(ButtonType.Button)
        if (requests.isBusy) disabled()
        if (!isPaused) {
            attr("aria-haspopup", "menu")
            attr("aria-expanded", menu.isOpen.toString())
        }
        onClick { event ->
            when {
                isPaused -> {
                    requests.run("Couldn't resume background work") { client.activity.setPause(ActivityPauseRequest(isPaused = false)) }
                }

                menu.isOpen -> {
                    menu.close()
                }

                else -> {
                    menu.openFrom(
                        event.currentTarget as HTMLElement,
                        listOf(
                            ContextMenuItem.header("Scans continue"),
                            ContextMenuItem.action("For 1 hour") { pause(Clock.System.now() + 1.hours) },
                            ContextMenuItem.action("Until tomorrow") { pause(tomorrowMorning()) },
                            ContextMenuItem.action("Until I resume it") { pause(null) },
                        ),
                    )
                }
            }
        }
    }) {
        BiIcon(if (isPaused) "bi-play" else "bi-pause")
        Text(if (isPaused) "Resume background work" else "Pause background work")
    }
    menu.Render()
}

/** In the time zone of the user. */
private fun tomorrowMorning(): Instant {
    val today = Date()
    val morning = Date(today.getFullYear(), today.getMonth(), today.getDate() + 1, MORNING)
    return Instant.fromEpochMilliseconds(morning.getTime().toLong())
}
