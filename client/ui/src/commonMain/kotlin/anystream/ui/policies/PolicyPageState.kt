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
package anystream.ui.policies

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import anystream.models.MetadataId
import anystream.models.api.MovieResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.presentation.core.LastLoaded
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.policies.POLICY_SETUP
import anystream.presentation.policies.PolicyDrafts
import anystream.presentation.policies.PolicyListModel
import anystream.presentation.policies.PolicyListProps
import anystream.presentation.policies.PolicyPresenters
import anystream.presentation.policies.PolicySetupModel
import anystream.presentation.policies.PolicySetupProps
import anystream.presentation.policies.SeasonGroupProps
import anystream.presentation.policies.SeasonGroupsModel
import anystream.presentation.policies.TitlePolicyModel
import anystream.presentation.policies.TitlePolicyProps
import anystream.presentation.settings.things.ThingKind
import anystream.routing.Routes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Nobody expects to be told later that something was saved. */
private val TOLD_WITHIN = 10.seconds

/** What the list of the policies and the page of one of them share, as only one of them is composed. */
@Stable
internal class PolicyPageState {
    val lastLoaded = LastLoaded()
    val drafts = PolicyDrafts()
    private var told: Pair<String, TimeMark>? by mutableStateOf(null)

    /** For the list, which is shown next. */
    val message: String? get() = told?.takeIf { (_, at) -> at.elapsedNow() < TOLD_WITHIN }?.first

    fun tell(message: String?) {
        told = message?.let { it to TimeSource.Monotonic.markNow() }
    }
}

/** The policies on the page of the downloads. */
internal class PolicySlot(
    val list: PolicyListModel,
    /** The questions while somebody answers them. */
    val setup: PolicySetupModel? = null,
    val onCloseSetup: () -> Unit = {},
    val message: String? = null,
    val onMessageShown: () -> Unit = {},
)

@Composable
internal fun rememberPolicySlot(
    presenters: PolicyPresenters,
    pages: PolicyPageState,
    onOpen: (Routes) -> Unit,
): PolicySlot {
    var isSettingUp by rememberSaveable { mutableStateOf(false) }
    val props = PolicyListProps(
        onOpen = { id ->
            if (id == POLICY_SETUP) isSettingUp = true else onOpen(Routes.SettingsThing(ThingKind.QUALITY.page, ThingKind.QUALITY, id))
        },
        lastLoaded = pages.lastLoaded,
    )
    val list = presenters.list.model(props)
    val currentList by rememberUpdatedState(list)
    val setup = if (isSettingUp) {
        presenters.setup.model(
            PolicySetupProps { message ->
                isSettingUp = false
                if (message != null) {
                    pages.tell(message)
                    (currentList as? PolicyListModel.Ready)?.onReload?.invoke()
                }
            },
        )
    } else {
        null
    }
    return PolicySlot(list, setup, onCloseSetup = { isSettingUp = false }, pages.message, onMessageShown = { pages.tell(null) })
}

/** What managers of the downloads see on the page of a title. */
class TitlePolicies(
    val title: TitlePolicyModel? = null,
    /** Of the season whose episodes are on the page. */
    val season: SeasonGroupsModel? = null,
)

@Composable
internal fun rememberTitlePolicies(
    presenters: PolicyPresenters,
    model: MediaScreenModel,
): TitlePolicies {
    if (model !is MediaScreenModel.Loaded) return TitlePolicies()
    val id = model.details.mediaId
    val hasPolicy = model.response is TvShowResponse || model.response is MovieResponse
    return TitlePolicies(
        title = if (hasPolicy) presenters.title.model(TitlePolicyProps(id)) else null,
        season = model.seasonProps(id)?.let { presenters.seasonGroup.model(it) },
    )
}

internal fun MediaScreenModel.Loaded.seasonProps(id: MetadataId): SeasonGroupProps? {
    val shown = seasonEpisodes?.season
    val response = response
    return when {
        response is SeasonResponse -> {
            SeasonGroupProps(response.show.id, response.season.seasonNumber, response.wanted?.episodes.orEmpty())
        }

        response is TvShowResponse && shown != null -> {
            SeasonGroupProps(id, shown.seasonNumber, seasonEpisodes?.statuses.orEmpty())
        }

        else -> {
            null
        }
    }
}
