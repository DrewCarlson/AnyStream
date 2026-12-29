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
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.SettingActionResult
import anystream.models.api.SettingOption
import anystream.models.api.SettingUnit
import anystream.presentation.server.FileNamePlaceholder
import anystream.presentation.server.FileNamePlaceholders
import anystream.presentation.settings.pages.FieldKind
import anystream.presentation.settings.pages.OTHER_AMOUNT
import anystream.presentation.settings.pages.SettingAmount
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingFeedback
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.SettingInput
import anystream.presentation.settings.pages.SettingRow

/** One of everything that a list, page or form of things can have, to draw it without a presenter. */
object FakeThings {
    val kim = UserPublic(UserId("kim"), "kim", "Kim")

    val items = listOf(
        ThingItem("lights", "Lights", "Titles added", icon = "webhook", actions = listOf(action("test", "Send a test"))),
        ThingItem("phone", "Phone", "Turned off", ThingState.OFF, "webhook"),
        ThingItem("chat", "A name that is so long that it can't be shown in one line", "No answer", ThingState.WARNING, "webhook"),
        ThingItem("home", "Home", "Sending", ThingState.BUSY, "webhook"),
        ThingItem("kim", "Kim", "Watch", icon = "person", person = kim),
        ThingItem("invite", "Invite", "Watch · Expires in 2 days", icon = "envelope", canOpen = false),
    )

    /** One for each control. */
    val rows = listOf(
        row("switch", "Switch", SettingControl.Switch(isOn = true), "On", help = "What it does"),
        row(
            "choice",
            "Choice",
            SettingControl.Choice(
                listOf(SettingOption("simple", "Simple"), SettingOption("quality", "With quality")),
                selected = "simple",
                examples = mapOf("simple" to "Movie (2024).mkv", "quality" to "Movie (2024) 1080p.mkv"),
            ),
            "Simple",
        ),
        row(
            "choices",
            "Choices",
            SettingControl.Choices(listOf(SettingOption("a", "Titles added"), SettingOption("b", "Playback started")), listOf("a")),
            "Titles added",
        ),
        row(
            "color",
            "Color",
            SettingControl.Color(listOf(SettingOption("#3b82f6", "Blue"), SettingOption("#22c55e", "Green")), "#3b82f6"),
            "Blue",
        ),
        row(
            "number",
            "Space",
            SettingControl.Number(
                choices = listOf(SettingOption("0", "No limit"), SettingOption("25", "25 GB")),
                selected = "25",
                amount = null,
                other = SettingAmount("25"),
                units = emptyList(),
                unit = SettingUnit.GB.plural,
            ),
            "25 GB",
            help = "The last choice is $OTHER_AMOUNT",
        ),
        row(
            "duration",
            "Wait",
            SettingControl.Number(
                choices = emptyList(),
                selected = null,
                amount = SettingAmount("90", SettingUnit.MINUTES),
                other = SettingAmount("90", SettingUnit.MINUTES),
                units = listOf(SettingUnit.MINUTES, SettingUnit.HOURS),
                unit = null,
            ),
            "90 minutes",
            range = "1 minute to 24 hours",
        ),
        row("hours", "Hours", SettingControl.Hours(22 to 6, "All day"), "22:00 to 06:00"),
        row(
            "address",
            "Address",
            SettingControl.Text("ftp://home", "http://192.168.1.10:8123"),
            "ftp://home",
            error = "The address must start with http:// or https://",
            kind = FieldKind.URL,
            isRequired = true,
        ),
        row("name", "Name", SettingControl.Text("Home Assistant", null), "Home Assistant", maxLength = 64),
        row("pin", "PIN", SettingControl.Secret(isSaved = false, entered = "", isRemoved = false), "Not set", kind = FieldKind.PIN),
        row("password", "Password", SettingControl.Secret(isSaved = true, entered = "", isRemoved = false), "Saved"),
        row(
            "folders",
            "Path mapping",
            SettingControl.Entries(
                listOf(SettingAmount("/downloads")),
                isNumber = false,
                units = emptyList(),
                example = "/data",
                none = "None",
            ),
            "/downloads",
            kind = FieldKind.PATH,
        ),
        row("folder", "Folder", SettingControl.Folder("/media/movies", none = "None"), "/media/movies"),
        row(
            "pattern",
            "Movie file",
            SettingControl.FileName(
                pattern = "{Movie Title} ({Release Year})",
                placeholders = listOf(
                    FileNamePlaceholders("Movie", listOf(FileNamePlaceholder("{Movie Title}", "Title of the movie"))),
                ),
                presets = emptyList(),
                example = "Movie (2024).mkv",
                error = null,
            ),
            "{Movie Title} ({Release Year})",
        ),
        row("info", "Version", SettingControl.Info("1.2"), "1.2"),
        row("locked", "Locked", SettingControl.Switch(isOn = false), "Off", lockedBy = "Turned off in the configuration of the server."),
        row("later", "Later", SettingControl.Unsupported("Red"), "Red"),
        row("unknown", "Not loaded", control = null, text = null),
    )

    val form = form("Webhook", rows)

    val steps = StepsModel(
        title = "Add webhook",
        index = 1,
        count = 3,
        form = form("Which events?", rows.filter { it.id == "choices" }),
        mainText = "Next",
        problem = StepProblem(
            "There was no answer from http://192.168.1.10. Check the address.",
            "address",
            "Change address",
            "Save anyway",
        ),
        onSolve = {},
        onSkip = {},
        isSingleChoice = false,
        onBack = {},
        onClose = {},
        end = null,
    )

    val lastStep = steps.copy(
        index = 2,
        problem = null,
        onSolve = null,
        onSkip = null,
        end = StepsEnd(
            title = "Webhook added",
            text = "This is the secret for Home Assistant. It won't be shown again.",
            secret = "0123456789abcdef0123456789abcdef",
            link = "http://192.168.1.10:8888/signup?inviteCode=example",
            hasQr = true,
        ),
    )

    val question = ThingQuestion(
        title = "Delete Lights?",
        text = "It can't be undone.",
        confirm = "Delete",
        onConfirm = {},
        onDismiss = {},
    )

    val page = ThingPage(
        id = "lights",
        title = "Lights",
        text = "Last sent today, 14:10 (Titles added)",
        icon = "webhook",
        warning = "The last message didn't arrive.",
        groups = listOf(
            ThingGroup(
                title = null,
                help = null,
                rows = listOf(
                    ThingRow.Switch("on", "On", "Sends messages", isOn = true) {},
                    ThingRow.Topic("address", "Address", "http://192.168.1.10:8123", isMono = true) {},
                    ThingRow.Topic("events", "Events", "Titles added", help = "When a message is sent") {},
                    ThingRow.Topic("locked", "Permissions", "Watch", lockedBy = "The sign-in provider decides.") {},
                ),
            ),
            ThingGroup(
                title = "Folders",
                help = "Titles disappear with their folder.",
                rows = listOf(
                    ThingRow.Entry("/media/movies", "folder", action("remove", "Remove", isDangerous = true)),
                    ThingRow.Info("Version", "1.2 by Kim"),
                    ThingRow.Info(null, "Nobody has to restart anything."),
                    ThingRow.Run(action("test", "Send a test"), SettingActionResult(true, "Answered with 200 after 0.2 seconds")),
                    ThingRow.Run(action("delete", "Delete webhook", isDangerous = true)),
                ),
            ),
        ),
        advanced = listOf(ThingGroup("Advanced", null, listOf(ThingRow.Topic("name", "Name", "Lights") {}))),
        actions = listOf(action("test", "Send a test"), action("delete", "Delete webhook", isDangerous = true)),
    )

    val list = ThingsModel(
        items = items,
        hasFailed = false,
        emptyTitle = "No webhooks",
        emptyText = "Webhooks tell other apps what happens here.",
        add = action("add", "Add webhook"),
        actions = listOf(action("look", "Look for new ones")),
        banner = ThingBanner("Restart the server to restore the backup of 27 December.", action("cancel", "Cancel restore")),
        feedback = SettingFeedback("Saved", onUndo = {}, onShown = {}),
        onRetry = {},
    )

    fun action(
        id: String,
        title: String,
        isDangerous: Boolean = false,
        onRun: () -> Unit = {},
    ) = ThingAction(id, title, icon = id, isDangerous = isDangerous, onRun = onRun)

    fun form(
        title: String,
        rows: List<SettingRow>,
        onSave: () -> Unit = {},
        onDismiss: () -> Unit = {},
        testResult: SettingActionResult? = null,
    ) = SettingFormModel(
        id = "lights",
        title = title,
        help = "Tells other apps what happens here.",
        rows = rows,
        isBusy = false,
        hasChanges = true,
        error = null,
        testResult = testResult,
        onSave = onSave,
        onTest = {},
        onDismiss = onDismiss,
        errorCount = if (rows.any { it.error != null }) 1 else 0,
    )

    fun row(
        id: String,
        title: String,
        control: SettingControl?,
        text: String?,
        help: String? = null,
        range: String? = null,
        error: String? = null,
        lockedBy: String? = null,
        kind: FieldKind = FieldKind.TEXT,
        maxLength: Int? = null,
        isRequired: Boolean = false,
        onChange: (SettingInput) -> Unit = {},
    ) = SettingRow(
        id = id,
        title = title,
        help = help,
        range = range,
        control = control,
        text = text,
        isEnabled = control != null && lockedBy == null,
        isSaving = false,
        lockedBy = lockedBy,
        note = null,
        error = error,
        needsRestart = false,
        default = null,
        onEdit = onChange,
        onSave = onChange,
        onCancel = {},
        onRestore = {},
        onRun = {},
        kind = kind,
        maxLength = maxLength,
        isRequired = isRequired,
    )
}

/** The list, with the page or the steps for what is open. */
class FakeThingsPresenter(
    private val things: ThingsModel = FakeThings.list,
) : ThingsPresenter {
    @Composable
    override fun model(props: ThingsProps): ThingsModel =
        things.copy(
            add = things.add?.let { add -> ThingAction(add.id, add.title, add.icon) { props.onOpen(NEW_THING) } },
            open = things.items?.find { it.id == props.openId }?.let { item ->
                FakeThings.page.copy(
                    id = item.id,
                    title = item.title,
                    form = FakeThings.form.takeIf { props.isOneForm },
                    groups = if (props.isOneForm) emptyList() else FakeThings.page.groups,
                    advanced = if (props.isOneForm) emptyList() else FakeThings.page.advanced,
                )
            },
            steps = FakeThings.steps.copy(onClose = props.onClose).takeIf { props.openId == NEW_THING },
        )
}
