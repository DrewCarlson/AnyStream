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
package anystream.routes

import anystream.db.MATCHING_VERSION_SETTING
import anystream.db.tables.references.SETTING
import anystream.di.ServerScope
import anystream.models.Permission
import anystream.models.api.SettingUpdateRequest
import anystream.models.api.SettingView
import anystream.service.dlna.DlnaSettings
import anystream.util.DEVICE_ONLY
import anystream.util.parseNetwork
import anystream.util.splitNetworks
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.BadRequest
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import kotlinx.coroutines.future.await
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.drewcarlson.ktor.permissions.withPermission
import org.jooq.DSLContext
import org.jooq.Record
import java.nio.file.FileSystem
import kotlin.io.path.isDirectory

/** Tells users that there is a value, which is never sent to them. */
private const val HIDDEN_SECRET = "********"

private val settingJson = Json { ignoreUnknownKeys = true }

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class SettingsRoutes(
    private val db: DSLContext,
    private val dlnaSettings: DlnaSettings,
    private val fs: FileSystem,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/settings") {
            authenticate {
                withPermission(Permission.ConfigureSystem) {
                    get { listSettings() }
                    get("/{key}") { getSetting() }
                }
            }
            // Some decide who can watch without a login, which would outlive a revoked key.
            authenticate(DEVICE_ONLY) {
                withPermission(Permission.ConfigureSystem) {
                    route("/{key}") {
                        put { updateSetting() }
                        post("/reset") { resetSetting() }
                    }
                }
            }
        }
    }

    private suspend fun RoutingContext.listSettings() {
        val tier = call.parameters["tier"]
        val select = db
            .select(
                SETTING.KEY,
                SETTING.VALUE,
                SETTING.TYPE,
                SETTING.TIER,
                SETTING.CATEGORY,
                SETTING.TITLE,
                SETTING.DESCRIPTION,
                SETTING.DEFAULT_VALUE,
                SETTING.CONSTRAINTS,
                SETTING.UPDATED_AT,
            ).from(SETTING)
            .where(SETTING.KEY.ne(MATCHING_VERSION_SETTING))
        val query = if (tier != null) select.and(SETTING.TIER.eq(tier)) else select
        val rows = query
            .orderBy(SETTING.TIER, SETTING.CATEGORY, SETTING.KEY)
            .fetchAsync()
            .await()
        call.respond(rows.map(::recordToView))
    }

    private suspend fun RoutingContext.getSetting() {
        val key = call.parameters["key"] ?: return call.respond(UnprocessableEntity)
        val view = readSetting(key) ?: return call.respond(NotFound)
        call.respond(view)
    }

    private suspend fun RoutingContext.updateSetting() {
        val key = call.parameters["key"] ?: return call.respond(UnprocessableEntity)
        val current = readSetting(key) ?: return call.respond(NotFound)
        val request = call.receive<SettingUpdateRequest>()
        // The user saved what the server shows instead of the secret.
        if (current.value == HIDDEN_SECRET && request.value == HIDDEN_SECRET) return call.respond(current)
        val rejection = validate(current, request.value, fs) ?: dlnaSettings.findRejection(key, request.value)
        if (rejection != null) {
            return call.respond(BadRequest, rejection)
        }
        val now = System.currentTimeMillis()
        db
            .update(SETTING)
            .set(SETTING.VALUE, request.value)
            .set(SETTING.UPDATED_AT, now)
            .where(SETTING.KEY.eq(key))
            .executeAsync()
            .await()
        call.respond(current.copy(value = request.value, updatedAt = now).hideSecret())
    }

    private suspend fun RoutingContext.resetSetting() {
        val key = call.parameters["key"] ?: return call.respond(UnprocessableEntity)
        val current = readSetting(key) ?: return call.respond(NotFound)
        val now = System.currentTimeMillis()
        db
            .update(SETTING)
            .set(SETTING.VALUE, current.defaultValue)
            .set(SETTING.UPDATED_AT, now)
            .where(SETTING.KEY.eq(key))
            .executeAsync()
            .await()
        call.respond(current.copy(value = current.defaultValue, updatedAt = now))
    }

    private suspend fun readSetting(key: String): SettingView? {
        return db
            .select(
                SETTING.KEY,
                SETTING.VALUE,
                SETTING.TYPE,
                SETTING.TIER,
                SETTING.CATEGORY,
                SETTING.TITLE,
                SETTING.DESCRIPTION,
                SETTING.DEFAULT_VALUE,
                SETTING.CONSTRAINTS,
                SETTING.UPDATED_AT,
            ).from(SETTING)
            .where(SETTING.KEY.eq(key))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.let(::recordToView)
    }
}

private fun recordToView(record: Record): SettingView =
    SettingView(
        key = record.get(SETTING.KEY) ?: "",
        value = record.get(SETTING.VALUE) ?: "",
        type = record.get(SETTING.TYPE) ?: "",
        tier = record.get(SETTING.TIER) ?: "",
        category = record.get(SETTING.CATEGORY) ?: "",
        title = record.get(SETTING.TITLE) ?: "",
        description = record.get(SETTING.DESCRIPTION) ?: "",
        defaultValue = record.get(SETTING.DEFAULT_VALUE) ?: "",
        constraints = record.get(SETTING.CONSTRAINTS),
        updatedAt = record.get(SETTING.UPDATED_AT) ?: 0L,
    ).hideSecret()

private fun SettingView.hideSecret(): SettingView {
    val isSecret = parseConstraints(constraints)?.get("secret")?.jsonPrimitive?.contentOrNull == "true"
    return if (isSecret && value.isNotEmpty()) copy(value = HIDDEN_SECRET) else this
}

/**
 * Returns a human-readable rejection reason when [value] is invalid for
 * [setting], or `null` when the value is acceptable. Validation is intentionally
 * minimal: type checks plus enum membership.
 */
private fun validate(
    setting: SettingView,
    value: String,
    fs: FileSystem,
): String? {
    when (setting.type) {
        "bool" -> {
            if (value != "true" && value != "false") {
                return "Enter 'true' or 'false'"
            }
        }

        "int" -> {
            val n = value.toIntOrNull() ?: return "Enter a whole number"
            val constraints = parseConstraints(setting.constraints)
            val min = constraints
                ?.get("min")
                ?.jsonPrimitive
                ?.contentOrNull
                ?.toIntOrNull()
            val max = constraints
                ?.get("max")
                ?.jsonPrimitive
                ?.contentOrNull
                ?.toIntOrNull()
            if (min != null && n < min) return "Enter $min or more"
            if (max != null && n > max) return "Enter $max or less"
        }

        "enum" -> {
            val constraints = parseConstraints(setting.constraints)
                ?: return "enum constraints missing"
            val members: JsonArray = constraints["members"]?.jsonArray
                ?: constraints["values"]?.jsonArray
                ?: return "enum constraints missing 'members'"
            val allowed = members.mapNotNull { it.jsonPrimitive.contentOrNull }
            if (value !in allowed) {
                return "Choose one of: ${allowed.joinToString()}"
            }
        }

        "string" -> {
            val format = parseConstraints(setting.constraints)?.get("format")?.jsonPrimitive?.contentOrNull
            val invalid = if (format == "networks") splitNetworks(value).firstOrNull { parseNetwork(it) == null } else null
            if (invalid != null) return "'$invalid' isn't a valid address or network. Use a format like 10.0.0.2 or 10.0.0.0/8."
            val folder = value.trim().trim('"')
            if (format == "folder" && folder.isNotEmpty() && runCatching { fs.getPath(folder).isDirectory() }.getOrDefault(false).not()) {
                return "The server can't find this folder. Check the path."
            }
        }
        // duration, json: accept as-is for now.
    }
    return null
}

private fun parseConstraints(raw: String?): JsonObject? {
    if (raw.isNullOrBlank()) return null
    return runCatching { settingJson.parseToJsonElement(raw).jsonObject }.getOrNull()
}
