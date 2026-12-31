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
import anystream.client.api.MonitoringPreviewException
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.QualityProfileId
import anystream.models.ReleaseNumbering
import anystream.models.TvSeason
import anystream.models.api.AddWantedBody
import anystream.models.api.DownloadLibrary
import anystream.models.api.MonitoringPreview
import anystream.models.api.PoliciesResponse
import anystream.models.api.PolicyUse
import anystream.models.api.QualityProfileInfo
import anystream.models.api.SearchWantedBody
import anystream.models.api.UpdateWantedBody
import anystream.models.api.WANTED_VERSION_LABEL_LENGTH_MAX
import anystream.models.api.WantedKey
import anystream.models.api.WantedTitleInfo
import anystream.models.api.WantedVersion
import anystream.presentation.core.Presenter
import anystream.presentation.policies.isUsed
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
        /** Of a show, to choose from them. */
        val seasons: List<TvSeason> = emptyList(),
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
    /** Which episodes of a new show are wanted. */
    val episodes: VersionChoice<EpisodeSelection>?,
    /** Null unless they are chosen one by one. */
    val seasons: List<SeasonOption>?,
    /** What becomes of the episodes that have aired already, null when nothing of a show is turned on. */
    val missing: MissingEpisodesModel?,
    /** Of a new show. */
    val numbering: VersionChoice<ReleaseNumbering?>?,
    /** Whether the server looks for it by itself, null for a new show, which has [episodes]. */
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
        /** What new titles of this kind get, null for the default one. */
        val usualProfileId: QualityProfileId?,
        val canSearch: Boolean,
    )

    @Composable
    override fun model(props: VersionFormProps): VersionFormModel {
        val form = props.form
        val present = (form as? VersionForm.Change)?.version
        val isNewMovie = form.kind == MediaKind.MOVIE && form is VersionForm.NewTitle
        val newShow = (form as? VersionForm.NewTitle)?.takeIf { it.kind == MediaKind.TV }
        val scope = rememberCoroutineScope()
        var options by remember { mutableStateOf<Options?>(null) }
        var hasFailed by remember { mutableStateOf(false) }
        var loads by remember { mutableIntStateOf(0) }
        LaunchedEffect(loads) {
            hasFailed = false
            try {
                val libraries = client.acquisitions.getLibraries().filter { it.mediaKind == form.kind }
                val policies = client.findPolicies()
                val used = policies
                    ?.policies
                    .orEmpty()
                    .filter { it.isUsed }
                    .map { it.id }
                val use = if (form.kind == MediaKind.MOVIE) PolicyUse.MOVIES else PolicyUse.SHOWS
                options = Options(
                    libraries = libraries,
                    // The ones that nothing uses are last.
                    profiles = client.acquisitions.getQualityProfiles().sortedBy { it.id !in used },
                    usualProfileId = policies?.assignments?.find { it.use == use }?.policyId,
                    canSearch = isNewMovie && client.canSearch(),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                hasFailed = true
            }
        }
        var libraryId by remember { mutableStateOf(present?.libraryId) }
        var profileId by remember { mutableStateOf(present?.qualityProfileId) }
        var isProfileChosen by remember { mutableStateOf(false) }
        var selection by remember { mutableStateOf(EpisodeSelection.ALL) }
        var seasons by remember { mutableStateOf(emptySet<Int>()) }
        var numbering by remember { mutableStateOf<ReleaseNumbering?>(null) }
        var name by remember { mutableStateOf(present?.label.orEmpty()) }
        // Changing a version keeps it as it is, and another one of a show is mostly wanted for the same reason as the first one. Without
        // it nothing would come of another version of a movie, also when the first one was only requested.
        var isMonitored by remember {
            mutableStateOf(
                (form.kind == MediaKind.MOVIE && present == null) || present?.isMonitored ?: (form as? VersionForm.NewVersion)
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
        val profile = profiles.find { it.id == profileId } ?: profiles.suggested(form, options?.usualProfileId)
        val hasName = when (form) {
            is VersionForm.NewTitle -> false
            is VersionForm.NewVersion -> true
            is VersionForm.Change -> form.wanted.versions.size > 1
        }

        /** The name doesn't matter for what is searched. */
        fun version(
            library: DownloadLibrary,
            label: String?,
        ): WantedVersion =
            WantedVersion(
                id = present?.id,
                libraryId = library.id,
                // Another library has other folders.
                directoryId = present?.directoryId?.takeIf { library.id == present.libraryId },
                folder = present?.folder?.takeIf { library.id == present.libraryId },
                // Only the server knows whether a new show is anime, which can have another one.
                qualityProfileId = profile?.id?.takeIf { form !is VersionForm.NewTitle || isProfileChosen },
                label = label,
                isMonitored = if (newShow != null) selection != EpisodeSelection.NONE else isMonitored,
                isProfileChosen = isProfileChosen,
            )

        fun newShowBody(
            show: VersionForm.NewTitle,
            library: DownloadLibrary,
        ) = AddWantedBody(
            remoteId = show.remoteId,
            version = version(library, label = null),
            rule = selection.rule,
            numbering = numbering,
            seasons = seasons.takeIf { selection == EpisodeSelection.SEASONS },
        )

        // A person who adds a show or another version of it mostly wants all of its episodes.
        val turningOn = rememberTurningOn(includesMissing = form !is VersionForm.Change)
        val request = when {
            library == null || form.kind != MediaKind.TV -> {
                null
            }

            newShow != null -> {
                TurnOnRequest(added = newShowBody(newShow, library).takeIf { selection != EpisodeSelection.NONE })
            }

            // Another quality can replace files that were good enough.
            isMonitored && (present?.isMonitored != true || profileId != present.qualityProfileId) -> {
                TurnOnRequest(present = form.wantedWith(version(library, present?.label)))
            }

            else -> {
                null
            }
        }
        val hasNoSeason = newShow != null && selection == EpisodeSelection.SEASONS && seasons.isEmpty()
        turningOn.Load(request?.takeUnless { it.isEmpty || hasNoSeason }) { asked ->
            if (asked.added != null) {
                client.acquisitions.previewWanted(asked.added)
            } else {
                client.acquisitions.previewUpdate(checkNotNull(form.present).metadataId, checkNotNull(asked.present))
            }
        }

        fun save() {
            if (isSaving || library == null) return
            isSaving = true
            error = null
            val label = name.trim().ifEmpty { null } ?: profile?.name?.takeIf { form is VersionForm.NewVersion }
            scope.startToFinish {
                try {
                    val includesMissing = turningOn.includesMissing
                    val expected = turningOn.expected
                    val saved = if (newShow != null) {
                        client.acquisitions.addWanted(newShowBody(newShow, library).with(includesMissing, expected))
                    } else {
                        client.save(form, version(library, if (hasName) label else present?.label), includesMissing, expected)
                    }
                    if (canSearch && searchesNow) client.searchNow(saved, library.id)?.let(props.onNotSearched)
                    props.onSaved(saved)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: MonitoringPreviewException) {
                    turningOn.show(e.preview)
                    error = PREVIEW_OUTDATED
                } catch (e: Throwable) {
                    error = e.acquisitionExplanation()
                } finally {
                    isSaving = false
                }
            }
        }
        return VersionFormModel(
            library = library?.let { VersionChoice(libraries.map { it.id to it.name }, it.id) { id -> libraryId = id } },
            quality = profile?.let {
                VersionChoice(profiles.map { it.id to it.name }, it.id) { id ->
                    profileId = id
                    isProfileChosen = true
                }
            },
            episodes = newShow?.let { show ->
                val options = EpisodeSelection.entries.filter { it != EpisodeSelection.SEASONS || show.seasons.isNotEmpty() }
                VersionChoice(options.map { it to it.label }, selection) { selection = it }
            },
            seasons = newShow?.takeIf { selection == EpisodeSelection.SEASONS }?.seasons?.toOptions(seasons) { seasons = it },
            missing = turningOn.toModel(),
            numbering = if (newShow == null) null else numberingChoice(numbering) { numbering = it },
            monitor = if (newShow == null) VersionSwitch(isMonitored) { isMonitored = it } else null,
            searchNow = if (canSearch) VersionSwitch(searchesNow) { searchesNow = it } else null,
            name = name.takeIf { hasName },
            onNameChange = { name = it.take(WANTED_VERSION_LABEL_LENGTH_MAX) },
            nameExample = profile?.name.orEmpty(),
            hasFailed = hasFailed,
            hasNoLibrary = options != null && libraries.isEmpty(),
            canSave = library != null && !isSaving && turningOn.isReady && !hasNoSeason,
            isSaving = isSaving,
            error = error,
            onSave = ::save,
            onRetry = { loads += 1 },
        )
    }

    /** Null for older servers. The form also works without it, as it isn't sent unless a person has picked it. */
    private suspend fun AnyStreamClient.findPolicies(): PoliciesResponse? =
        try {
            policies.getAll()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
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

    /** Of a show, see [TurningOn.Load]. Either is null. */
    private data class TurnOnRequest(
        val added: AddWantedBody? = null,
        val present: UpdateWantedBody? = null,
    ) {
        val isEmpty: Boolean get() = added == null && present == null
    }

    private suspend fun AnyStreamClient.save(
        form: VersionForm,
        version: WantedVersion,
        includesMissing: Boolean,
        expected: MonitoringPreview?,
    ): WantedTitleInfo {
        val wanted = form.present ?: return acquisitions.addWanted(AddWantedBody((form as VersionForm.NewTitle).remoteId, version))
        return acquisitions.updateWanted(wanted.metadataId, checkNotNull(form.wantedWith(version)).with(includesMissing, expected))
    }
}

private val VersionForm.present: WantedTitleInfo?
    get() = when (this) {
        is VersionForm.NewTitle -> null
        is VersionForm.NewVersion -> wanted
        is VersionForm.Change -> wanted
    }

/** Everything that is wanted once [version] is saved, null for a new title. */
private fun VersionForm.wantedWith(version: WantedVersion): UpdateWantedBody? =
    when (this) {
        is VersionForm.NewTitle -> null
        is VersionForm.NewVersion -> wanted.with(wanted.versions + version)
        is VersionForm.Change -> wanted.with(wanted.versions.map { if (it.id == version.id) version else it })
    }

private fun AddWantedBody.with(
    includesMissing: Boolean,
    expected: MonitoringPreview?,
): AddWantedBody = AddWantedBody(remoteId, version, availability, rule, numbering, seasons, includesMissing, expected)

private fun UpdateWantedBody.with(
    includesMissing: Boolean,
    expected: MonitoringPreview?,
): UpdateWantedBody = UpdateWantedBody(availability, rule, numbering, versions, includesMissing, keepsChoices, expected)

/**
 * Nobody needs another version with the quality of the first one.
 *
 * @param usualId what new titles of this kind get, null when it isn't known.
 */
private fun List<QualityProfileInfo>.suggested(
    form: VersionForm,
    usualId: QualityProfileId?,
): QualityProfileInfo? {
    val default = find { it.id == usualId } ?: find { it.isDefault } ?: firstOrNull()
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
