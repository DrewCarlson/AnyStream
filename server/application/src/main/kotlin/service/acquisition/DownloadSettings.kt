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
package anystream.service.acquisition

import anystream.acquisition.KnownSecrets
import anystream.acquisition.SecretStore
import anystream.acquisition.download.DownloadClients
import anystream.config.AnyStreamConfig
import anystream.db.CONFIGURATION_TAKEN_OVER_SETTING
import anystream.db.DownloadClientDao
import anystream.db.SettingsDao
import anystream.db.USENET_LIMITS_SETTING
import anystream.di.ServerScope
import anystream.json
import anystream.models.DownloadClientId
import anystream.models.DownloadClientRow
import anystream.models.DownloadClientType
import anystream.models.DownloadProtocol
import anystream.models.api.DownloadClientBody
import anystream.models.api.DownloadClientCheck
import anystream.models.api.DownloadClientInfo
import anystream.models.api.DownloadClientSettings
import anystream.models.api.PathMapping
import anystream.models.api.roundUpToMinutes
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.Url
import kotlinx.serialization.encodeToString
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** A login in an address, which would be shown with it. */
private val ADDRESS_LOGIN = Regex("(?<=://)[^/@]*@")

/** Stores the settings of the download clients. [DownloadClients] uses them. */
@SingleIn(ServerScope::class)
@Inject
class DownloadSettings(
    private val config: AnyStreamConfig,
    private val dao: DownloadClientDao,
    private val serverSettings: SettingsDao,
    private val secrets: SecretStore,
    private val knownSecrets: KnownSecrets,
    private val clients: DownloadClients,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Has to run before anything is logged about the clients. */
    suspend fun start() {
        takeOverConfiguration()
        raiseUnusedLimits()
        dao.findAll().forEach { clients.readSecret(it) }
    }

    suspend fun findAll(): List<DownloadClientInfo> = dao.findAll().map { it.toInfo() }

    /**
     * Whether the login has to be entered again, as the present one is only for the program that it was entered for. Else it
     * could be sent to any address.
     */
    suspend fun needsLogin(
        id: DownloadClientId,
        body: DownloadClientBody,
    ): Boolean {
        val stored = dao.find(id) ?: return false
        return body.secret == null && stored.secret != null && !body.settings.isSameProgram(stored)
    }

    private fun DownloadClientSettings.isSameProgram(stored: DownloadClientRow): Boolean {
        if (type != stored.type) return false
        val address = Url(url.trim())
        val present = Url(stored.url)
        return address.protocol == present.protocol && address.host.equals(present.host, ignoreCase = true) && address.port == present.port
    }

    /** The settings must be valid, see [findProblem]. */
    suspend fun create(body: DownloadClientBody): DownloadClientInfo = save(body.toRow(stored = null))

    /** Null when it doesn't exist. */
    suspend fun update(
        id: DownloadClientId,
        body: DownloadClientBody,
    ): DownloadClientInfo? = dao.find(id)?.let { save(body.toRow(it)) }

    /** Its downloads stay in the client. */
    suspend fun delete(id: DownloadClientId): Boolean = dao.delete(id).also { clients.forget(id) }

    /** Tries settings that don't have to be saved. */
    suspend fun check(body: DownloadClientBody): DownloadClientCheck = clients.test(body.toRow(stored = body.id?.let { dao.find(it) }))

    private suspend fun save(row: DownloadClientRow): DownloadClientInfo {
        dao.save(row)
        clients.forget(row.id)
        return row.toInfo()
    }

    private fun DownloadClientBody.toRow(stored: DownloadClientRow?): DownloadClientRow {
        val type = checkNotNull(settings.type)
        return DownloadClientRow(
            id = stored?.id ?: DownloadClientId(ObjectId.next()),
            type = type,
            protocol = type.protocol,
            name = settings.name.trim(),
            isEnabled = settings.isEnabled,
            url = settings.url.trim().trimEnd('/'),
            // SABnzbd only has a key.
            username = settings.username?.trim()?.takeIf { type != DownloadClientType.SABNZBD },
            secret = when (val text = secret) {
                null -> stored?.secret?.takeIf { settings.isSameProgram(stored) }
                "" -> null
                else -> secrets.encrypt(text).also { knownSecrets.hide(text) }
            },
            category = settings.category.trim(),
            // It has a folder for each category instead, which can only be changed there.
            folder = settings.folder?.trim()?.takeIf { it.isNotEmpty() && type != DownloadClientType.SABNZBD },
            pathMappings = json.encodeToString(settings.pathMappings.map { PathMapping(it.client.trim(), it.server.trim()) }),
            ratioGoal = settings.ratioGoal,
            seedMinutesGoal = settings.seedMinutesGoal,
            seeds = settings.seeds,
            seedsPrivate = settings.seedsPrivate,
            metadataLimitMinutes = limitOf(settings.metadataLimitMinutes, settings.metadataLimitSeconds, stored?.metadataLimitMinutes),
            startLimitMinutes = limitOf(settings.startLimitMinutes, settings.startLimitSeconds, stored?.startLimitMinutes),
            stalledLimitMinutes = limitOf(settings.stalledLimitMinutes, settings.stalledLimitSeconds, stored?.stalledLimitMinutes),
            removesFinished = settings.removesFinished,
            createdAt = stored?.createdAt ?: Clock.System.now(),
        )
    }

    private fun DownloadClientRow.toInfo(): DownloadClientInfo =
        DownloadClientInfo(
            id = id,
            settings = DownloadClientSettings(
                type = type,
                name = name,
                isEnabled = isEnabled,
                url = url,
                username = username,
                category = category,
                folder = folder,
                pathMappings = readPathMappings(),
                ratioGoal = ratioGoal,
                seedMinutesGoal = seedMinutesGoal,
                seeds = seeds,
                seedsPrivate = seedsPrivate,
                metadataLimitMinutes = metadataLimitMinutes.minutes.roundUpToMinutes(),
                startLimitMinutes = startLimitMinutes.minutes.roundUpToMinutes(),
                stalledLimitMinutes = stalledLimitMinutes.minutes.roundUpToMinutes(),
                removesFinished = removesFinished,
                metadataLimitSeconds = metadataLimitMinutes.toSeconds(),
                startLimitSeconds = startLimitMinutes.toSeconds(),
                stalledLimitSeconds = stalledLimitMinutes.toSeconds(),
            ),
            hasSecret = secret != null,
            needsSecret = secret != null && clients.readSecret(this) == null,
        )

    /**
     * Limits of Usenet did nothing before, so a short one may just have been tried out, and would suddenly end downloads that work.
     * Only once, as everything that is saved from now on is meant.
     */
    private suspend fun raiseUnusedLimits() {
        if (serverSettings.getText(USENET_LIMITS_SETTING) == "true") return
        dao.findAll().filter { it.protocol == DownloadProtocol.USENET }.forEach { client ->
            val raised = client.copy(
                startLimitMinutes = maxOf(client.startLimitMinutes, LIMIT_DEFAULTS.startLimit / 1.minutes),
                stalledLimitMinutes = maxOf(client.stalledLimitMinutes, LIMIT_DEFAULTS.stalledLimit / 1.minutes),
            )
            if (raised != client) dao.save(raised)
        }
        serverSettings.saveUsenetLimitsUsed()
    }

    /** Only once, so that a client which was changed or deleted in the settings doesn't come back with the next start. */
    private suspend fun takeOverConfiguration() {
        val configured = config.qbittorrent ?: return
        if (serverSettings.getText(CONFIGURATION_TAKEN_OVER_SETTING) == "true") return
        if (dao.findAll().none { it.type == DownloadClientType.QBITTORRENT }) {
            val settings = DownloadClientSettings(
                type = DownloadClientType.QBITTORRENT,
                name = "qBittorrent",
                url = configured.url.replace(ADDRESS_LOGIN, ""),
                username = configured.user,
            )
            create(DownloadClientBody(settings, secret = configured.password))
            logger.info("The qBittorrent of the configuration was added to the settings, where it can be changed from now on")
        }
        serverSettings.saveConfigurationTakenOver()
    }
}

private val LIMIT_DEFAULTS = DownloadClientSettings(type = null, name = "", url = "")

/** In minutes. An older client sends the rounded limit back, which is no change then. */
private fun limitOf(
    minutes: Int,
    seconds: Int?,
    stored: Double?,
): Double =
    when {
        seconds != null -> seconds.seconds / 1.minutes
        stored != null && stored.minutes.roundUpToMinutes() == minutes -> stored
        else -> minutes.toDouble()
    }

private fun Double.toSeconds(): Int =
    minutes.inWholeSeconds
        .coerceAtMost(Int.MAX_VALUE.toLong())
        .toInt()

private fun DownloadClientRow.readPathMappings(): List<PathMapping> = json.decodeFromString(pathMappings)
