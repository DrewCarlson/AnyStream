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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MonitoringRule
import anystream.models.QualityProfileId
import anystream.models.api.AddWantedBody
import anystream.models.api.DownloadLibrary
import anystream.models.api.QualityProfileInfo
import anystream.models.api.SearchWantedBody
import anystream.models.api.UpdateWantedBody
import anystream.models.api.WANTED_VERSION_LABEL_LENGTH_MAX
import anystream.models.api.WantedKey
import anystream.models.api.WantedTitleInfo
import anystream.models.api.WantedVersion
import anystream.presentation.core.Presenter
import anystream.presentation.server.acquisitionExplanation
import anystream.presentation.server.text
import anystream.presentation.settings.pages.startToFinish
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException

private const val SEARCH_FAILED = "Added, but the search couldn't start"

/** What is entered for a title. */
sealed interface VersionForm {
    val kind: MediaKind

    /** A title that isn't in a library yet. */
    data class NewTitle(
        override val kind: MediaKind,
        val remoteId: String,
    ) : VersionForm

    /** Another version of a title that has one. */
    data class NewVersion(
        override val kind: MediaKind,
        val wanted: WantedTitleInfo,
    ) : VersionForm

    /** One of [wanted]. */
    data class Change(
        override val kind: MediaKind,
        val wanted: WantedTitleInfo,
        val version: WantedVersion,
    ) : VersionForm
}

data class VersionFormProps(
    val form: VersionForm,
    /** Before [onSaved], when "Search now" was chosen and the movie isn't searched. */
    val onNotSearched: (String) -> Unit = {},
    val onSaved: (WantedTitleInfo) -> Unit,
)

/** A choice between yes and no. */
class VersionSwitch(
    val isOn: Boolean,
    val onChange: (Boolean) -> Unit,
)

/** A choice that isn't shown when there is only one option. */
class VersionChoice<T>(
    val options: List<Pair<T, String>>,
    val selected: T,
    val onSelect: (T) -> Unit,
) {
    val isShown: Boolean get() = options.size > 1
}

class VersionFormModel(
    /** Null until everything is loaded. */
    val library: VersionChoice<LibraryId>?,
    val quality: VersionChoice<QualityProfileId>?,
    /** Which episodes of a show are wanted. */
    val episodes: VersionChoice<MonitoringRule>?,
    /** Whether the server looks for the movie by itself, null for what it can't look for. */
    val monitor: VersionSwitch?,
    /** Whether it looks for it at once. Null when there is nothing to look for or no way to do it. */
    val searchNow: VersionSwitch?,
    /** Tells several versions apart, null as long as there is only one. */
    val name: String?,
    val onNameChange: (String) -> Unit,
    /** What the name is without one. */
    val nameExample: String,
    val hasFailed: Boolean,
    /** Whether there is no library for this kind of title. */
    val hasNoLibrary: Boolean,
    val canSave: Boolean,
    val isSaving: Boolean,
    val error: String?,
    val onSave: () -> Unit,
    val onRetry: () -> Unit,
)

/** Adds a title to a library, or changes what is wanted of it. */
@SingleIn(AppScope::class)
@Inject
class VersionFormPresenter(
    private val client: AnyStreamClient,
) : Presenter<VersionFormProps, VersionFormModel> {
    private class Options(
        val libraries: List<DownloadLibrary>,
        val profiles: List<QualityProfileInfo>,
        val canSearch: Boolean,
    )

    @Composable
    override fun model(props: VersionFormProps): VersionFormModel {
        val form = props.form
        val present = (form as? VersionForm.Change)?.version
        val isNewMovie = form.kind == MediaKind.MOVIE && form is VersionForm.NewTitle
        val scope = rememberCoroutineScope()
        var options by remember { mutableStateOf<Options?>(null) }
        var hasFailed by remember { mutableStateOf(false) }
        var loads by remember { mutableIntStateOf(0) }
        LaunchedEffect(loads) {
            hasFailed = false
            try {
                val libraries = client.acquisitions.getLibraries().filter { it.mediaKind == form.kind }
                options = Options(libraries, client.acquisitions.getQualityProfiles(), canSearch = isNewMovie && client.canSearch())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                hasFailed = true
            }
        }
        var libraryId by remember { mutableStateOf(present?.libraryId) }
        var profileId by remember { mutableStateOf(present?.qualityProfileId) }
        var rule by remember { mutableStateOf(MonitoringRule.ALL) }
        var name by remember { mutableStateOf(present?.label.orEmpty()) }
        // Changing a version keeps it as it is, and another version is mostly wanted for the same reason as the first one.
        var isMonitored by remember {
            mutableStateOf(
                isNewMovie || present?.isMonitored ?: (form as? VersionForm.NewVersion)
                    ?.wanted
                    ?.versions
                    .orEmpty()
                    .any { it.isMonitored },
            )
        }
        var searchesNow by remember { mutableStateOf(isNewMovie) }
        var isSaving by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }

        val canSearch = options?.canSearch == true
        val libraries = options?.libraries.orEmpty()
        val profiles = options?.profiles.orEmpty()
        val library = libraries.find { it.id == libraryId } ?: libraries.firstOrNull()
        val profile = profiles.find { it.id == profileId } ?: profiles.suggested(form)
        val hasName = when (form) {
            is VersionForm.NewTitle -> false
            is VersionForm.NewVersion -> true
            is VersionForm.Change -> form.wanted.versions.size > 1
        }

        fun save() {
            if (isSaving || library == null) return
            isSaving = true
            error = null
            val label = name.trim().ifEmpty { null } ?: profile?.name?.takeIf { form is VersionForm.NewVersion }
            val version = WantedVersion(
                id = present?.id,
                libraryId = library.id,
                // Another library has other folders.
                directoryId = present?.directoryId?.takeIf { library.id == present.libraryId },
                folder = present?.folder?.takeIf { library.id == present.libraryId },
                qualityProfileId = profile?.id,
                label = if (hasName) label else present?.label,
                isMonitored = isMonitored,
            )
            scope.startToFinish {
                try {
                    val saved = client.save(form, version, rule)
                    if (canSearch && searchesNow) client.searchNow(saved, library.id)?.let(props.onNotSearched)
                    props.onSaved(saved)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    error = e.acquisitionExplanation()
                } finally {
                    isSaving = false
                }
            }
        }
        return VersionFormModel(
            library = library?.let { VersionChoice(libraries.map { it.id to it.name }, it.id) { id -> libraryId = id } },
            quality = profile?.let { VersionChoice(profiles.map { it.id to it.name }, it.id) { id -> profileId = id } },
            episodes = if (form is VersionForm.NewTitle && form.kind == MediaKind.TV) {
                VersionChoice(MonitoringRule.entries.map { it to it.label }, rule) { rule = it }
            } else {
                null
            },
            monitor = if (form.kind == MediaKind.MOVIE) VersionSwitch(isMonitored) { isMonitored = it } else null,
            searchNow = if (canSearch) VersionSwitch(searchesNow) { searchesNow = it } else null,
            name = name.takeIf { hasName },
            onNameChange = { name = it.take(WANTED_VERSION_LABEL_LENGTH_MAX) },
            nameExample = profile?.name.orEmpty(),
            hasFailed = hasFailed,
            hasNoLibrary = options != null && libraries.isEmpty(),
            canSave = library != null && !isSaving,
            isSaving = isSaving,
            error = error,
            onSave = ::save,
            onRetry = { loads += 1 },
        )
    }

    /** Without a site or client, nothing would come of it. When nobody knows, trying it tells. */
    private suspend fun AnyStreamClient.canSearch(): Boolean =
        try {
            automation.get().run { hasProviders && hasClients }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            true
        }

    /**
     * The movie is added in any case, so a search that doesn't start isn't an error.
     *
     * @return why it isn't searched, null when it is.
     */
    private suspend fun AnyStreamClient.searchNow(
        saved: WantedTitleInfo,
        libraryId: LibraryId,
    ): String? {
        val id = saved.versions.find { it.libraryId == libraryId }?.id ?: return SEARCH_FAILED
        return try {
            val answer = acquisitions.searchWanted(SearchWantedBody(listOf(WantedKey(id, saved.metadataId))))
            answer.leftOut.firstOrNull()?.let { "Added, but not searched: ${it.text}" }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Its page offers it again.
            SEARCH_FAILED
        }
    }

    private suspend fun AnyStreamClient.save(
        form: VersionForm,
        version: WantedVersion,
        rule: MonitoringRule,
    ): WantedTitleInfo =
        when (form) {
            is VersionForm.NewTitle -> {
                acquisitions.addWanted(AddWantedBody(form.remoteId, version, rule = rule.takeIf { form.kind == MediaKind.TV }))
            }

            is VersionForm.NewVersion -> {
                acquisitions.updateWanted(form.wanted.metadataId, form.wanted.with(form.wanted.versions + version))
            }

            is VersionForm.Change -> {
                val versions = form.wanted.versions.map { if (it.id == version.id) version else it }
                acquisitions.updateWanted(form.wanted.metadataId, form.wanted.with(versions))
            }
        }
}

val MonitoringRule.label: String
    get() = when (this) {
        MonitoringRule.ALL -> "All episodes"
        MonitoringRule.NEW -> "New episodes"
        MonitoringRule.NONE -> "None"
    }

/** Nobody needs another version with the quality of the first one. */
private fun List<QualityProfileInfo>.suggested(form: VersionForm): QualityProfileInfo? {
    val default = find { it.isDefault } ?: firstOrNull()
    if (form !is VersionForm.NewVersion) return default
    val used = form.wanted.versions
        .mapNotNull { it.qualityProfileId ?: default?.id }
        .toSet()
    return default?.takeIf { it.id !in used } ?: find { it.id !in used } ?: default
}

internal fun WantedVersion.monitored(isMonitored: Boolean): WantedVersion =
    WantedVersion(id, libraryId, directoryId, folder, qualityProfileId, label, isMonitored)

/** Everything else stays as it is. */
fun WantedTitleInfo.with(versions: List<WantedVersion>): UpdateWantedBody =
    UpdateWantedBody(
        availability = availability,
        rule = rule,
        numbering = numbering,
        versions = versions,
    )
