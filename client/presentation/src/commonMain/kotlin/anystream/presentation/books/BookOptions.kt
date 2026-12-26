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
package anystream.presentation.books

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.util.CommandAction
import anystream.client.util.CommandFeedback
import anystream.client.util.FeedbackLevel
import anystream.client.util.commandFeedback
import anystream.models.MetadataId
import anystream.models.PersonalRating
import anystream.models.RefreshDepth
import anystream.presentation.collection.canEditCollections
import anystream.presentation.problem.ProblemFormModel
import anystream.presentation.problem.ProblemTarget
import anystream.presentation.problem.produceProblemForm
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** What can be done with a book or an audiobook like with other titles, besides reading it or listening to it. */
data class BookOptions(
    /** Null when it can't be rated. */
    val rating: PersonalRating? = null,
    /** Null takes the rating back. */
    val onRate: (Int?) -> Unit = {},
    /** Null for those who can't change the library, who also can't edit it. */
    val onRefresh: (() -> Unit)? = null,
    val onReportProblem: () -> Unit = {},
    /** Shown while a problem is reported. */
    val problemForm: ProblemFormModel? = null,
    val feedback: CommandFeedback? = null,
    val onFeedbackShown: () -> Unit = {},
)

/** @param rating null for podcasts, whose details come from their feed. */
@Composable
internal fun produceBookOptions(
    client: AnyStreamClient,
    bookId: MetadataId,
    rating: PersonalRating?,
): BookOptions {
    val scope = rememberCoroutineScope()
    var problem by remember(bookId) { mutableStateOf<ProblemTarget?>(null) }
    var feedback by remember(bookId) { mutableStateOf<CommandFeedback?>(null) }
    val canEdit = client.canEditCollections() && rating != null

    fun refresh() {
        scope.launch {
            feedback = try {
                commandFeedback(CommandAction.RefreshMetadata, listOf(client.library.refreshMetadata(bookId, RefreshDepth.SELF_ONLY)))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                commandFeedback(CommandAction.RefreshMetadata, emptyList(), failedRequests = 1)
            }
        }
    }

    fun rate(value: Int?) {
        scope.launch {
            try {
                client.library.setRating(bookId, value)
                client.books.onChanged()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                feedback = CommandFeedback("Couldn't save your rating", "Check your connection and try again.", FeedbackLevel.Error)
            }
        }
    }

    return BookOptions(
        rating = rating,
        onRate = ::rate,
        onRefresh = if (canEdit) ::refresh else null,
        onReportProblem = { problem = ProblemTarget(bookId) },
        problemForm = produceProblemForm(client, problem, onDismiss = { problem = null }),
        feedback = feedback,
        onFeedbackShown = { feedback = null },
    )
}
