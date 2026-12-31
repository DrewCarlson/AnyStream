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
package anystream.presentation.requests

import anystream.models.AcquisitionState
import anystream.models.WantedState
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.TitleAcquisition
import anystream.models.api.TvShowResponse
import anystream.models.api.WantedStatus
import anystream.presentation.server.SEARCH_PAUSED
import anystream.presentation.server.availabilityText
import anystream.presentation.server.goesOn
import anystream.presentation.server.pausedText
import anystream.presentation.server.text

/** What is downloaded for the title of the page at the moment. The episodes of a season have their own. */
val MediaLookupResponse.acquisition: TitleAcquisition?
    get() = when (val response = this) {
        is MovieResponse -> response.acquisition
        is TvShowResponse -> response.acquisition
        is EpisodeResponse -> response.acquisition
        is SeasonResponse -> null
    }

/** For everybody, users who don't manage downloads only get the state and the date. */
val MediaLookupResponse.wantedStatus: WantedStatus?
    get() = when (val response = this) {
        is MovieResponse -> response.wanted
        is EpisodeResponse -> response.wanted
        is SeasonResponse, is TvShowResponse -> null
    }

/** That nothing else is looked for because of the download with a problem, for a show when that is so for one of its episodes. */
internal val MediaLookupResponse.pausedText: String?
    get() {
        if (this !is TvShowResponse) return wantedStatus?.pausedText
        val isPaused = acquisition?.state == AcquisitionState.NEEDS_ATTENTION &&
            wanted?.counts.orEmpty().any { it.state == WantedState.NEEDS_ATTENTION }
        return if (isPaused) SEARCH_PAUSED else null
    }

/**
 * Whether a download for the page goes on, so that it changes by itself.
 *
 * @param season the one whose episodes are on the page.
 */
fun MediaLookupResponse.isDownloading(season: SeasonResponse?): Boolean {
    val shown = this as? SeasonResponse ?: season
    return acquisition?.goesOn == true || shown?.acquisitions?.values?.any { it.goesOn } == true
}

/** How far the download of a title is, or what everybody can know about one that isn't there. Null when it is, and nothing loads. */
fun availabilityOf(
    acquisition: TitleAcquisition?,
    wanted: WantedStatus?,
    canPlay: Boolean,
): String? = acquisition?.text(canPlay) ?: if (canPlay) null else wanted?.publicText ?: "Not in your library"

private val WantedStatus.publicText: String?
    get() = when (state) {
        WantedState.NOT_RELEASED, WantedState.NO_DATE -> availabilityText()
        WantedState.MISSING -> "Not found yet"
        else -> null
    }
