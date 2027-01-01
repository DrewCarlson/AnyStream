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
import anystream.client.AnyStreamClient
import anystream.models.api.BackupReason
import anystream.models.api.BackupsResponse
import anystream.models.api.DatabaseBackup
import anystream.presentation.downloads.formatBytes
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

private const val GONE = "This backup no longer exists."
private const val STILL_RESTORED = "The backup will still be restored when you restart the server, unless you cancel the restore."

/** Only one can be made or restored at a time. */
private const val CREATE = "create"
private const val CANCEL = "cancel-restore"

private class LoadedBackups(
    val response: BackupsResponse,
)

/**
 * The backups of the database. The id of each is its name, with which clients that can save files offer to download it, see
 * [anystream.client.api.AdminApiClient.backupPath].
 */
@ContributesIntoMap(AppScope::class)
@ThingKindKey(ThingKind.BACKUP)
@SingleIn(AppScope::class)
@Inject
class BackupsPresenter(
    private val client: AnyStreamClient,
) : ThingsPresenter {
    @Composable
    override fun model(props: ThingsProps): ThingsModel {
        val state = rememberThings(props, GONE) { LoadedBackups(client.admin.getBackups()) }
        val loaded = state.content?.response
        val backup = loaded?.backups?.find { it.name == props.openId }
        state.CloseWhenMissing(props, isKnown = backup != null, GONE)
        return state.toModel(
            props = props,
            items = loaded?.backups?.map { state.item(it) },
            emptyTitle = "No backups",
            emptyText = "A backup has everything except your media files.",
            add = state.create(),
            banner = loaded?.let { state.banner(it) },
            open = backup?.let { state.page(it) },
        )
    }

    private fun ThingsState<LoadedBackups>.create(): ThingAction {
        val isCreating = isBusy(CREATE)
        return ThingAction(
            id = CREATE,
            title = if (isCreating) "Creating a backup…" else "Create backup",
            icon = "plus",
            help = findProblem(CREATE) ?: content?.response?.folder?.let { "Saved in $it" },
            isBusy = isCreating,
        ) {
            runExplained(CREATE, failure = "Couldn't create the backup. Try again.") {
                client.admin.createBackup()
                tell("Backup created")
            }
        }
    }

    private fun ThingsState<LoadedBackups>.banner(loaded: BackupsResponse): ThingBanner? {
        val prepared = loaded.preparedRestore
        val last = loaded.lastRestore
        return when {
            prepared != null -> {
                val created = loaded.backups.find { it.name == prepared }?.createdAt
                val name = created?.let { "the backup of ${it.toDateText()}" } ?: prepared
                ThingBanner(
                    listOfNotNull("Restart the server to restore $name.", findProblem(CANCEL)).joinToString(" "),
                    ThingAction(CANCEL, "Cancel restore", isBusy = isBusy(CANCEL)) {
                        runExplained(CANCEL, failure = "Couldn't cancel it. Try again.") { client.admin.cancelRestore() }
                    },
                )
            }

            last == null -> {
                null
            }

            else -> {
                val problem = last.problem ?: return ThingBanner("The backup was restored when the server started.")
                ThingBanner("Couldn't restore the backup. The server is still using the previous database. $problem")
            }
        }
    }

    private fun ThingsState<LoadedBackups>.item(backup: DatabaseBackup) =
        ThingItem(
            id = backup.name,
            title = backup.title,
            text = backup.details,
            icon = "archive",
            actions = actions(backup),
            words = listOf(backup.name),
        )

    private fun ThingsState<LoadedBackups>.page(backup: DatabaseBackup): ThingPage {
        val (restore, delete) = actions(backup)
        return ThingPage(
            id = backup.name,
            title = backup.title,
            text = backup.details,
            icon = "archive",
            groups = listOf(ThingGroup(null, null, listOf(ThingRow.Info("File", backup.name), ThingRow.Run(restore))), dangerGroup(delete)),
            question = question,
            actions = listOf(restore, delete),
        )
    }

    private fun ThingsState<LoadedBackups>.actions(backup: DatabaseBackup): List<ThingAction> =
        listOf(
            ThingAction("restore", "Restore", icon = "arrow-counterclockwise") {
                ask(
                    "Restore this backup?",
                    "It replaces the database when you restart the server. Everything since then will be lost, and all users will have " +
                        "to sign in again. The current database is backed up first.",
                    "Restore",
                ) {
                    explained {
                        client.admin.prepareRestore(backup.name)
                        // The rest is said above the list.
                        close()
                    }
                }
            },
            ThingAction("delete", "Delete backup", icon = "trash", isDangerous = true) {
                val isPrepared = content?.response?.preparedRestore == backup.name
                ask("Delete this backup?", if (isPrepared) "$DELETE_TEXT $STILL_RESTORED" else DELETE_TEXT, "Delete") {
                    client.admin.deleteBackup(backup.name)
                    close("Backup deleted")
                }
            },
        )
}

private val DatabaseBackup.title: String get() = createdAt.toDayAndTime().replaceFirstChar(Char::uppercase)

private val DatabaseBackup.details: String
    get() {
        val reason = when (reason) {
            BackupReason.MANUAL -> "Created by you or another administrator"
            BackupReason.SCHEDULED -> "Automatic"
            BackupReason.BEFORE_UPDATE -> "Before a server update"
            BackupReason.BEFORE_RESTORE -> "Before restoring a backup"
            null -> name
        }
        return "$reason · ${formatBytes(sizeBytes)}"
    }
