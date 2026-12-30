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

import anystream.client.AnyStreamClient
import anystream.client.api.FindUsersResult
import anystream.models.UserPublic
import anystream.models.api.AskToJoinBody
import anystream.models.api.FindingUsers
import anystream.models.api.JoinProblem
import anystream.models.api.JoinRequest
import anystream.models.api.JoinRequestError
import anystream.models.api.PART_OF_NAME_LENGTH_MIN
import anystream.models.api.SettingChange
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingOption
import anystream.presentation.household.question
import anystream.presentation.household.thingId
import anystream.presentation.settings.pages.FieldKind
import anystream.presentation.settings.pages.FormField

internal const val FIND = "find"
internal const val PERSON = "person"
private const val NOT_FOUND = "No user found"

private val JoinRequest.name: String get() = user.displayName

/** Who was found for what was entered. */
internal class FoundUsers(
    val query: String,
    val users: List<UserPublic>,
)

/** Why the user can't join now, null when they can as far as it is known. */
private val JoinRequest.problemText: String?
    get() = when (problem) {
        JoinProblem.IN_HOUSEHOLD -> {
            val whose = household?.let { "$it's household" } ?: "a household"
            "You're already in $whose. Leave it first to join this one."
        }

        JoinProblem.HAS_PROFILES -> {
            "You have profiles of your own. Delete them first to join this household."
        }

        JoinProblem.OWNER_HAS_NO_PIN -> {
            "$name has to set a PIN first."
        }

        else -> {
            null
        }
    }

/** For the one who joins. */
internal fun JoinRequest.explain(error: JoinRequestError): String =
    when (error.problem) {
        JoinProblem.NOT_FOUND -> REQUEST_GONE
        JoinProblem.PIN_REQUIRED -> "Choose a PIN for your account first."
        JoinProblem.TOO_MANY_PROFILES -> "$name's household is full."
        JoinProblem.IN_HOUSEHOLD -> "You're already in a household. Leave it first to join this one."
        JoinProblem.HAS_PROFILES -> "You have profiles of your own. Delete them first to join this household."
        JoinProblem.OWNER_HAS_NO_PIN -> "$name has to set a PIN first."
        else -> "You can't join this household now."
    }

/** For the one who asks. */
internal fun JoinRequestError.explain(name: String): String =
    when (problem) {
        JoinProblem.NOT_FOUND -> NOT_FOUND
        JoinProblem.OWNER_PIN_REQUIRED -> "Set a PIN for yourself first."
        JoinProblem.TOO_MANY_PROFILES -> "Your household is full."
        JoinProblem.TOO_MANY_REQUESTS -> "Wait for the answers to your other requests, or withdraw one."
        JoinProblem.TOO_MANY_TODAY -> "You've asked a lot of people today. Try again tomorrow."
        JoinProblem.ALREADY_ASKED -> "You've already asked $name."
        JoinProblem.DECLINED -> until?.let { "$name declined. You can ask again on ${it.toDateText()}." } ?: "$name declined."
        else -> "You can't ask $name now."
    }

internal const val REQUEST_GONE = "This request is no longer open."

/** What the user has to answer. */
internal fun JoinRequest.receivedItem() =
    ThingItem(
        id = thingId,
        title = name,
        text = "Asks you to join their household",
        icon = "person",
        person = user,
    )

/** An own request without a yes. */
internal fun ThingsState<*>.sentItem(
    client: AnyStreamClient,
    request: JoinRequest,
): ThingItem {
    val again = request.canAskAgainAt
    val withdraw = "withdraw-${request.id}"
    return ThingItem(
        id = request.thingId,
        title = request.name,
        text = if (again == null) "Waiting for an answer" else "Declined · You can ask again on ${again.toDateText()}",
        icon = "person",
        person = request.user,
        actions = listOfNotNull(
            ThingAction(withdraw, "Withdraw", icon = "x-circle", isBusy = isBusy(withdraw)) {
                run(withdraw) {
                    client.household.withdraw(request.id)
                    tell("Request withdrawn")
                }
            }.takeIf { again == null },
        ),
        canOpen = false,
    )
}

internal fun ThingsState<*>.receivedPage(
    client: AnyStreamClient,
    props: ThingsProps,
    request: JoinRequest,
    isPinNeeded: Boolean,
    onJoin: () -> Unit,
): ThingPage {
    val name = request.name
    val problem = request.problemText
    val answers = listOfNotNull(
        ThingAction("join", "Join", icon = "person", isBusy = isBusy("join"), onRun = onJoin).takeIf { problem == null },
        ThingAction("decline", "Decline", icon = "x-circle", isBusy = isBusy("decline")) {
            run("decline") {
                client.household.decline(request.id)
                close("Request declined")
            }
        },
    )
    val block = ThingAction("block", "Block $name", icon = "slash-circle", isDangerous = true) {
        ask("Block $name?", "They can't ask you again, and aren't told. You can unblock them in Settings > Account.", "Block") {
            client.household.decline(request.id, block = true)
            close("$name blocked")
        }
    }
    val withPin = if (isPinNeeded) " with your PIN" else ""
    val text = "People in $name's household can switch to your profile on their devices$withPin. They then see your history " +
        "and lists. They can't manage the server or change your account. You can leave at any time."
    val rows = answers.map { ThingRow.Run(it, findProblem(it.id)?.let(::failed)) }
    return ThingPage(
        id = request.thingId,
        title = request.question,
        text = null,
        icon = "person",
        person = request.user,
        warning = problem,
        groups = listOfNotNull(
            ThingGroup(null, null, listOf(ThingRow.Info(null, text))),
            ThingGroup(null, null, rows),
            dangerGroup(block),
        ),
        question = question,
        actions = if (props.isOneForm) answers + block else emptyList(),
    )
}

/** @param onNext looks for them, null when that happens at the end. */
internal fun findStep(
    finding: FindingUsers,
    onNext: (suspend (List<SettingChange>) -> StepProblem?)?,
) = FormStep(
    id = FIND,
    title = "Who do you want to ask?",
    fields = listOf(findField(finding)),
    next = "Search",
    finish = "Search",
    onNext = onNext,
)

private fun findField(finding: FindingUsers): FormField {
    val isPart = finding == FindingUsers.PART_OF_NAME
    return FormField(
        SettingField(FIND, SettingFieldType.TEXT, if (isPart) "Name" else "Username", if (isPart) null else "Their full username"),
        kind = FieldKind.USERNAME,
        isRequired = true,
        requiredText = if (isPart) "Enter a name." else "Enter a username.",
    ) { value, _ ->
        val isTooShort = isPart && value.trim().length < PART_OF_NAME_LENGTH_MIN
        if (value.isNotBlank() && isTooShort) "Enter at least $PART_OF_NAME_LENGTH_MIN letters." else null
    }
}

internal fun personStep(found: FoundUsers?) =
    FormStep(id = PERSON, title = "Who is it?", fields = listOf(personField(found?.users.orEmpty())), finish = "Ask to join")

internal fun personField(users: List<UserPublic>) =
    FormField(
        SettingField(
            id = PERSON,
            type = SettingFieldType.CHOICE,
            title = "Who is it?",
            options = users.map { SettingOption(it.id.value, it.displayName) },
        ),
        isRequired = true,
        requiredText = "Choose a person.",
        examples = users.associate { it.id.value to it.username },
        people = users.associateBy { it.id.value },
    )

/** @param onFound gets everyone, at least one. */
internal suspend fun AnyStreamClient.findUsers(
    query: String,
    onFound: (FoundUsers) -> Unit,
): StepProblem? =
    when (val result = household.findUsers(query)) {
        is FindUsersResult.TooManyAttempts -> {
            StepProblem("Too many searches. Try again in ${result.wait.inWholeSeconds.coerceAtLeast(1)} seconds.")
        }

        is FindUsersResult.Found -> {
            if (result.users.isEmpty()) {
                StepProblem(NOT_FOUND)
            } else {
                onFound(FoundUsers(query, result.users))
                null
            }
        }
    }

internal suspend fun AnyStreamClient.askToJoin(
    user: UserPublic,
    ownerPin: String?,
): StepsResult {
    val error = household.askToJoin(AskToJoinBody(user.id, ownerPin)) ?: return StepsResult.Done()
    return StepsResult.Failed(StepProblem(error.explain(user.displayName)))
}
