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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.util.CommandAction
import anystream.client.util.CommandFeedback
import anystream.client.util.commandFeedback
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.RefreshDepth
import anystream.presentation.collection.canEditCollections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** A title that a user may want to correct. */
data class ManagedTitle(
    val id: MetadataId,
    val type: MediaType,
    val title: String,
    /** The author or artist. */
    val creator: String = "",
)

/** What those who manage the collection can do with a title. */
data class ManagementModel(
    /** Empty for everybody else. */
    val actions: List<ManagementAction> = emptyList(),
    val onAction: (ManagedTitle, ManagementAction) -> Unit = { _, _ -> },
    val editing: EditDetailsModel? = null,
    val matching: MatchFinderModel? = null,
    val artwork: ArtworkModel? = null,
    val feedback: CommandFeedback? = null,
    val onFeedbackShown: () -> Unit = {},
) {
    fun actionsFor(type: MediaType): List<ManagementAction> = actions.filter { it.fits(type) }
}

enum class ManagementAction(
    val label: String,
) {
    EDIT("Edit details"),
    ARTWORK("Change artwork"),
    MATCH("Fix match"),
    REFRESH("Refresh metadata"),
    ;

    internal fun fits(type: MediaType): Boolean =
        when (this) {
            EDIT -> true

            // They are shown with the cover of their album.
            ARTWORK -> type != MediaType.MUSIC_TRACK

            MATCH -> type.matchKind != null

            // A track is only known with its album. Movies and shows have an entry of their own.
            REFRESH -> type.matchKind != null
        }
}

internal val MediaType.matchKind: MatchKind?
    get() = when (this) {
        MediaType.BOOK, MediaType.AUDIOBOOK -> MatchKind.BOOK
        MediaType.MUSIC_ALBUM -> MatchKind.ALBUM
        MediaType.MUSIC_ARTIST -> MatchKind.ARTIST
        else -> null
    }

/** @param onChange when a title has other details, the server also tells it to all clients. */
@Composable
internal fun produceManagement(
    client: AnyStreamClient,
    onChange: () -> Unit = {},
): ManagementModel {
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf<Pair<ManagedTitle, ManagementAction>?>(null) }
    var feedback by remember { mutableStateOf<CommandFeedback?>(null) }
    if (!client.canEditCollections()) return ManagementModel()

    fun refresh(id: MetadataId) {
        scope.launch {
            feedback = try {
                commandFeedback(CommandAction.RefreshMetadata, listOf(client.library.refreshMetadata(id, RefreshDepth.SELF_ONLY)))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                commandFeedback(CommandAction.RefreshMetadata, emptyList(), failedRequests = 1)
            }
        }
    }

    val (title, action) = open ?: (null to null)
    val dismiss = { open = null }
    val kind = title?.type?.matchKind
    return ManagementModel(
        actions = ManagementAction.entries,
        onAction = { chosen, next -> if (next == ManagementAction.REFRESH) refresh(chosen.id) else open = chosen to next },
        editing = if (title != null && action == ManagementAction.EDIT) produceEditDetails(client, title.id, onChange, dismiss) else null,
        matching = if (title != null && kind != null && action == ManagementAction.MATCH) {
            produceMatchFinder(client, title.id, kind, title.title, title.creator, onChange, dismiss)
        } else {
            null
        },
        artwork = if (title != null && action == ManagementAction.ARTWORK) {
            produceArtwork(client, title.id, title.type, onChange, dismiss)
        } else {
            null
        },
        feedback = feedback,
        onFeedbackShown = { feedback = null },
    )
}
