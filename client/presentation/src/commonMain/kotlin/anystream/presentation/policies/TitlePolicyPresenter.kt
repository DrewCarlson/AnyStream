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
package anystream.presentation.policies

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.TitlePolicy
import anystream.presentation.core.Presenter
import anystream.presentation.server.ServerContent
import anystream.presentation.settings.pages.startToFinish
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException

data class TitlePolicyProps(
    /** Of a movie or show, not of a season or episode. */
    val metadataId: MetadataId,
    /** After something was saved, as releases are chosen in another way then. */
    val onChanged: () -> Unit = {},
)

class TitlePolicyModel(
    /** "As recognized", "Anime" and "Not anime". */
    val animeOptions: List<PolicyOptionModel>,
    val replacesOwnFiles: Boolean,
    val onReplaceOwnFiles: (Boolean) -> Unit,
    val isSaving: Boolean,
    /** Why the last change wasn't saved. */
    val error: String?,
) {
    val animeTitle: String get() = "Anime"
    val animeHelp: String get() = "Anime has its own policy."
    val ownFilesTitle: String get() = "Replace files from before"
    val ownFilesHelp: String
        get() = "Also replaces files AnyStream didn't download when there is a better release. They go to the recycle bin."
}

/**
 * What a person can decide about a single movie or show. Null as long as it isn't loaded, when the title isn't wanted, on older
 * servers and for users who don't manage downloads, so nothing is shown then.
 */
@SingleIn(AppScope::class)
@Inject
class TitlePolicyPresenter(
    private val client: AnyStreamClient,
) : Presenter<TitlePolicyProps, TitlePolicyModel?> {
    private class Loaded(
        val policy: TitlePolicy?,
    )

    @Composable
    override fun model(props: TitlePolicyProps): TitlePolicyModel? {
        val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
        if (!Permission.check(Permission.ManageTorrents, permissions.orEmpty())) return null
        return key(props.metadataId) { titleModel(props) }
    }

    @Composable
    private fun titleModel(props: TitlePolicyProps): TitlePolicyModel? {
        val scope = rememberCoroutineScope()
        val content = remember { ServerContent { Loaded(client.policies.getTitle(props.metadataId)) } }
        LaunchedEffect(content) { content.load() }
        var saving by remember { mutableStateOf<TitlePolicy?>(null) }
        var error by remember { mutableStateOf<String?>(null) }
        val saved = content.value?.policy ?: return null
        val shown = saving ?: saved

        // Somebody else can have changed the rest since the page was opened.
        fun save(change: (TitlePolicy) -> TitlePolicy) {
            if (saving != null || change(saved) == saved) return
            saving = change(saved)
            error = null
            scope.startToFinish {
                try {
                    val policy = change(client.policies.getTitle(props.metadataId) ?: saved)
                    client.policies.updateTitle(props.metadataId, policy)
                    content.replace(Loaded(policy))
                    props.onChanged()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    error = e.policyProblem("Couldn't save this")
                } finally {
                    saving = null
                }
            }
        }

        fun option(
            isAnime: Boolean?,
            name: String,
        ) = PolicyOptionModel(isAnime?.toString().orEmpty(), name, isSelected = shown.isAnime == isAnime) {
            save { TitlePolicy(it.isAnimeByMetadata, isAnime, it.replacesOwnFiles) }
        }
        return TitlePolicyModel(
            animeOptions = listOf(
                option(null, if (saved.isAnimeByMetadata) "As recognized (anime)" else "As recognized (not anime)"),
                option(true, "Anime"),
                option(false, "Not anime"),
            ),
            replacesOwnFiles = shown.replacesOwnFiles,
            onReplaceOwnFiles = { isOn -> save { TitlePolicy(it.isAnimeByMetadata, it.isAnime, isOn) } },
            isSaving = saving != null,
            error = error,
        )
    }
}
