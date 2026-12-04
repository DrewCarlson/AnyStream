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

import anystream.db.UnusableDatabaseException
import anystream.di.ServerScope
import anystream.models.Permission
import anystream.models.api.BackupReason
import anystream.service.backup.DatabaseBackups
import anystream.util.DEVICE_ONLY
import anystream.util.logger
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.ContentDisposition
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondPath
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.util.getOrFail
import org.drewcarlson.ktor.permissions.withPermission
import java.io.IOException
import java.sql.SQLException

/** Only for administrators, as backups contain the password hashes of all users. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class BackupRoutes(
    private val backups: DatabaseBackups,
) : RoutingController {
    override fun init(parent: Route) {
        parent.apply {
            authenticate(DEVICE_ONLY) {
                withPermission(Permission.Global) {
                    route("/admin/backups") {
                        get { call.respond(backups.get()) }
                        post { explainFailure { call.respond(backups.create(BackupReason.MANUAL)) } }
                        delete("/restore") {
                            backups.cancelRestore()
                            call.respond(OK)
                        }
                        route("/{name}") {
                            get { downloadBackup() }
                            delete { explainFailure { call.respond(if (backups.delete(backupName())) OK else NotFound) } }
                            post("/restore") {
                                explainFailure { call.respond(if (backups.prepareRestore(backupName())) OK else NotFound) }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun RoutingContext.backupName() = call.parameters.getOrFail("name")

    private suspend fun RoutingContext.downloadBackup() {
        val backup = backups.find(backupName()) ?: return call.respond(NotFound)
        call.response.header(
            HttpHeaders.ContentDisposition,
            ContentDisposition.Attachment.withParameter(ContentDisposition.Parameters.FileName, backupName()).toString(),
        )
        call.respondPath(backup)
    }

    /** Answers with the reason when it is one that administrators can do something about. */
    private suspend fun RoutingContext.explainFailure(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            // SQLite writes the backups.
            if (e !is IOException && e !is SQLException) throw e
            logger.warn("The backup failed", e)
            val message = if (e is UnusableDatabaseException) e.message else "The files can't be written: ${e.message}"
            call.respondText(message.orEmpty(), status = UnprocessableEntity)
        }
    }
}
