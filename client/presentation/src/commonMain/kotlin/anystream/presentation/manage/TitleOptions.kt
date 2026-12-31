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
package anystream.presentation.manage

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.util.CommandFeedback
import anystream.client.util.FeedbackLevel
import anystream.models.AverageRating
import anystream.models.MetadataId
import anystream.models.PersonalRating
import anystream.presentation.problem.ProblemFormModel
import anystream.presentation.problem.ProblemTarget
import anystream.presentation.problem.produceProblemForm
import anystream.routing.Routes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** What can be done with books, audiobooks and music like with movies and shows, besides playing or reading them. */
data class TitleOptions(
    /** Null when it can't be rated. */
    val rating: PersonalRating? = null,
    /** Of all users of the server, null when nobody has rated it. */
    val averageRating: AverageRating? = null,
    /** Null takes the rating back. */
    val onRate: (Int?) -> Unit = {},
    val management: ManagementModel = ManagementModel(),
    /** Of the title, or of a part like a track. */
    val files: TitleFiles = TitleFiles(),
    /** The page of the title in the web client. */
    val shareUrl: String? = null,
    /** About the title, or a part like a track. */
    val onReportProblem: (MetadataId) -> Unit = {},
    /** Shown while a problem is reported. */
    val problemForm: ProblemFormModel? = null,
    val feedback: CommandFeedback? = null,
    val onFeedbackShown: () -> Unit = {},
)

/**
 * @param page the one of the title.
 * @param isManaged false for podcasts, whose details come from their feed.
 * @param onChange when the title has other details or another rating.
 */
@Composable
internal fun produceTitleOptions(
    client: AnyStreamClient,
    id: MetadataId,
    page: Routes,
    rating: PersonalRating? = null,
    averageRating: AverageRating? = null,
    isManaged: Boolean = true,
    onChange: () -> Unit,
): TitleOptions {
    val scope = rememberCoroutineScope()
    var problem by remember(id) { mutableStateOf<ProblemTarget?>(null) }
    var feedback by remember(id) { mutableStateOf<CommandFeedback?>(null) }
    val management = if (isManaged) key(id) { produceManagement(client, onChange) } else ManagementModel()

    fun rate(value: Int?) {
        scope.launch {
            try {
                client.library.setRating(id, value)
                onChange()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                feedback = CommandFeedback("Couldn't save your rating", "Check your connection and try again.", FeedbackLevel.Error)
            }
        }
    }

    return TitleOptions(
        rating = rating,
        averageRating = averageRating,
        onRate = ::rate,
        management = management,
        files = key(id) { produceTitleFiles(client) },
        shareUrl = client.core.serverUrl?.let { "$it/${page.path}" },
        onReportProblem = { problem = ProblemTarget(it) },
        problemForm = produceProblemForm(client, problem, onDismiss = { problem = null }),
        feedback = feedback ?: management.feedback,
        onFeedbackShown = { if (feedback != null) feedback = null else management.onFeedbackShown() },
    )
}
