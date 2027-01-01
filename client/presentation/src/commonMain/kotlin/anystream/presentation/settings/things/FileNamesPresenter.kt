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
package anystream.presentation.settings.things

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.ColonStyle
import anystream.models.DirectoryId
import anystream.models.EpisodeStyle
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.api.FileNameIssue
import anystream.models.api.FileNamePatternField
import anystream.models.api.FileNamePatterns
import anystream.models.api.FileNamePreviewBody
import anystream.models.api.FileNamePreviewResponse
import anystream.models.api.LibraryImportInfo
import anystream.models.api.LibraryImportSettings
import anystream.models.api.LibraryImportsResponse
import anystream.models.api.SettingCondition
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingOption
import anystream.models.api.SettingProblem
import anystream.models.api.SettingProblemReason
import anystream.models.api.SettingRejection
import anystream.models.api.SettingValue
import anystream.presentation.server.default
import anystream.presentation.server.fileNamePlaceholders
import anystream.presentation.server.furtherFieldsOf
import anystream.presentation.server.get
import anystream.presentation.server.label
import anystream.presentation.server.mainFieldsOf
import anystream.presentation.server.message
import anystream.presentation.server.with
import anystream.presentation.settings.pages.FileNameField
import anystream.presentation.settings.pages.FormField
import anystream.presentation.settings.pages.FormSection
import anystream.presentation.settings.pages.FormValues
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.SettingFormPresenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val GONE = "This library no longer exists."

private const val NAMES = "names"
private const val PRESET = "preset"
private const val CUSTOM = "custom"
private const val FOLDER = "folder"
private const val COLONS = "colons"
private const val EPISODES = "episodes"
private const val STOP = "stop"

private const val FOLDER_TEXT = "Titles that are already in the library stay in their folder."
private const val COLONS_TEXT = "Not all systems allow them in file names."

private val PREVIEW_DELAY = 300.milliseconds

/** How files get into the library is found out after saving. */
private val CHECK_TIME = 3.seconds

private val FileNamePatternField.id: String get() = "pattern.$name"

/** What becomes of "Mission: Impossible". */
private val ColonStyle.example: String
    get() = when (this) {
        ColonStyle.SMART -> "Mission - Impossible"
        ColonStyle.DELETE -> "Mission Impossible"
        ColonStyle.DASH -> "Mission- Impossible"
        ColonStyle.SPACE_DASH -> "Mission - Impossible"
        ColonStyle.SPACE_DASH_SPACE -> "Mission -  Impossible"
    }

private val colonField = choiceField(
    id = COLONS,
    title = "Colons in titles",
    help = COLONS_TEXT,
    options = ColonStyle.entries.sortedByDescending { it == ColonStyle.SMART }.map { SettingOption(it.name, it.label) },
    examples = ColonStyle.entries.associate { it.name to it.example },
)
private val episodeField = choiceField(
    id = EPISODES,
    title = "Files with several episodes",
    options = EpisodeStyle.entries
        .sortedByDescending { it == EpisodeStyle.PREFIXED_RANGE }
        .map { SettingOption(it.name, it.label) },
)

private fun LibraryImportInfo.folderField() =
    choiceField(FOLDER, "Folder for new titles", folders.map { SettingOption(it.id.value, it.path) }, FOLDER_TEXT)

private fun fieldsOf(kind: MediaKind): List<FileNamePatternField> = mainFieldsOf(kind) + furtherFieldsOf(kind)

private class LoadedFileNames(
    val response: LibraryImportsResponse,
    /** The path of a file by library, for those that are set up. */
    val examples: Map<LibraryId, String>,
) {
    fun presetsOf(kind: MediaKind): List<FileNamePatterns> =
        response.presets.filter { it.mediaKind == kind && it.preset != null }.map { it.patterns }
}

/** What the server says about patterns that aren't saved yet. */
private class PreviewAnswer(
    val patterns: FileNamePatterns,
    val response: FileNamePreviewResponse,
)

/** How the files of finished downloads are named. Nothing is added to a library without it. */
@ContributesIntoMap(AppScope::class)
@ThingKindKey(ThingKind.FILE_NAMES)
@SingleIn(AppScope::class)
@Inject
class FileNamesPresenter(
    private val client: AnyStreamClient,
    private val forms: SettingFormPresenter,
) : ThingsPresenter {
    @Composable
    override fun model(props: ThingsProps): ThingsModel {
        val state = rememberThings(props, GONE, ::load)
        var saves by remember { mutableIntStateOf(0) }
        LaunchedEffect(saves) {
            if (saves == 0) return@LaunchedEffect
            delay(CHECK_TIME)
            state.reload()
        }
        val loaded = state.content
        val info = loaded?.response?.libraries?.find { it.libraryId.value == props.openId }
        state.CloseWhenMissing(props, isKnown = info != null, GONE)
        return state.toModel(
            props = props,
            items = loaded?.let { all -> all.response.libraries.map { state.item(it, all) } },
            emptyTitle = "No libraries",
            emptyText = "Add a library for movies or shows first.",
            add = null,
            open = if (info == null) {
                null
            } else {
                val form = produceForm(props, state, loaded, info) { saves += 1 }
                state.page(props, loaded, info, form).withRenameAction(client, info.libraryId, info.mediaKind, "Preview existing files")
            },
        )
    }

    private suspend fun load(): LoadedFileNames {
        val response = client.acquisitions.getLibraryImports()
        val examples = response.libraries.mapNotNull { info ->
            val patterns = info.settings?.patterns ?: return@mapNotNull null
            info.libraryId to (preview(info, patterns)?.filePath ?: patterns.file)
        }
        return LoadedFileNames(response, examples.toMap())
    }

    /** Null when it isn't known, which only the examples need. */
    private suspend fun preview(
        info: LibraryImportInfo,
        patterns: FileNamePatterns,
    ): FileNamePreviewResponse? =
        try {
            client.acquisitions.previewNames(FileNamePreviewBody(info.libraryId, info.mediaKind, patterns))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }

    private fun ThingsState<LoadedFileNames>.item(
        info: LibraryImportInfo,
        loaded: LoadedFileNames,
    ) = ThingItem(
        id = info.libraryId.value,
        title = info.name,
        text = info.status(loaded),
        state = when {
            info.settings == null -> ThingState.OFF
            info.warning != null -> ThingState.WARNING
            else -> ThingState.NORMAL
        },
        icon = "file-earmark-text",
        actions = listOfNotNull(stop(info)),
    )

    private fun LibraryImportInfo.status(loaded: LoadedFileNames): String =
        if (settings == null) "Not set up, so nothing is added to it" else loaded.examples[libraryId] ?: settings?.patterns?.file.orEmpty()

    private fun ThingsState<LoadedFileNames>.page(
        props: ThingsProps,
        loaded: LoadedFileNames,
        info: LibraryImportInfo,
        form: SettingFormModel?,
    ): ThingPage {
        val stop = stop(info)
        val patterns = info.settings?.patterns
        val folder = info.settings?.directoryId ?: info.folders.firstOrNull()?.id
        val names = topicRow(NAMES, "File names", patterns?.let { loaded.presetLabel(info.mediaKind, it) } ?: "Not set up")
        val folders = topicRow(FOLDER, "Folder for new titles", info.folders.find { it.id == folder }?.path, FOLDER_TEXT)
        val further = patterns?.let {
            listOfNotNull(
                topicRow(COLONS, "Colons in titles", (it.colonStyle ?: ColonStyle.SMART).label, COLONS_TEXT),
                topicRow(EPISODES, "Files with several episodes", (it.episodeStyle ?: EpisodeStyle.PREFIXED_RANGE).label)
                    .takeIf { info.mediaKind != MediaKind.MOVIE },
            )
        }
        val rows = listOfNotNull(names, folders.takeIf { patterns != null && info.folders.size > 1 })
        val groups = listOfNotNull(ThingGroup(null, null, rows), stop?.let { dangerGroup(it) })
        return ThingPage(
            id = info.libraryId.value,
            title = info.name,
            text = info.status(loaded),
            icon = "file-earmark-text",
            warning = info.warning,
            groups = if (props.isOneForm) emptyList() else groups,
            advanced = if (props.isOneForm || further == null) emptyList() else listOf(ThingGroup(null, null, further)),
            form = form,
            question = question,
            actions = listOfNotNull(stop),
        )
    }

    /** Null when nothing is added to the library anyway. */
    private fun ThingsState<LoadedFileNames>.stop(info: LibraryImportInfo): ThingAction? {
        if (info.settings == null) return null
        return ThingAction(STOP, "Stop adding downloads", icon = "x-circle", isDangerous = true) {
            ask("Stop adding downloads to ${info.name}?", "Finished downloads then stay in the download folder.", "Stop") {
                client.acquisitions.deleteLibraryImport(info.libraryId)
                close("Downloads are no longer added to ${info.name}")
            }
        }
    }

    // Form

    @Composable
    private fun produceForm(
        props: ThingsProps,
        state: ThingsState<LoadedFileNames>,
        loaded: LoadedFileNames,
        info: LibraryImportInfo,
        onFinish: () -> Unit,
    ): SettingFormModel? {
        val topic = (if (props.isOneForm) "all" else state.topic) ?: return null
        val kind = info.mediaKind
        val presets = loaded.presetsOf(kind)
        val saved = info.settings?.patterns ?: presets.firstOrNull() ?: FileNamePatterns(titleFolder = "", file = "")
        val examples = remember(props.openId) { mutableStateMapOf<Int, String>() }
        var answer by remember(props.openId) { mutableStateOf<PreviewAnswer?>(null) }
        val hasNames = topic == NAMES || topic == "all"
        val names = if (hasNames) presetField(loaded, kind, examples) + patternFields(kind, answer) else emptyList()
        val folder = listOfNotNull(info.folderField().takeIf { info.folders.size > 1 })
        val fields = when (topic) {
            "all" -> names + folder + colonField + listOfNotNull(episodeField.takeIf { kind != MediaKind.MOVIE })

            // Everything that a library needs is asked at once.
            NAMES -> if (info.settings == null) names + folder else names

            FOLDER -> folder

            COLONS -> listOf(colonField)

            EPISODES -> listOf(episodeField)

            else -> return null
        }
        val values = info.toValues(saved, presets)
        val form = forms
            .thingForm(
                props = props,
                state = state,
                id = topic,
                title = if (topic == NAMES) "File names" else fields.singleOrNull()?.field?.title ?: info.name,
                fields = fields,
                values = values,
                isNew = info.settings == null,
            ) { changes ->
                state.saveForm(GONE, changes.changedField) {
                    save(info, FormValues(fields, values, changes), saved, presets).also { if (it == null) onFinish() }
                }
            }.copy(
                sections = listOf(FormSection("Advanced", listOf(COLONS, EPISODES), isAdvanced = true)).takeIf { topic == "all" }.orEmpty(),
            )
        if (!hasNames) return form
        val colons = form.present(COLONS)
        val episodes = form.present(EPISODES)

        fun FileNamePatterns.styled() =
            with(
                colonStyle = ColonStyle.entries.find { it.name == colons } ?: saved.colonStyle,
                episodeStyle = EpisodeStyle.entries.find { it.name == episodes } ?: saved.episodeStyle,
            )
        LaunchedEffect(colons, episodes, presets) {
            presets.forEachIndexed { index, patterns -> preview(info, patterns.styled())?.filePath?.let { examples[index] = it } }
        }
        val entered = if (form.present(PRESET) == CUSTOM) {
            fieldsOf(kind).fold(saved.styled()) { all, field -> all.with(field, form.present(field.id).orEmpty().trim()) }
        } else {
            null
        }
        LaunchedEffect(entered) {
            if (entered == null) return@LaunchedEffect
            delay(PREVIEW_DELAY)
            answer = preview(info, entered)?.let { PreviewAnswer(entered, it) }
        }
        return form
    }

    private fun presetField(
        loaded: LoadedFileNames,
        kind: MediaKind,
        examples: Map<Int, String>,
    ): List<FormField> {
        val presets = loaded.presetsOf(kind)
        val options = presets.mapIndexed { index, patterns -> SettingOption("$index", loaded.presetLabel(kind, patterns)) }
        val field = choiceField(
            id = PRESET,
            title = "File names",
            options = options + SettingOption(CUSTOM, CUSTOM_LABEL),
            examples = presets.indices.mapNotNull { index -> examples[index]?.let { "$index" to it } }.toMap(),
        )
        return listOf(field)
    }

    private fun patternFields(
        kind: MediaKind,
        answer: PreviewAnswer?,
    ): List<FormField> =
        fieldsOf(kind).map { field ->
            val usual = field.default
            FileNameField(
                field = SettingField(
                    id = field.id,
                    type = SettingFieldType.TEXT,
                    title = field.label(kind),
                    example = usual,
                    shownIf = SettingCondition(PRESET, CUSTOM),
                ),
                placeholders = fileNamePlaceholders(kind),
                example = answer
                    ?.response
                    ?.examples
                    ?.find { it.field == field }
                    ?.path,
                error = answer
                    ?.response
                    ?.issues
                    ?.find { it.field == field }
                    ?.message(kind, answer.patterns[field]),
                isRequired = usual == null,
            )
        }

    private suspend fun save(
        info: LibraryImportInfo,
        values: FormValues,
        saved: FileNamePatterns,
        presets: List<FileNamePatterns>,
    ): SettingRejection? {
        val kind = info.mediaKind
        val chosen = values.text(PRESET)
        val names = when {
            !values.isKnown(PRESET) -> saved
            chosen == CUSTOM -> fieldsOf(kind).fold(saved) { all, field -> all.with(field, values.text(field.id).trim()) }
            else -> chosen.toIntOrNull()?.let(presets::getOrNull) ?: saved
        }
        val patterns = names.with(
            colonStyle = if (values.isChanged(COLONS)) ColonStyle.entries.find { it.name == values.text(COLONS) } else saved.colonStyle,
            episodeStyle = if (values.isChanged(EPISODES)) {
                EpisodeStyle.entries.find { it.name == values.text(EPISODES) }
            } else {
                saved.episodeStyle
            },
        )
        val directoryId = if (values.isChanged(FOLDER)) DirectoryId(values.text(FOLDER)) else info.settings?.directoryId
        val refusal = client.acquisitions.saveLibraryImport(info.libraryId, LibraryImportSettings(patterns, directoryId)) ?: return null
        return refusal.toRejection(kind, patterns, isCustom = chosen == CUSTOM)
    }

    /** Without the fields the reason is at the end of the form. */
    private fun FileNamePreviewResponse.toRejection(
        kind: MediaKind,
        patterns: FileNamePatterns,
        isCustom: Boolean,
    ): SettingRejection {
        fun FileNameIssue.toText(): String = message(kind, field?.let(patterns::get).orEmpty())
        val problems = issues.distinctBy { it.field }.map { issue ->
            val field = issue.field
            if (field != null && isCustom) {
                SettingProblem(field.id, SettingProblemReason.INVALID, issue.toText())
            } else {
                val text = listOfNotNull(field?.label(kind), issue.toText()).joinToString(": ")
                SettingProblem("", SettingProblemReason.INVALID, text)
            }
        }
        return SettingRejection(problems)
    }
}

private const val CUSTOM_LABEL = "Custom"

private fun FormValues.isKnown(id: String): Boolean = id in all

private val FileNamePreviewResponse.filePath: String? get() = examples.find { it.field == FileNamePatternField.FILE }?.path

/** The styles are chosen on their own. */
private fun FileNamePatterns.hasSameNames(other: FileNamePatterns): Boolean = FileNamePatternField.entries.all { this[it] == other[it] }

private fun LoadedFileNames.presetLabel(
    kind: MediaKind,
    patterns: FileNamePatterns,
): String =
    response.presets
        .find { it.mediaKind == kind && it.patterns.hasSameNames(patterns) }
        ?.preset
        .label ?: CUSTOM_LABEL

private fun LibraryImportInfo.toValues(
    saved: FileNamePatterns,
    presets: List<FileNamePatterns>,
): Map<String, SettingValue> {
    val preset = presets.indexOfFirst { it.hasSameNames(saved) }
    return fieldsOf(mediaKind).associate { it.id to valueOf(saved[it]) } + mapOf(
        PRESET to valueOf(if (preset < 0) CUSTOM else "$preset"),
        FOLDER to valueOf((settings?.directoryId ?: folders.firstOrNull()?.id)?.value.orEmpty()),
        COLONS to valueOf((saved.colonStyle ?: ColonStyle.SMART).name),
        EPISODES to valueOf((saved.episodeStyle ?: EpisodeStyle.PREFIXED_RANGE).name),
    )
}

/** Why files don't get into it from a client. */
private val LibraryImportInfo.warning: String?
    get() {
        if (settings == null) return null
        return checks.values
            .flatten()
            .filter { it.transfer == null }
            .mapNotNull { check -> check.problem?.let { "${check.path}: $it" } }
            .distinct()
            .joinToString(" ")
            .ifEmpty { null }
    }
