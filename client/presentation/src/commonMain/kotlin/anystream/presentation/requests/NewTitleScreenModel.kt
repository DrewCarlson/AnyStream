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

import anystream.models.MetadataId
import anystream.models.api.MediaLookupResponse
import anystream.presentation.core.ScreenModel
import anystream.presentation.media.MediaDetailsModel
import anystream.presentation.media.TitlePictures
import anystream.presentation.media.toDetails

/** The page of a movie or show that isn't in the library. Its pictures come from the metadata provider. */
sealed interface NewTitleScreenModel : ScreenModel {
    data object Loading : NewTitleScreenModel

    data class Loaded(
        val response: MediaLookupResponse,
        val details: MediaDetailsModel = response.toDetails(),
        /** Of the metadata provider. */
        val remoteId: String = details.mediaId.value,
        val pictures: TitlePictures = TitlePictures(),
        val genres: List<String> = emptyList(),
        val status: TitleStatusModel = TitleStatusModel(),
        /** Of a show, in viewing order. */
        val seasons: List<NewSeason> = emptyList(),
        /** For those who can add it without a request, its page replaces this one. */
        val onAdded: (MetadataId) -> Unit = {},
        /** Null for users who can't, and as long as nothing was requested. */
        val onChooseRelease: (() -> Unit)? = null,
        /** Shown while a release is chosen. */
        val releases: RequestReleasesModel? = null,
    ) : NewTitleScreenModel

    /** It doesn't exist, or the user may not see it. */
    data class NotFound(
        val message: String = TITLE_NOT_AVAILABLE,
    ) : NewTitleScreenModel

    data class LoadingFailed(
        val message: String = "Couldn't load this title",
        val onRetry: () -> Unit,
    ) : NewTitleScreenModel
}

data class NewSeason(
    val number: Int,
    val name: String,
    /** Like "2024 · 10 episodes". */
    val details: String? = null,
)
