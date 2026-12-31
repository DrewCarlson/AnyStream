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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import anystream.client.AnyStreamClient
import anystream.models.Permission
import anystream.models.QualityProfileId
import anystream.models.api.PoliciesResponse
import anystream.models.api.PolicyAssignment
import anystream.models.api.PolicyUse
import anystream.presentation.account.count
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.server.rememberServerContent
import anystream.presentation.settings.pages.startToFinish
import anystream.presentation.settings.things.NEW_THING
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** In place of the id of a policy, for the page with the questions. */
const val POLICY_SETUP = "setup"

/** The option for no second version. */
private const val NO_POLICY = ""

data class PolicyListProps(
    /** Of a policy, [NEW_THING] or [POLICY_SETUP]. */
    val onOpen: (id: String) -> Unit,
    val lastLoaded: LastLoaded,
)

sealed interface PolicyListModel {
    data object Loading : PolicyListModel

    class Failed(
        /** Whether this user may not see them, so trying again doesn't help. */
        val isForbidden: Boolean,
        val onRetry: () -> Unit,
    ) : PolicyListModel

    /** The server is too old, so its qualities are shown like before, see [anystream.presentation.settings.things.ThingKind.QUALITY]. */
    data object Unsupported : PolicyListModel

    class Ready(
        /** Which policy movies, shows, anime and the second versions get. */
        val assignments: List<PolicyAssignmentModel>,
        /** The ones that are used first. */
        val policies: List<PolicyRowModel>,
        /** Whether nobody has decided anything yet, so the questions are the main thing to do. */
        val isSetupSuggested: Boolean,
        /** Null for users who can't change the policies. */
        val onSetUp: (() -> Unit)?,
        val onAdd: (() -> Unit)?,
        /** Also when the page is back in front, as nobody tells about changes. */
        val onReload: () -> Unit,
    ) : PolicyListModel {
        /** At the end of the page. */
        val ownFilesTitle: String get() = "Files from before"
        val ownFilesText: String get() = "Files AnyStream didn't download are only replaced for titles where you turn it on."
    }
}

class PolicyAssignmentModel(
    val use: PolicyUse,
    /** Like "Second version of movies". */
    val title: String,
    val help: String,
    /** With "None" for second versions. Can't be chosen when [canChange] is false. */
    val options: List<PolicyOptionModel>,
    val canChange: Boolean,
    val isSaving: Boolean,
    /** Why the last choice wasn't saved. */
    val error: String?,
) {
    /** The name of the chosen one. */
    val selected: String? get() = options.find { it.isSelected }?.name
}

class PolicyRowModel(
    val id: String,
    val name: String,
    /** What it wants most, like "1080p, original and English, same group, AV1". */
    val summary: String,
    /** Like "38 titles", "No titles yet" or "Not used". */
    val usage: String,
    val isUsed: Boolean,
    /** Null for users who can't change it. */
    val onOpen: (() -> Unit)?,
)

/** All policies, and what they are used for. */
@SingleIn(AppScope::class)
@Inject
class PolicyListPresenter(
    private val client: AnyStreamClient,
) : Presenter<PolicyListProps, PolicyListModel> {
    private class Loaded(
        /** Null for an older server. */
        val response: PoliciesResponse?,
    )

    @Composable
    override fun model(props: PolicyListProps): PolicyListModel {
        val scope = rememberCoroutineScope()
        val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
        val canChange = Permission.check(Permission.ConfigureSystem, permissions.orEmpty())
        val content = props.lastLoaded.rememberServerContent { Loaded(client.policies.getAll()) }
        LaunchedEffect(content) { content.load() }
        val saving = remember { mutableStateMapOf<PolicyUse, PolicyAssignment>() }
        val problems = remember { mutableStateMapOf<PolicyUse, String>() }
        val queue = remember { Mutex() }

        fun assign(
            use: PolicyUse,
            id: QualityProfileId?,
        ) {
            val assignment = PolicyAssignment(use, id)
            saving[use] = assignment
            problems -= use
            scope.startToFinish {
                try {
                    // One after the other, so that the last choice stays.
                    queue.withLock {
                        client.policies.updateAssignments(listOf(assignment))
                        content.load()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (saving[use] === assignment) problems[use] = e.policyProblem("Couldn't change the policy")
                } finally {
                    if (saving[use] === assignment) saving -= use
                }
            }
        }

        val retry: () -> Unit = { scope.launch { content.load() } }
        val loaded = content.value.takeUnless { content.isForbidden }
            ?: return if (content.hasFailed) PolicyListModel.Failed(content.isForbidden, retry) else PolicyListModel.Loading
        val response = loaded.response ?: return PolicyListModel.Unsupported
        val names = PolicyNames(response.items)
        val policies = response.policies.sortedBy { !it.isUsed }
        return PolicyListModel.Ready(
            assignments = PolicyUse.entries.map { use ->
                // The new one is shown at once.
                val present = saving[use] ?: response.assignments.find { it.use == use }
                val none = PolicyOptionModel(NO_POLICY, "None", isSelected = present?.policyId == null) { assign(use, null) }
                PolicyAssignmentModel(
                    use = use,
                    title = use.label,
                    help = use.help,
                    options = listOfNotNull(none.takeIf { use.isSecond }) + policies.map { policy ->
                        PolicyOptionModel(policy.id.value, policy.name, isSelected = policy.id == present?.policyId) {
                            if (policy.id != present?.policyId) assign(use, policy.id)
                        }
                    },
                    canChange = canChange,
                    isSaving = use in saving,
                    error = problems[use],
                )
            },
            policies = policies.map { policy ->
                PolicyRowModel(
                    id = policy.id.value,
                    name = policy.name,
                    summary = names.summary(policy.policy.items),
                    usage = when {
                        policy.titleCount > 0 -> count(policy.titleCount.toLong(), "title")
                        policy.uses.isNotEmpty() -> "No titles yet"
                        else -> "Not used"
                    },
                    isUsed = policy.isUsed,
                    onOpen = if (canChange) ({ props.onOpen(policy.id.value) }) else null,
                )
            },
            isSetupSuggested = canChange && !response.isSetUp,
            onSetUp = if (canChange) ({ props.onOpen(POLICY_SETUP) }) else null,
            onAdd = if (canChange) ({ props.onOpen(NEW_THING) }) else null,
            onReload = retry,
        )
    }
}
