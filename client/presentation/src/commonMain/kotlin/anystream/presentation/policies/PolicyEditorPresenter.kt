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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.findNumberStyle
import anystream.models.KNOWN_LANGUAGES
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.QualityProfileId
import anystream.models.api.NumberStyle
import anystream.models.api.POLICY_CHOICES_MAX
import anystream.models.api.POLICY_ITEMS_MAX
import anystream.models.api.PoliciesResponse
import anystream.models.api.PolicyEffect
import anystream.models.api.PolicyInfo
import anystream.models.api.PolicyItem
import anystream.models.api.PolicyItemInfo
import anystream.models.api.PolicyMissing
import anystream.models.api.PolicyPreview
import anystream.models.api.PolicyPreviewBody
import anystream.models.api.PolicyPreviewTitle
import anystream.models.api.PolicyUse
import anystream.models.api.ReleasePolicy
import anystream.models.api.SavePolicyBody
import anystream.presentation.account.count
import anystream.presentation.core.Presenter
import anystream.presentation.downloads.formatBytes
import anystream.presentation.server.ServerContent
import anystream.presentation.settings.pages.startToFinish
import anystream.presentation.settings.things.NEW_THING
import anystream.presentation.settings.things.ThingAction
import anystream.presentation.settings.things.ThingQuestion
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

private val PREVIEW_DELAY = 300.milliseconds
private const val GONE = "This policy no longer exists."
private const val SAVE_FAILED = "Couldn't save the policy"
private const val DELETE_FAILED = "Couldn't delete the policy"
private const val REPLACE_FAILED = "Couldn't replace the files"

/** The first choice of titles for the preview. */
private const val EXAMPLES = ""

/** Values and names, which are the same for all policies. */
private val SINGLE_LANGUAGES: List<Triple<String, String, String?>> by lazy {
    KNOWN_LANGUAGES.map { (code, name) -> Triple(code, name, null) }
}
private val LANGUAGES_WITH_ORIGINAL: List<Triple<String, String, String?>> by lazy {
    KNOWN_LANGUAGES.map { (code, name) -> Triple("original+$code", "Original and $name", null) }
}

/** What a new policy has when there is no other one to start from. */
private val FIRST_ITEMS = listOf(PICTURE_ITEM, LANGUAGE_ITEM)

/** Changes that weren't saved when their page was left without a question, like with a tab. They are there again when it's opened. */
class PolicyDrafts {
    internal class Kept(
        val draft: PolicyDraft,
        /** The policy without the changes. Once somebody has saved another one, they would undo that. */
        val original: PolicyDraft,
        /** What a new one was started with. */
        val startId: QualityProfileId?,
    )

    internal val kept = mutableMapOf<String, Kept>()
}

data class PolicyEditorProps(
    /** Of the policy, or [NEW_THING]. */
    val id: String,
    /** Leads back to the list. The text is told there, null when there is nothing to tell. */
    val onDone: (message: String?) -> Unit,
    /** Null where nothing leaves the page without a question. */
    val drafts: PolicyDrafts? = null,
    val numbers: NumberStyle = findNumberStyle(),
)

/** Changes one policy, and shows at once what it would pick. */
@SingleIn(AppScope::class)
@Inject
class PolicyEditorPresenter(
    private val client: AnyStreamClient,
) : Presenter<PolicyEditorProps, PolicyEditorModel> {
    private class Loaded(
        /** Null for an older server. */
        val response: PoliciesResponse?,
    )

    @Composable
    override fun model(props: PolicyEditorProps): PolicyEditorModel {
        val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
        // Others can see the policies, but not save one.
        if (!Permission.check(Permission.ConfigureSystem, permissions.orEmpty())) return PolicyEditorModel.Failed(isForbidden = true) {}
        return key(props.id) { editorModel(props) }
    }

    @Composable
    private fun editorModel(props: PolicyEditorProps): PolicyEditorModel {
        val scope = rememberCoroutineScope()
        val content = remember { ServerContent { Loaded(client.policies.getAll()) } }
        LaunchedEffect(content) { content.load() }
        val loaded = content.value ?: return if (content.hasFailed) {
            PolicyEditorModel.Failed(content.isForbidden) { scope.launch { content.load() } }
        } else {
            PolicyEditorModel.Loading
        }
        val response = loaded.response ?: return PolicyEditorModel.Unsupported
        val saved = response.policies.find { it.id.value == props.id }
        val isGone = saved == null && props.id != NEW_THING
        LaunchedEffect(isGone) {
            if (!isGone) return@LaunchedEffect
            props.drafts?.kept?.remove(props.id)
            props.onDone(GONE)
        }
        if (isGone) return PolicyEditorModel.Loading
        val editor = remember(loaded) { OpenPolicy(client, scope, response, saved, props.numbers, props.drafts) }
        editor.onDone = props.onDone
        DisposableEffect(editor) { onDispose { editor.onDone = {} } }
        LaunchedEffect(editor, editor.previewBody, editor.previewTries) { editor.loadPreview() }
        return editor.model()
    }
}

@Stable
private class OpenPolicy(
    private val client: AnyStreamClient,
    private val scope: CoroutineScope,
    private val response: PoliciesResponse,
    private val saved: PolicyInfo?,
    private val numbers: NumberStyle,
    private val drafts: PolicyDrafts?,
) {
    var onDone: (String?) -> Unit = {}
    private val names = PolicyNames(response.items)
    private val starts = if (saved == null) response.policies.sortedBy { !it.isUsed } else emptyList()

    private val id = saved?.id?.value ?: NEW_THING

    /** A new one can't undo what somebody else has saved, so it also stays when the one it was started with has changed. */
    private val kept = drafts?.kept?.get(id)?.takeIf { saved == null || it.original == findOriginal(it.startId) }

    /** The one for movies is a better start than an empty one. */
    private var startId by mutableStateOf(
        kept?.startId?.takeIf { id -> starts.any { it.id == id } }
            ?: starts.find { PolicyUse.MOVIES in it.uses }?.id
            ?: starts.firstOrNull()?.id,
    )
    private var original by mutableStateOf(findOriginal(startId))
    private var draft by mutableStateOf(kept?.draft ?: original)
    private var addedId by mutableStateOf<Int?>(null)
    private var isSaving by mutableStateOf(false)

    /** Problems of the fields are only shown once somebody has tried to save. */
    private var isChecked by mutableStateOf(false)
    private var error by mutableStateOf<String?>(null)
    private var effect by mutableStateOf<PolicyEffect?>(null)
    private var isAsked by mutableStateOf(false)

    /** Somebody else has saved the policy since it was opened. */
    private var hasConflict by mutableStateOf(false)

    private var preview by mutableStateOf<PolicyPreview?>(null)
    private var previewId by mutableStateOf<MetadataId?>(null)
    private var hasChosenTitle = false
    private var hasAskedForPreview = false
    private var isPreviewLoading by mutableStateOf(false)
    private var hasPreviewFailed by mutableStateOf(false)
    var previewTries by mutableIntStateOf(0)
        private set

    private fun findOriginal(startId: QualityProfileId?): PolicyDraft {
        if (saved != null) return PolicyDraft.of(saved.name, saved.policy, numbers)
        val start = starts.find { it.id == startId }?.policy
            ?: ReleasePolicy(FIRST_ITEMS.mapNotNull { names.find(it)?.item })
        return PolicyDraft.of("", start, numbers)
    }

    private fun change(change: PolicyDraft.() -> PolicyDraft) {
        if (isSaving || effect != null) return
        error = null
        draft = draft.change()
        keepDraft()
    }

    private val hasChanges: Boolean get() = draft != original || (saved == null && draft.name.isNotBlank())

    private fun keepDraft() {
        if (hasChanges) drafts?.kept?.put(id, PolicyDrafts.Kept(draft, original, startId)) else forgetDraft()
    }

    private fun forgetDraft() {
        drafts?.kept?.remove(id)
    }

    private fun changeItem(
        id: Int,
        change: (PolicyItem) -> PolicyItem,
    ) = change { change(id, change) }

    // Preview

    /** One that nothing uses can be for both, then the present items decide. */
    private val isForShows: Boolean
        get() {
            val uses = saved?.uses.orEmpty().filterNotNull()
            return if (uses.isEmpty()) draft.items.any { names.find(it.item.type)?.isForShows == true } else uses.any { it.isForShows }
        }

    val previewBody: PreviewKey
        get() = PreviewKey(
            policy = checkNotNull(draft.toPolicy(numbers, fallback = saved?.policy ?: ReleasePolicy(emptyList()))),
            metadataId = previewId,
            isForShows = isForShows,
        )

    suspend fun loadPreview() {
        if (hasAskedForPreview) delay(PREVIEW_DELAY)
        hasAskedForPreview = true
        isPreviewLoading = true
        try {
            val body = previewBody
            val found = client.policies.preview(PolicyPreviewBody(body.policy, body.metadataId, body.isForShows))
            preview = found
            hasPreviewFailed = false
            // Titles that people know say more than examples.
            if (!hasChosenTitle && found.title == null) found.titles.firstOrNull()?.let { previewId = it.metadataId }
            hasChosenTitle = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            hasPreviewFailed = true
        }
        isPreviewLoading = false
    }

    private fun previewModel(): PolicyPreviewModel {
        val found = preview
        val releases = found?.releases.orEmpty()
        val best = releases.firstOrNull()?.takeIf { it.score.refused == null }
        return PolicyPreviewModel(
            explanation = found?.let { explainPicks(releases) },
            shortText = found?.let {
                val text = best?.run { "${shownGroup ?: "One"} would be taken, ${score.percent}% match" } ?: "No release fits"
                if (it.title == null) "Example: $text" else text
            },
            titles = titleOptions(found),
            releases = releases.map { release ->
                PolicyReleaseModel(
                    heading = release.shownGroup ?: release.labels.firstOrNull() ?: release.title,
                    name = release.title,
                    labels = release.labels,
                    score = release.score.toModel(numbers),
                    isBest = release === best,
                )
            },
            isLoading = isPreviewLoading,
            hasFailed = hasPreviewFailed,
            onRetry = { previewTries += 1 },
        )
    }

    private fun titleOptions(found: PolicyPreview?): List<PolicyOptionModel> {
        val titles = (listOfNotNull(found?.title) + found?.titles.orEmpty()).distinctBy(PolicyPreviewTitle::metadataId)
        if (titles.isEmpty() && previewId == null) return emptyList()

        fun option(
            id: MetadataId?,
            name: String,
        ) = PolicyOptionModel(id?.value ?: EXAMPLES, name, isSelected = id == previewId) {
            hasChosenTitle = true
            previewId = id
        }
        return titles.map { option(it.metadataId, it.name) } + option(null, "Examples")
    }

    // Saving

    private val itemProblems: Map<Int, String>
        get() = draft.items
            .mapNotNull { (id, item) -> names.find(item.type)?.let(item::findProblem)?.let { id to it } }
            .toMap()

    /** @param replacesOthers whether changes that somebody else has saved meanwhile are lost. */
    private fun save(replacesOthers: Boolean = false) {
        if (isSaving || effect != null) return
        hasConflict = false
        isChecked = true
        val policy = draft.toPolicy(numbers)
        if (policy == null || draft.nameProblem != null || itemProblems.isNotEmpty()) {
            error = "Check the marked fields."
            return
        }
        val body = SavePolicyBody(draft.name.trim(), policy, version = saved?.version.takeUnless { replacesOthers })
        run({ if (body.version != null && it.isConflict) hasConflict = true else error = it.policyProblem(SAVE_FAILED) }) {
            if (saved == null) {
                client.policies.create(body)
                forgetDraft()
                onDone("${body.name} was added")
                return@run
            }
            client.policies.update(saved.id, body)
            original = draft
            forgetDraft()
            // It is saved, whether or not this is known.
            val found = attempt { client.policies.getEffect(saved.id, policy) }
            if (found != null && found.fileCount > 0) effect = found else onDone("${body.name} was saved")
        }
    }

    private fun replace() {
        val policy = saved ?: return
        run({ error = it.policyProblem(REPLACE_FAILED) }) {
            client.policies.replaceFiles(policy.id)
            onDone("Better releases are being looked for")
        }
    }

    private fun delete() {
        val policy = saved ?: return
        run({ error = if (it.isConflict) "This policy is still used. Choose another one first." else it.policyProblem(DELETE_FAILED) }) {
            try {
                client.policies.delete(policy.id)
            } catch (e: Exception) {
                if (!e.isGone) throw e
            }
            forgetDraft()
            onDone("${policy.name} was deleted")
        }
    }

    private fun run(
        onFailed: (Throwable) -> Unit,
        action: suspend () -> Unit,
    ) {
        if (isSaving) return
        isSaving = true
        error = null
        scope.startToFinish {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (saved != null && e.isGone) onDone(GONE) else onFailed(e)
            } finally {
                isSaving = false
            }
        }
    }

    private suspend fun <T : Any> attempt(load: suspend () -> T): T? =
        try {
            load()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }

    // Model

    fun model(): PolicyEditorModel.Ready {
        val draft = draft
        val known = draft.items.filter { names.find(it.item.type) != null }
        val keptCount = draft.items.size - known.size
        val problems = if (isChecked) itemProblems else emptyMap()
        val isOnlyForMovies = saved?.uses?.filterNotNull().let { !it.isNullOrEmpty() && it.none { use -> use.isForShows } }
        return PolicyEditorModel.Ready(
            isNew = saved == null,
            title = saved?.name ?: "New policy",
            text = saved?.usesText ?: "Choose what it's used for after you have saved it.",
            notice = when {
                kept != null && hasChanges -> "Your changes from before aren't saved yet."
                saved?.isOfOlderVersion == true -> "This one works like before until you save it here."
                else -> null
            },
            name = draft.name,
            nameError = draft.nameProblem.takeIf { isChecked },
            onName = { name -> change { copy(name = name) } },
            starts = starts.map { start ->
                PolicyOptionModel(start.id.value, start.name, isSelected = start.id == startId) {
                    startId = start.id
                    original = findOriginal(startId)
                    addedId = null
                    change { original.copy(name = name) }
                }
            },
            items = known.map { itemModel(it, checkNotNull(names.find(it.item.type)), problems[it.id]) },
            addedId = addedId,
            addable = if (draft.items.size >= POLICY_ITEMS_MAX) {
                emptyList()
            } else {
                names.infos
                    .filter { info -> draft.items.none { it.item.type == info.type } && !(info.isForShows && isOnlyForMovies) }
                    .map { info ->
                        PolicyOptionModel(info.type, info.name, info.help) {
                            change { if (items.any { it.item.type == info.type }) this else add(info.item) }
                            addedId = this.draft.items
                                .find { it.item.type == info.type }
                                ?.id
                        }
                    }
            },
            keptText = when (keptCount) {
                0 -> null
                1 -> "One item is of a newer version. It stays, but can't be changed here."
                else -> "$keptCount items are of a newer version. They stay, but can't be changed here."
            },
            times = PolicyTime.entries.map(::timeModel),
            preview = previewModel(),
            hasChanges = hasChanges,
            onDiscard = ::forgetDraft,
            canSave = !isSaving && effect == null && (saved == null || hasChanges || saved.isOfOlderVersion),
            isSaving = isSaving,
            error = error.takeIf { effect == null && !isAsked },
            onSave = { save() },
            delete = deleteAction(),
            question = when {
                saved == null -> null
                isAsked -> deleteQuestion(saved)
                hasConflict -> conflictQuestion(saved)
                else -> null
            },
            offer = effect?.let(::offerModel),
        )
    }

    private fun itemModel(
        draftItem: DraftItem,
        info: PolicyItemInfo,
        problem: String?,
    ): PolicyItemModel {
        val (id, item) = draftItem
        var place = 0
        return PolicyItemModel(
            id = id,
            type = item.type,
            name = info.name,
            help = info.help,
            summary = names.summary(item),
            points = item.points,
            importance = PolicyImportance.of(item.points),
            onImportance = { importance -> changeItem(id) { it.withPoints(importance.points) } },
            onPoints = { points -> changeItem(id) { it.withPoints(points) } },
            choices = item.choices.map { choice ->
                val value = choice.value

                fun moving(by: Int): (() -> Unit)? =
                    if (info.isFixed || !item.canMove(value, by)) null else ({ changeItem(id) { it.move(value, by) } })
                PolicyChoiceModel(
                    value = value,
                    name = names.choice(item.type, value),
                    help = info.choices.find { it.value == value }?.help,
                    place = if (choice.isNever) null else ++place,
                    isNever = choice.isNever,
                    onMoveUp = moving(-1),
                    onMoveDown = moving(1),
                    onNever = if (info.isFixed) null else ({ changeItem(id) { it.withNever(value, !choice.isNever) } }),
                    onRemove = if (info.isFixed || item.choices.size < 2) null else ({ changeItem(id) { it.withoutChoice(value) } }),
                )
            },
            addable = addableChoices(id, item, info),
            // Languages have codes, so they are only chosen from the list.
            textInput = if (info.takesText && item.type !in setOf(LANGUAGE_ITEM, SUBTITLES_ITEM) &&
                item.choices.size < POLICY_CHOICES_MAX
            ) {
                PolicyTextInput(info.textLabel ?: info.name) { text -> changeItem(id) { it.withChoice(text) } }
            } else {
                null
            },
            missing = item.missing,
            onMissing = { missing -> changeItem(id) { it.withMissing(missing) } },
            error = problem,
            onRemove = {
                if (addedId == id) addedId = null
                change { remove(id) }
            },
        )
    }

    private fun addableChoices(
        id: Int,
        item: PolicyItem,
        info: PolicyItemInfo,
    ): List<PolicyOptionModel> {
        if (info.isFixed || item.choices.size >= POLICY_CHOICES_MAX) return emptyList()
        val present = item.choices.map { it.value }.toSet()
        val known = info.choices.map { Triple(it.value, it.name, it.help) }
        val languages = when (item.type) {
            LANGUAGE_ITEM -> SINGLE_LANGUAGES + LANGUAGES_WITH_ORIGINAL
            SUBTITLES_ITEM -> SINGLE_LANGUAGES
            else -> emptyList()
        }
        return (known + languages)
            .distinctBy { it.first }
            .filter { it.first !in present }
            .map { (value, name, help) -> PolicyOptionModel(value, name, help) { changeItem(id) { it.withChoice(value) } } }
    }

    private fun timeModel(time: PolicyTime): PolicyTimeModel {
        val entered = draft.times.getValue(time)
        val needed = if (time == PolicyTime.WAIT) setOf(PolicyMissing.WAIT) else setOf(PolicyMissing.WAIT, PolicyMissing.REPLACE_LATER)
        return PolicyTimeModel(
            id = time.name,
            title = time.title,
            help = time.help,
            amount = entered.amount,
            unit = entered.unit,
            units = time.units,
            isUsed = draft.items.any { it.item.missing in needed },
            error = "Enter ${time.rangeText}.".takeIf { isChecked && time.read(entered, numbers) == null },
            onAmount = { amount -> change { enter(time, times.getValue(time).copy(amount = amount)) } },
            onUnit = { unit -> change { enter(time, times.getValue(time).copy(unit = unit)) } },
        )
    }

    private fun deleteAction(): ThingAction? {
        if (saved == null) return null
        val isUsed = saved.titleCount > 0 || saved.uses.isNotEmpty()
        return ThingAction(
            id = "delete",
            title = "Delete policy",
            icon = "trash",
            help = "Choose another policy for its titles first.".takeIf { isUsed },
            isDangerous = true,
            isEnabled = !isUsed,
        ) {
            if (!isUsed && !isSaving) {
                error = null
                isAsked = true
            }
        }
    }

    private fun deleteQuestion(policy: PolicyInfo) =
        ThingQuestion(
            title = "Delete ${policy.name}?",
            text = "This can't be undone.",
            confirm = "Delete",
            isBusy = isSaving,
            error = error,
            onConfirm = ::delete,
            onDismiss = {
                if (!isSaving) {
                    isAsked = false
                    error = null
                }
            },
        )

    private fun conflictQuestion(policy: PolicyInfo) =
        ThingQuestion(
            title = "Replace the other changes?",
            text = "Somebody else has changed ${policy.name} since you opened it. If you save yours, those changes are lost.",
            confirm = "Save mine",
            onConfirm = { save(replacesOthers = true) },
            onDismiss = { hasConflict = false },
        )

    private fun offerModel(found: PolicyEffect): PolicyOfferModel {
        val files = count(found.fileCount.toLong(), "file")
        return PolicyOfferModel(
            title = "Replace files you already have?",
            text = "The policy is saved. $files (${formatBytes(found.sizeBytes)}) could be replaced by better releases. " +
                "Your files stay until a better one is there, and then go to the recycle bin.",
            titles = found.titles,
            confirm = "Replace $files",
            isBusy = isSaving,
            error = error,
            onReplace = ::replace,
            onKeep = { if (!isSaving) onDone("${original.name.trim()} was saved") },
        )
    }
}

/** What the preview depends on. */
private data class PreviewKey(
    val policy: ReleasePolicy,
    val metadataId: MetadataId?,
    val isForShows: Boolean,
)
