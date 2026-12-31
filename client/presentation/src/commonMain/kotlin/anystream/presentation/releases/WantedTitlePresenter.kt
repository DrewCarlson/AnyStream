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
package anystream.presentation.releases

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import anystream.client.AnyStreamClient
import anystream.models.api.WantedKey
import anystream.models.api.WantedTitleInfo
import anystream.presentation.core.Presenter
import anystream.presentation.server.ServerFeedback
import anystream.presentation.server.details
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** @param wanted null until it's known, or when nothing is wanted of the movie. */
data class WantedTitleProps(
    val title: String,
    val wanted: WantedTitleInfo?,
    val onChanged: suspend () -> Unit,
)

class WantedTitleModel(
    /** One for each version that is monitored or managed. */
    val versions: List<WantedItemModel>,
    /** Null when it's monitored, or when there are several versions to choose from. */
    val onMonitor: (() -> Unit)?,
    val feedback: ServerFeedback,
    /** Asked before a suggestion is downloaded, null most of the time. */
    val fileChoice: ReleaseFileChoiceModel? = null,
)

/** What the page of a movie shows of its wanted versions. */
@SingleIn(AppScope::class)
@Inject
class WantedTitlePresenter(
    private val client: AnyStreamClient,
) : Presenter<WantedTitleProps, WantedTitleModel> {
    @Composable
    override fun model(props: WantedTitleProps): WantedTitleModel {
        val scope = rememberCoroutineScope()
        val current = rememberUpdatedState(props)
        val runner = remember { WantedActions(client, scope) { current.value.onChanged() } }
        val wanted = props.wanted
        val versions = wanted?.versions.orEmpty().mapNotNull { version ->
            val status = version.status ?: return@mapNotNull null
            val key = WantedKey(version.id ?: return@mapNotNull null, checkNotNull(wanted).metadataId)
            val label = version.label.takeIf { wanted.versions.size > 1 }
            WantedItemModel(
                target = WantedTarget(listOf(key), props.title),
                year = null,
                status = status,
                details = listOfNotNull(label) + status.details(version.managedBy),
                actions = status.actions,
                isBusy = key in runner.busy,
                runner = runner,
            )
        }
        val active = versions.filter { WantedAction.MONITOR !in it.actions }
        val canMonitor = wanted != null && active.isEmpty() && wanted.versions.size < 2
        return WantedTitleModel(
            versions = active,
            onMonitor = if (canMonitor) ({ runner.monitor(checkNotNull(wanted).metadataId, props.title) }) else null,
            feedback = runner.feedback,
            fileChoice = runner.fileChoice,
        )
    }
}
