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
package anystream.ui.policies

import anystream.models.MetadataId
import anystream.models.WantedVersionId
import anystream.models.api.PolicyMissing
import anystream.models.api.PolicyUse
import anystream.models.api.SettingUnit
import anystream.presentation.policies.EpisodeGroupModel
import anystream.presentation.policies.PolicyAssignmentModel
import anystream.presentation.policies.PolicyChoiceModel
import anystream.presentation.policies.PolicyEditorModel
import anystream.presentation.policies.PolicyExampleModel
import anystream.presentation.policies.PolicyImportance
import anystream.presentation.policies.PolicyItemModel
import anystream.presentation.policies.PolicyListModel
import anystream.presentation.policies.PolicyOfferModel
import anystream.presentation.policies.PolicyOptionModel
import anystream.presentation.policies.PolicyPreviewModel
import anystream.presentation.policies.PolicyReleaseModel
import anystream.presentation.policies.PolicyRowModel
import anystream.presentation.policies.PolicySetupModel
import anystream.presentation.policies.PolicyTextInput
import anystream.presentation.policies.PolicyTimeModel
import anystream.presentation.policies.ReleaseScoreModel
import anystream.presentation.policies.ReleaseScorePartModel
import anystream.presentation.policies.SeasonGroupModel
import anystream.presentation.policies.SeasonGroupsModel
import anystream.presentation.policies.TitlePolicyModel
import anystream.presentation.server.ServerFeedback
import anystream.presentation.settings.things.ThingAction
import anystream.presentation.settings.things.ThingQuestion

private const val SHORT = "Prefers French, then 1080p, then a small file."

internal fun options(
    vararg names: String,
    selected: String? = null,
    help: String? = null,
    onSelect: (String) -> Unit = {},
) = names.map { PolicyOptionModel(it.lowercase(), it, help, it == selected) { onSelect(it) } }

internal fun policyList(
    canChange: Boolean = true,
    isSetupSuggested: Boolean = false,
    error: String? = null,
    onEvent: (String) -> Unit = {},
) = PolicyListModel.Ready(
    assignments = listOf(
        Triple(PolicyUse.MOVIES, "Movies", "Every movie"),
        Triple(PolicyUse.SHOWS, "Shows", "Every show that isn't anime"),
        Triple(PolicyUse.ANIME, "Anime", "Shows and movies marked as anime"),
        Triple(PolicyUse.SECOND_MOVIES, "Second version of movies", "Kept next to the first one"),
        Triple(PolicyUse.SECOND_SHOWS, "Second version of shows", "Kept next to the first one"),
    ).mapIndexed { index, (use, title, help) ->
        PolicyAssignmentModel(
            use = use,
            title = title,
            help = help,
            options = options("Movies", "Shows", "Anime", "None", selected = if (index < 3) title else "None") { onEvent("$title: $it") },
            canChange = canChange,
            isSaving = false,
            error = error.takeIf { index == 1 },
        )
    },
    policies = listOf("Movies" to "Used for movies", "Shows" to "Used for shows", "Phones" to "Not used").map { (name, usage) ->
        PolicyRowModel(
            name.lowercase(),
            name,
            SHORT,
            usage,
            isUsed = usage != "Not used",
            onOpen = { onEvent("open $name") }.takeIf { canChange },
        )
    },
    isSetupSuggested = isSetupSuggested,
    onSetUp = { onEvent("set up") }.takeIf { canChange },
    onAdd = { onEvent("add") }.takeIf { canChange },
    onReload = {},
)

private val languages = listOf(
    "Arabic",
    "Chinese",
    "Czech",
    "Danish",
    "Dutch",
    "German",
    "Greek",
    "Hindi",
    "Italian",
    "Japanese",
    "Korean",
    "Polish",
    "Spanish",
    "Turkish",
)

internal fun policyItem(
    id: Int = 1,
    name: String = "Language",
    type: String = "language",
    importance: PolicyImportance? = PolicyImportance.HIGHEST,
    choices: List<String> = listOf("French", "English"),
    never: List<String> = emptyList(),
    addable: List<String> = languages,
    textInput: String? = null,
    missing: PolicyMissing? = PolicyMissing.REPLACE_LATER,
    error: String? = null,
    onEvent: (String) -> Unit = {},
) = PolicyItemModel(
    id = id,
    type = type,
    name = name,
    help = "The language of the sound. The first one is the best.",
    summary = "French, then English. Replaced later without the first choice",
    points = importance?.points ?: 7,
    importance = importance,
    onImportance = { onEvent("importance ${it.label}") },
    onPoints = { onEvent("points $it") },
    choices = choices.mapIndexed { index, choice ->
        PolicyChoiceModel(
            value = choice,
            name = choice,
            help = null,
            place = index + 1,
            isNever = false,
            onMoveUp = { onEvent("up $choice") }.takeIf { index > 0 },
            onMoveDown = { onEvent("down $choice") }.takeIf { index < choices.lastIndex },
            onNever = { onEvent("never $choice") },
            onRemove = { onEvent("remove $choice") },
        )
    } + never.map { PolicyChoiceModel(it, it, null, null, true, null, null, { onEvent("allow $it") }, { onEvent("remove $it") }) },
    addable = addable.map { PolicyOptionModel(it, it) { onEvent("add $it") } },
    textInput = textInput?.let { PolicyTextInput(it) { text -> onEvent("add $text") } },
    missing = missing,
    onMissing = { onEvent("missing $it") },
    error = error,
    onRemove = { onEvent("remove $name") },
)

private fun score(
    percent: String,
    refused: String? = null,
) = ReleaseScoreModel(
    percentText = percent,
    refused = refused,
    parts = listOf(
        ReleaseScorePartModel("language", "Language", "French + English", "30 of 30", 1f),
        ReleaseScorePartModel("resolution", "Resolution", "1080p", "20 of 20", 1f),
        ReleaseScorePartModel("size", "Size", "1.9 GB", "8 of 10", 0.8f),
        ReleaseScorePartModel("group", "Release group", null, "0 of 5", 0f),
    ),
)

internal val previewModel = PolicyPreviewModel(
    explanation = "FOX wins because it has French sound. LYNX is smaller, but only has English.",
    shortText = "Would pick FOX, 93%",
    titles = options("Winter Bakery", "The Lighthouse", selected = "Winter Bakery"),
    releases = listOf(
        PolicyReleaseModel(
            heading = "FOX",
            name = "Winter.Bakery.S02E05.MULTI.1080p.WEB-DL.DDP5.1.H.264-FOX",
            labels = listOf("1080p WEB-DL", "French + English", "H.264", "5.1", "1.9 GB"),
            score = score("93%"),
            isBest = true,
        ),
        PolicyReleaseModel(
            "LYNX",
            "Winter.Bakery.S02E05.1080p.WEB.H264-LYNX",
            listOf("1080p WEB-DL", "English", "H.264"),
            score("61%"),
            false,
        ),
        PolicyReleaseModel(
            "HERON",
            "Winter.Bakery.S02E05.480p.DVD.XviD-HERON",
            listOf("480p DVD"),
            score("0%", "480p is never taken"),
            false,
        ),
    ),
    isLoading = false,
    hasFailed = false,
    onRetry = {},
)

internal fun policyEditor(
    items: List<PolicyItemModel>? = null,
    isNew: Boolean = false,
    hasChanges: Boolean = false,
    nameError: String? = null,
    error: String? = null,
    addedId: Int? = null,
    offer: PolicyOfferModel? = null,
    question: ThingQuestion? = null,
    onEvent: (String) -> Unit = {},
) = PolicyEditorModel.Ready(
    isNew = isNew,
    title = if (isNew) "New policy" else "Shows",
    text = "Used for shows",
    notice = null,
    name = if (isNew) "" else "Shows",
    nameError = nameError,
    onName = { onEvent("name $it") },
    starts = if (isNew) options("Balanced", "Best quality", "Small files", selected = "Balanced") { onEvent("start $it") } else emptyList(),
    items = items ?: listOf(
        policyItem(onEvent = onEvent),
        policyItem(
            2,
            "Resolution",
            "resolution",
            PolicyImportance.HIGH,
            listOf("1080p", "720p"),
            listOf("480p"),
            listOf("2160p"),
            onEvent = onEvent,
        ),
        policyItem(3, "File size", "size", null, emptyList(), addable = emptyList(), missing = null, onEvent = onEvent),
        policyItem(
            4,
            "Release group",
            "group",
            PolicyImportance.OFF,
            listOf("FOX"),
            addable = emptyList(),
            textInput = "Name of the group",
        ),
    ),
    addedId = addedId,
    addable = options("Source", "Sound", "Video codec", help = "What it is about") { onEvent("add $it") },
    keptText = null,
    times = listOf(
        time("wait", "Wait for the first choice", "2", SettingUnit.HOURS, isUsed = false, onEvent),
        time("replace", "Look for a better one", "14", SettingUnit.DAYS, isUsed = true, onEvent),
    ),
    preview = previewModel,
    hasChanges = hasChanges,
    onDiscard = { onEvent("discard") },
    canSave = hasChanges,
    isSaving = false,
    error = error,
    onSave = { onEvent("save") },
    delete = ThingAction("delete", "Delete policy", "trash", isDangerous = true) { onEvent("delete") }.takeIf { !isNew },
    question = question,
    offer = offer,
)

private fun time(
    id: String,
    title: String,
    amount: String,
    unit: SettingUnit,
    isUsed: Boolean,
    onEvent: (String) -> Unit,
) = PolicyTimeModel(
    id = id,
    title = title,
    help = "Counted from when it appears.",
    amount = amount,
    unit = unit,
    units = listOf(SettingUnit.MINUTES, SettingUnit.HOURS, SettingUnit.DAYS),
    isUsed = isUsed,
    error = null,
    onAmount = { onEvent("$id $it") },
    onUnit = { onEvent("$id ${it.plural}") },
)

internal fun policyOffer(onEvent: (String) -> Unit = {}) =
    PolicyOfferModel(
        title = "Replace files you already have?",
        text = "3 files fit the changed policy less well than before.",
        titles = listOf("Winter Bakery", "The Lighthouse"),
        confirm = "Replace 3 files",
        isBusy = false,
        error = null,
        onReplace = { onEvent("replace") },
        onKeep = { onEvent("keep") },
    )

internal fun setupQuestion(
    index: Int = 0,
    onEvent: (String) -> Unit = {},
) = PolicySetupModel.Question(
    index = index,
    count = 6,
    title = "How sharp should the picture be?",
    text = "Sharper files need more space.",
    answers = options("4K", "1080p", "720p", selected = "1080p", help = "Good on most screens") { onEvent("answer $it") },
    nextText = "Next",
    onNext = { onEvent("next") },
    backText = if (index == 0) "Skip for now" else "Back",
    onBack = { onEvent("back") },
    hasChanges = index > 0,
)

internal fun setupResult(onEvent: (String) -> Unit = {}) =
    PolicySetupModel.Result(
        summary = listOf("Movies and shows are in 1080p.", "French is preferred, then English.", "Anime has Japanese sound."),
        warning = "Changes that you have made to Movies before can be lost.",
        examples = listOf(
            PolicyExampleModel("Winter Bakery · Season 2, episode 5", listOf("1080p WEB-DL", "French + English", "1.9 GB")),
            PolicyExampleModel("The Lighthouse", emptyList()),
        ),
        hasTitles = true,
        isSaving = false,
        error = null,
        onSave = { onEvent("save") },
        onBack = { onEvent("back") },
    )

internal fun titlePolicy(onEvent: (String) -> Unit = {}) =
    TitlePolicyModel(
        animeOptions = options("Automatic", "Yes", "No", selected = "Automatic") { onEvent("anime $it") },
        replacesOwnFiles = false,
        onReplaceOwnFiles = { onEvent("own files $it") },
        isSaving = false,
        error = null,
    )

internal fun seasonGroups(onEvent: (String) -> Unit = {}) =
    SeasonGroupsModel(
        versions = listOf(
            SeasonGroupModel(
                versionId = WantedVersionId("1"),
                label = null,
                title = "This season follows FOX",
                text = "Chosen from its first episode. Its releases usually come on the day an episode airs.",
                group = "FOX",
                options = options("FOX", "LYNX", "No group", selected = "FOX") { onEvent("group $it") },
                onEnterGroup = { onEvent("group $it") },
                replace = ThingAction("replace", "Replace other episodes") { onEvent("replace") },
                question = null,
                episodes = mapOf(
                    MetadataId("e1") to EpisodeGroupModel("FOX", null, false),
                    MetadataId("e2") to EpisodeGroupModel("LYNX", "Waiting for FOX, 40 minutes left", true),
                ),
                isBusy = false,
            ),
        ),
        feedback = ServerFeedback(),
    )
