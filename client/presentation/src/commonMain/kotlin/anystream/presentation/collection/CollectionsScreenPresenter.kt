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
package anystream.presentation.collection

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.LibraryId
import anystream.models.MediaCollection
import anystream.models.Permission
import anystream.models.api.CollectionBody
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.call.NoTransformationFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

data class CollectionsScreenProps(
    val libraryId: LibraryId,
    val lastLoaded: LastLoaded = LastLoaded(),
)

private class LoadedCollections(
    val collections: List<MediaCollection>,
)

@SingleIn(AppScope::class)
@Inject
class CollectionsScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<CollectionsScreenProps, CollectionsScreenModel> {
    @Composable
    override fun model(props: CollectionsScreenProps): CollectionsScreenModel = key(props.libraryId) { produceCollections(props) }

    @Composable
    private fun produceCollections(props: CollectionsScreenProps): CollectionsScreenModel {
        val scope = rememberCoroutineScope()
        val canEdit = client.canEditCollections()
        var loads by remember { mutableIntStateOf(0) }
        var failure by remember { mutableStateOf<String?>(null) }
        var message by remember { mutableStateOf<String?>(null) }
        var collections by remember { mutableStateOf((props.lastLoaded.content as? LoadedCollections)?.collections) }
        LaunchedEffect(loads) {
            failure = null
            try {
                val loaded = client.collections.list(props.libraryId)
                collections = loaded
                props.lastLoaded.content = LoadedCollections(loaded)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failure = e.collectionFailure("Couldn't load your collections.")
            }
        }

        fun create(
            name: String,
            description: String,
        ) {
            scope.launch {
                try {
                    val created = client.collections.create(CollectionBody(name, description))
                    collections = collections.orEmpty() + created
                    loads += 1
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    message = "Couldn't create $name."
                }
            }
        }

        val loaded = collections
        val currentFailure = failure
        return when {
            loaded != null -> CollectionsScreenModel.Loaded(
                collections = loaded,
                onCreate = if (canEdit) ::create else null,
                message = message ?: failure,
                onMessageShown = { if (message != null) message = null else failure = null },
            )

            currentFailure != null -> CollectionsScreenModel.LoadingFailed(currentFailure, onRetry = { loads += 1 })

            else -> CollectionsScreenModel.Loading
        }
    }
}

@Composable
internal fun AnyStreamClient.canEditCollections(): Boolean {
    val permissions by user.permissions.collectAsState(null)
    return remember(permissions) { user.hasPermission(Permission.ManageCollection) }
}

/** Older servers answer unknown paths with the web client. */
internal fun Throwable.collectionFailure(message: String): String =
    if (this is NoTransformationFoundException) "Update your server to use collections." else message
