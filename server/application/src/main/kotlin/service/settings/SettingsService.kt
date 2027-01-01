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
package anystream.service.settings

import anystream.db.SettingsDao
import anystream.db.StoredSetting
import anystream.db.TitleCastDao
import anystream.di.ServerScope
import anystream.jobs.LoudnessScheduler
import anystream.jobs.MarkerScheduler
import anystream.jobs.PreviewScheduler
import anystream.library.observability.NotificationBus
import anystream.library.watcher.FileSystemWatcher
import anystream.models.Permission
import anystream.models.api.Notification
import anystream.models.api.SettingActionRequest
import anystream.models.api.SettingActionResult
import anystream.models.api.SettingChange
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingPages
import anystream.models.api.SettingProblem
import anystream.models.api.SettingProblemReason
import anystream.models.api.SettingRejection
import anystream.models.api.SettingValue
import anystream.models.api.SettingValues
import anystream.models.api.SettingView
import anystream.models.api.check
import anystream.models.api.hasSeveralValues
import anystream.models.api.textOf
import anystream.settings.ServerSettings
import anystream.settings.Setting
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/** What older apps get instead of a secret. New ones only get that there is one. */
internal const val HIDDEN_SECRET = "********"

/** Null when it doesn't run from its jar. */
private val SERVER_VERSION: String? = SettingsService::class.java.`package`?.implementationVersion

private const val UNREADABLE = "The saved value can't be read, so the default is used."

private val RESTART_KEYS: Set<String> =
    SettingsLayout.groups.flatMap { it.rows }.filter { it.field.needsRestart }.flatMapTo(
        mutableSetOf(),
    ) { row -> row.settings.map { it.key } }

/** Reads and changes the settings of the server for the current and the older form of the API. */
@SingleIn(ServerScope::class)
@Inject
class SettingsService(
    private val dao: SettingsDao,
    private val facts: SettingFacts,
    private val actions: SettingActions,
    private val oldSettings: OldSettings,
    private val bus: NotificationBus,
    private val watcher: FileSystemWatcher,
    private val casts: TitleCastDao,
    private val previews: PreviewScheduler,
    private val markers: MarkerScheduler,
    private val loudness: LoudnessScheduler,
    private val scope: CoroutineScope,
) {
    sealed interface Result {
        class Saved(
            val values: SettingValues,
        ) : Result

        class Rejected(
            val rejection: SettingRejection,
        ) : Result

        /** Somebody else changed some of them meanwhile. */
        class Changed(
            val rejection: SettingRejection,
        ) : Result

        class Tried(
            val result: SettingActionResult,
        ) : Result

        data object Forbidden : Result

        data object Unknown : Result
    }

    /** Between reading and saving. */
    private val lock = Mutex()

    /** By key, the values that the server started with, of what was changed since then and is only read at the start. */
    private val startValues = ConcurrentHashMap<String, String>()

    fun getPages(permissions: Set<Permission>): SettingPages = SettingsLayout.visibleTo(permissions).copy(serverVersion = SERVER_VERSION)

    suspend fun getValues(permissions: Set<Permission>): SettingValues {
        val rows = SettingsLayout.groups.filter { it.isVisibleTo(permissions) }.flatMap { it.rows }
        return show(rows)
    }

    private suspend fun show(rows: List<SettingRow>): SettingValues {
        if (rows.isEmpty()) return SettingValues(emptyMap())
        val stored = readStored()
        return SettingValues(rows.associate { it.field.id to describe(it, stored) })
    }

    private suspend fun readStored(): Map<String, StoredSetting> = dao.findAll().associateBy { it.key }

    private fun SettingRow.textsIn(stored: Map<String, StoredSetting>): Map<Setting<*>, String> =
        settings.associateWith { stored[it.key]?.value ?: it.storedDefault }

    private fun SettingRow.versionIn(stored: Map<String, StoredSetting>): String =
        settings.joinToString("-") { (stored[it.key]?.updatedAt ?: 0).toString() }

    /** Null when they can't be read. */
    private fun SettingRow.valuesIn(stored: Map<String, StoredSetting>): List<String>? {
        val values = show(textsIn(stored))
        return if (field.id == ServerSettings.PreferredCard.key) values?.map(facts::findCardId) else values
    }

    private suspend fun describe(
        row: SettingRow,
        stored: Map<String, StoredSetting>,
    ): SettingValue {
        val field = row.field
        val version = row.versionIn(stored)
        val saved = row.valuesIn(stored)
        if (field.type == SettingFieldType.SECRET) {
            val hasValue = !saved?.singleOrNull().isNullOrEmpty()
            return SettingValue(hasValue = hasValue, text = if (hasValue) "Saved" else "Not set", version = version)
        }
        val values = facts.findLockedValue(field.id)?.let(::listOf) ?: saved ?: field.defaults ?: listOf(field.default.orEmpty())
        val first = values.firstOrNull().orEmpty()
        val options = facts.findOptions(field.id, first)
        return SettingValue(
            value = first.takeUnless { field.hasSeveralValues },
            values = values.takeIf { field.hasSeveralValues },
            text = field.textOf(values, options ?: field.options),
            options = options,
            lockedBy = facts.findLock(field.id),
            note = if (saved == null) UNREADABLE else facts.findNote(field.id, first),
            version = version,
        )
    }

    suspend fun save(
        permissions: Set<Permission>,
        changes: List<SettingChange>,
    ): Result {
        val rows = changes.map { it to findRow(it.id) }
        if (rows.any { (_, found) -> found != null && !found.first.isVisibleTo(permissions) }) return Result.Forbidden
        val known = rows.mapNotNull { (change, found) -> found?.let { change to it.second } }
        return lock.withLock {
            val stored = readStored()
            val changed = known.filter { (change, row) -> isConflict(row, change, stored) }.map { it.second }
            if (changed.isNotEmpty()) {
                return Result.Changed(
                    SettingRejection(
                        changed.map { SettingProblem(it.field.id, SettingProblemReason.CHANGED, "Changed on another device.") },
                        changed.associate { it.field.id to describe(it, stored) },
                    ),
                )
            }
            val problems = findUnknown(changes) + known.mapNotNull { (change, row) -> findProblem(row, change, stored) }
            if (problems.isNotEmpty()) return Result.Rejected(SettingRejection(problems))
            val values = known.fold(emptyMap<Setting<*>, String>()) { all, (change, row) -> all + findTexts(row, change, stored) }
            store(values.mapKeys { it.key.key }, stored)
            Result.Saved(show(known.map { it.second }))
        }
    }

    private fun findRow(id: String): Pair<SettingsLayoutGroup, SettingRow>? =
        SettingsLayout.groups.firstNotNullOfOrNull { group -> group.rows.find { it.field.id == id }?.let { group to it } }

    private fun findUnknown(changes: List<SettingChange>): List<SettingProblem> {
        val unknown = changes.filter { findRow(it.id) == null }.map {
            SettingProblem(it.id, SettingProblemReason.UNKNOWN, "The server doesn't have this setting.")
        }
        val repeated = changes.groupingBy { it.id }.eachCount().filterValues { it > 1 }.keys.map {
            SettingProblem(it, SettingProblemReason.INVALID, "Change this only once.")
        }
        return unknown + repeated
    }

    private val SettingChange.isDefault: Boolean get() = value == null && values == null

    private fun SettingChange.entered(): List<String> = values ?: listOfNotNull(value)

    /** Whether it already has this value, however it is stored. Never tells whether a secret was guessed. */
    private fun isSame(
        row: SettingRow,
        change: SettingChange,
        stored: Map<String, StoredSetting>,
    ): Boolean = !change.isDefault && row.field.type != SettingFieldType.SECRET && row.valuesIn(stored) == change.entered()

    private fun isConflict(
        row: SettingRow,
        change: SettingChange,
        stored: Map<String, StoredSetting>,
    ): Boolean = change.version != null && change.version != row.versionIn(stored) && !isSame(row, change, stored)

    private suspend fun findProblem(
        row: SettingRow,
        change: SettingChange,
        stored: Map<String, StoredSetting>,
    ): SettingProblem? {
        val field = row.field
        facts.findLock(field.id)?.let { return SettingProblem(field.id, SettingProblemReason.LOCKED, "$it.") }
        if (isSame(row, change, stored)) return null
        val values = if (change.isDefault) row.show(row.storeDefault()).orEmpty() else checkEntered(row, change) { return it }
        return facts.findProblem(field.id, values)
    }

    private inline fun checkEntered(
        row: SettingRow,
        change: SettingChange,
        reject: (SettingProblem) -> Nothing,
    ): List<String> {
        val field = row.field
        if ((change.values != null) != field.hasSeveralValues) {
            reject(SettingProblem(field.id, SettingProblemReason.INVALID, "Enter a value."))
        }
        val isHidden = field.type == SettingFieldType.SECRET && HIDDEN_SECRET in change.value.orEmpty()
        if (isHidden) reject(SettingProblem(field.id, SettingProblemReason.INVALID, "Enter the whole value again."))
        val checked = field.check(change.entered())
        checked.problem?.let { reject(SettingProblem(field.id, checked.reason, it)) }
        return checked.values
    }

    private fun findTexts(
        row: SettingRow,
        change: SettingChange,
        stored: Map<String, StoredSetting>,
    ): Map<Setting<*>, String> =
        when {
            isSame(row, change, stored) -> emptyMap()
            change.isDefault -> row.storeDefault()
            else -> row.store(row.field.check(change.entered()).values)
        }

    /** Everything that has to happen when [values] change. */
    private suspend fun store(
        values: Map<String, String>,
        stored: Map<String, StoredSetting>,
    ) {
        val changed = values.filter { (key, value) -> stored[key]?.value != value }
        if (changed.isEmpty()) return
        dao.save(changed)
        changed.keys.filter { it in RESTART_KEYS }.forEach { startValues.putIfAbsent(it, stored[it]?.value.orEmpty()) }
        bus.emit(Notification.SettingsChanged)
        // The voice actors of dubs are those of this language.
        if (ServerSettings.Language.key in changed) casts.requestAll()
        // They would only notice it at their next check.
        if (ServerSettings.CreatePreviews.key in changed) previews.wakeUp()
        if (ServerSettings.DetectMarkers.key in changed) markers.wakeUp()
        if (ServerSettings.MeasureLoudness.key in changed) loudness.wakeUp()
        // It can take a while until all folders are watched.
        if (ServerSettings.WatchFiles.key in changed || ServerSettings.WatcherDelay.key in changed) scope.launch { watcher.applySettings() }
    }

    /** How many settings wait for a restart. */
    suspend fun countWaiting(): Int {
        if (startValues.isEmpty()) return 0
        val stored = readStored()
        return startValues.count { (key, value) -> stored[key]?.value != value }
    }

    /** Tries out the values of a form without saving them. */
    suspend fun tryOut(
        permissions: Set<Permission>,
        action: String,
        request: SettingActionRequest,
    ): Result {
        val group = SettingsLayout.groups.find { it.group.testAction == action } ?: return Result.Unknown
        if (!group.isVisibleTo(permissions)) return Result.Forbidden
        val changes = request.values.associateBy { it.id }
        val unknown = changes.keys - group.rows.map { it.field.id }.toSet()
        val stored = readStored()
        val problems = unknown.map { SettingProblem(it, SettingProblemReason.UNKNOWN, "This isn't part of the test.") } +
            group.rows.mapNotNull { row -> changes[row.field.id]?.let { findProblem(row, it, stored) } }
        if (problems.isNotEmpty()) return Result.Rejected(SettingRejection(problems))
        val values = group.rows.associate { row ->
            val change = changes[row.field.id]
            val value = when {
                change == null -> row.valuesIn(stored)?.firstOrNull()
                change.isDefault -> null
                else -> row.field.check(change.entered()).value
            }
            row.field.id to value.orEmpty()
        }
        return Result.Tried(actions.run(action, values))
    }

    /** @param tier null for all. */
    suspend fun findOld(tier: String?): List<SettingView> = dao.findAll().filter { tier == null || it.tier == tier }.map(oldSettings::show)

    suspend fun findOldByKey(key: String): SettingView? = dao.findAll().find { it.key == key }?.let(oldSettings::show)

    /** @return the new setting or why it stays as it is, null when there is none. */
    suspend fun updateOld(
        key: String,
        value: String,
    ): OldSettings.Result? = changeOld(key) { row -> oldSettings.check(row, value) }

    suspend fun resetOld(key: String): OldSettings.Result? = changeOld(key) { row -> oldSettings.checkReset(row) }

    private suspend fun changeOld(
        key: String,
        check: suspend (StoredSetting) -> OldSettings.Check,
    ): OldSettings.Result? =
        lock.withLock {
            val stored = readStored()
            val row = stored[key] ?: return null
            when (val checked = check(row)) {
                is OldSettings.Check.Rejected -> {
                    OldSettings.Result.Rejected(checked.text)
                }

                is OldSettings.Check.Accepted -> {
                    store(mapOf(key to checked.text), stored)
                    findOldByKey(key)?.let(OldSettings.Result::Saved)
                }
            }
        }
}
