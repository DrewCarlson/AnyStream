/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import anystream.client.AnyStreamClient
import anystream.models.Permission
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.core.ScreenModel
import anystream.routing.OverviewPage
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

data class OverviewPageProps(
    val page: OverviewPage,
    /** Of the activity, the task that is shown at first. */
    val taskId: String? = null,
    val lastLoaded: LastLoaded = LastLoaded(),
    val onSettingClicked: (SettingLink) -> Unit = {},
    /** The user can't see the page any more, so it has to be left for the list of settings. */
    val onForbidden: () -> Unit = {},
)

/** One of [OverviewPage]. */
sealed interface OverviewPageModel : ScreenModel {
    /** Whether the server refuses the page. A part that it refuses is only left out. */
    val isForbidden: Boolean
}

/**
 * The pages below the overview: [ActivityModel], [FilesModel], [StorageModel], [OptimizedModel],
 * [ProblemsModel] and [HealthModel].
 */
@SingleIn(AppScope::class)
@Inject
class OverviewPagePresenter(
    private val client: AnyStreamClient,
) : Presenter<OverviewPageProps, OverviewPageModel> {
    @Composable
    override fun model(props: OverviewPageProps): OverviewPageModel {
        val scope = rememberCoroutineScope()
        val actions = remember { ServerActions(scope) }
        val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
        val lastLoaded = props.lastLoaded
        val model: OverviewPageModel = when (props.page) {
            OverviewPage.ACTIVITY -> {
                activity(client, lastLoaded, actions).copy(
                    schedules = if (Permission.check(Permission.ConfigureSystem, permissions.orEmpty())) {
                        // The page already tells what happened.
                        schedules(client, lastLoaded.at("schedules"), actions)?.copy(feedback = ServerFeedback())
                    } else {
                        null
                    },
                    firstTaskId = props.taskId,
                    onSettingClicked = props.onSettingClicked,
                )
            }

            OverviewPage.FILES -> {
                files(client, lastLoaded, actions)
            }

            OverviewPage.STORAGE -> {
                storage(client, lastLoaded, actions).copy(onSettingClicked = props.onSettingClicked)
            }

            OverviewPage.OPTIMIZED -> {
                optimized(client, lastLoaded, actions).copy(onSettingClicked = props.onSettingClicked)
            }

            OverviewPage.PROBLEMS -> {
                problems(client, lastLoaded, actions)
            }

            OverviewPage.HEALTH -> {
                health(client, lastLoaded)
            }
        }
        // Without any permissions nobody is signed in.
        val isForbidden = model.isForbidden || permissions?.let(props.page::isAllowed) == false
        val onForbidden by rememberUpdatedState(props.onForbidden)
        LaunchedEffect(isForbidden) { if (isForbidden) onForbidden() }
        return model
    }
}
