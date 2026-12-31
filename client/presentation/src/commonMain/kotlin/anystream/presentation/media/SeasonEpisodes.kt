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
package anystream.presentation.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.TvSeason
import anystream.models.api.SeasonResponse
import anystream.models.api.WantedStatus
import kotlinx.coroutines.CancellationException

/** The season whose episodes are on the page of a show. */
data class SeasonEpisodesModel(
    val season: TvSeason,
    /** Null while they load, and when that failed. */
    val episodes: List<EpisodeModel>? = null,
    /** Of its episodes, for those that wait for a release. */
    val statuses: Map<MetadataId, WantedStatus> = emptyMap(),
    val hasFailed: Boolean = false,
    val onRetry: () -> Unit = {},
    val onSelect: (seasonId: MetadataId) -> Unit = {},
    /** Has to be called once to load them, not every client shows them this way. */
    val onShown: () -> Unit = {},
)

/** What was loaded and chosen, also after another page was open. */
@Stable
internal class KeptSeasons {
    class Season(
        val response: SeasonResponse,
        val revision: Int,
    )

    var isShown by mutableStateOf(false)

    /** Null until the user chooses one, then it is the one that is up next. */
    var selectedId by mutableStateOf<MetadataId?>(null)
    var failedId by mutableStateOf<MetadataId?>(null)
    val loaded = mutableStateMapOf<MetadataId, Season>()
    var reloads by mutableIntStateOf(0)
        private set

    /** The episodes are in other seasons now. */
    fun reload() {
        loaded.clear()
        reloads += 1
    }

    /** What is shown stays meanwhile. */
    fun refresh() {
        reloads += 1
    }
}

/**
 * @param isMarking whether the user has just changed what is watched.
 * @return null without any season.
 */
@Composable
internal fun produceSeasonEpisodes(
    client: AnyStreamClient,
    seasons: List<TvSeason>,
    upNextId: MetadataId?,
    kept: KeptSeasons,
    changes: WatchedChanges,
    isMarking: Boolean,
    downloads: Map<MediaLinkId, EpisodeDownloadModel>,
): SeasonEpisodesModel? {
    // Another season would be up next after marking the last episode, but the list stays until the page is opened again.
    var markedId by remember { mutableStateOf<MetadataId?>(null) }
    val season = seasons.find { it.id == kept.selectedId }
        ?: seasons.find { it.id == markedId }
        ?: seasons.find { it.id == upNextId }
        ?: seasons.firstOrNull()
        ?: return null
    if (isMarking) SideEffect { markedId = season.id }
    var retries by remember { mutableIntStateOf(0) }
    LaunchedEffect(season.id, kept.isShown, changes.settledRevision, retries, kept.reloads) {
        if (!kept.isShown) return@LaunchedEffect
        kept.failedId = null
        val revision = changes.revision
        try {
            kept.loaded[season.id] = KeptSeasons.Season(client.library.lookupMedia(season.id) as SeasonResponse, revision)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            kept.failedId = season.id
        }
    }
    val loaded = kept.loaded[season.id]
    val pending = loaded?.let { changes.since(it.revision) }.orEmpty()
    return SeasonEpisodesModel(
        season = season,
        episodes = remember(loaded, pending, downloads) {
            loaded?.response?.run { toEpisodeModels(watchedStatesWith(pending), downloads) }
        },
        statuses = loaded
            ?.response
            ?.wanted
            ?.episodes
            .orEmpty(),
        hasFailed = loaded == null && kept.failedId == season.id,
        onRetry = remember { { retries += 1 } },
        onSelect = remember(kept) { { seasonId: MetadataId -> kept.selectedId = seasonId } },
        onShown = remember(kept) { { kept.isShown = true } },
    )
}
