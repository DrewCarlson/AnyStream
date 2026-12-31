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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.api.WantedSuggestion
import anystream.presentation.core.Presenter
import anystream.presentation.server.acquisitionExplanation
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException

data class SuggestedReleaseProps(
    val suggestion: WantedSuggestion,
)

class SuggestedReleaseModel(
    /** The complete name of the release. */
    val name: String,
    val quality: String,
    /** Null while loading, and when there is a [failure]. */
    val release: ReleaseModel?,
    val failure: String?,
    val onRetry: () -> Unit,
)

/** Everything about a release that the server suggests, for those who manage downloads. */
@SingleIn(AppScope::class)
@Inject
class SuggestedReleasePresenter(
    private val client: AnyStreamClient,
) : Presenter<SuggestedReleaseProps, SuggestedReleaseModel> {
    @Composable
    override fun model(props: SuggestedReleaseProps): SuggestedReleaseModel {
        val suggestion = props.suggestion
        val id = suggestion.searchId
        var release by remember(id) { mutableStateOf<ReleaseModel?>(null) }
        var failure by remember(id) { mutableStateOf<String?>(null) }
        var loads by remember(id) { mutableIntStateOf(0) }
        LaunchedEffect(id, loads) {
            failure = null
            try {
                release = client.acquisitions.getSuggestion(id).toModel(files = emptyList(), isSuggested = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failure = e.acquisitionExplanation()
            }
        }
        return SuggestedReleaseModel(
            name = suggestion.releaseTitle,
            quality = release?.quality ?: suggestion.quality ?: UNKNOWN_QUALITY,
            release = release,
            failure = failure,
            onRetry = { loads += 1 },
        )
    }
}
