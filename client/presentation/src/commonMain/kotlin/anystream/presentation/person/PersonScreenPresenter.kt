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
package anystream.presentation.person

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.models.CreditJob
import anystream.models.Movie
import anystream.models.TagId
import anystream.models.TvShow
import anystream.models.api.PersonResponse
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.media.TitleModel
import anystream.presentation.media.WatchedChanges
import anystream.presentation.media.applyTo
import anystream.presentation.media.label
import anystream.presentation.media.toTitle
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.call.NoTransformationFoundException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException

data class PersonScreenProps(
    val personId: TagId,
    val changes: WatchedChanges,
    val lastLoaded: LastLoaded = LastLoaded(),
)

@SingleIn(AppScope::class)
@Inject
class PersonScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<PersonScreenProps, PersonScreenModel> {
    private data class Content(
        /** Null when loading failed. */
        val model: PersonScreenModel?,
        val revision: Int,
    )

    @Composable
    override fun model(props: PersonScreenProps): PersonScreenModel {
        var retryTick by remember { mutableIntStateOf(0) }
        // Changing the person or retrying starts over from Loading.
        return key(props.personId, retryTick) { producePersonState(props, onRetry = { retryTick += 1 }) }
    }

    @Composable
    private fun producePersonState(
        props: PersonScreenProps,
        onRetry: () -> Unit,
    ): PersonScreenModel {
        val changes = props.changes
        var isUpToDate by remember { mutableStateOf(false) }
        val content by produceState(props.lastLoaded.content as? Content, changes.settledRevision) {
            val revision = changes.revision
            val model = load(props.personId)
            if (model is PersonScreenModel.Loaded || !isUpToDate) {
                isUpToDate = model is PersonScreenModel.Loaded
                value = Content(model, revision)
                props.lastLoaded.content = value.takeIf { isUpToDate }
            }
        }
        val (model, revision) = content ?: return PersonScreenModel.Loading
        return when (model) {
            is PersonScreenModel.Loaded -> model.copy(userStates = changes.since(revision).applyTo(model.userStates))
            null -> PersonScreenModel.LoadingFailed(onRetry)
            else -> model
        }
    }

    private suspend fun load(personId: TagId): PersonScreenModel? =
        try {
            client.library.getPerson(personId).toModel()
        } catch (e: CancellationException) {
            throw e
        } catch (_: NoTransformationFoundException) {
            // Older servers answer unknown paths with the web client.
            PersonScreenModel.NotFound
        } catch (e: Throwable) {
            PersonScreenModel.NotFound.takeIf {
                (e as? AnyStreamClientException)?.response?.status == HttpStatusCode.NotFound
            }
        }
}

private fun PersonResponse.toModel(): PersonScreenModel.Loaded {
    fun TitleModel.withRole(): PersonTitleModel {
        val roles = characters[id].orEmpty() + jobs[id].orEmpty().map(CreditJob::label)
        return PersonTitleModel(this, roles.filter(String::isNotBlank).distinct().joinToString())
    }

    return PersonScreenModel.Loaded(
        person = person,
        movies = movies.map(Movie::toTitle).map { it.withRole() },
        tvShows = tvShows.map(TvShow::toTitle).map { it.withRole() },
        userStates = userStates,
    )
}
