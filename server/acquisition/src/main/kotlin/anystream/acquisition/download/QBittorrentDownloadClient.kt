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
package anystream.acquisition.download

import anystream.acquisition.provider.ReleaseProtocol
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import qbittorrent.QBittorrentClient
import qbittorrent.QBittorrentException
import qbittorrent.models.ContentLayout
import qbittorrent.models.QBittorrentPrefs
import qbittorrent.models.ShareLimitAction
import qbittorrent.models.ShareLimits
import qbittorrent.models.StopCondition
import qbittorrent.models.Torrent
import qbittorrent.models.TorrentFile
import qbittorrent.models.preferences.MaxRatioAction
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val TIMEOUT = 25.seconds
private val CONNECT_TIMEOUT = 10.seconds
private val FREE_SPACE_TIMEOUT = 5.seconds

/** Of qBittorrent 5.0. Older ones have other names for starting and stopping. */
private val MIN_API_VERSION = listOf(2, 11)

/** It shows a torrent a moment after it accepted it. */
private const val LOOKUPS = 20
private val LOOKUP_WAIT = 500.milliseconds

/** What qBittorrent says when it doesn't know how long it takes. */
private const val ENDLESS_SECONDS = 8_640_000L
private const val PRIORITY_SKIPPED = 0

/** Every download has a tag of its own, which qBittorrent keeps in its list without a torrent. */
private const val OWN_TAG = "anystream-"
private const val LOG_REASON = "Reason: \""

/** qBittorrent 5.0 and newer. Its answers can have passkeys and passwords, so exceptions never have them or their cause. */
class QBittorrentDownloadClient internal constructor(
    private val config: DownloadClientConfig,
    engine: HttpClientEngine,
    private val guard: LoginGuard,
    private val lookupWait: Duration = LOOKUP_WAIT,
) : DownloadClient {
    constructor(config: DownloadClientConfig, engine: HttpClientEngine) : this(config, engine, LoginGuard())

    override val id: String = config.id
    override val name: String = config.name
    override val protocol: ReleaseProtocol = ReleaseProtocol.TORRENT
    override val abilities: DownloadClientAbilities = DownloadClientAbilities().apply {
        canWaitForStart = true
        canSkipFiles = true
        canChooseFolder = true
        listsFinalFiles = true
        seeds = true
        deletesFinishedFiles = true
    }

    private val hasApiKey = config.username == null && config.secret != null
    private val client: QBittorrentClient = run {
        val http = HttpClient(engine) {
            install(HttpTimeout) {
                requestTimeoutMillis = TIMEOUT.inWholeMilliseconds
                connectTimeoutMillis = CONNECT_TIMEOUT.inWholeMilliseconds
            }
        }
        if (hasApiKey) {
            QBittorrentClient.withApiKey(config.url, config.secret.orEmpty(), httpClient = http)
        } else {
            QBittorrentClient(config.url, config.username.orEmpty(), config.secret.orEmpty(), httpClient = http)
        }
    }
    private val adding = Mutex()

    @Volatile
    private var isConnected = false

    /** Why torrents failed, by [failureKey]. */
    @Volatile
    private var failures: Map<String, String> = emptyMap()

    override suspend fun check(): DownloadClientStatus =
        ask(isCheck = true) {
            val status = DownloadClientStatus(getVersion().trim().removePrefix("v"))
            status.isCategoryMissing = !addCategory()
            status.categories = getCategories().map { it.name }.sorted()
            status.folder = findFolder()
            val preferences = findPreferences()
            if (preferences == null) {
                status.warnings = listOf("Its settings couldn't be read. Check that it doesn't remove torrents by itself.")
            } else {
                status.removesDownloads = preferences.removesTorrents()
            }
            status.freeBytes = readFreeBytes()
            status
        }

    override suspend fun add(request: DownloadRequest): String {
        val source = request.source
        val magnetLink = source.magnetLink
        val torrentFile = source.torrentFile
        val hashes = when {
            source.protocol != ReleaseProtocol.TORRENT -> failWith(
                DownloadClientProblem.NOT_SUPPORTED,
                "qBittorrent only downloads torrents",
            )

            magnetLink != null -> findMagnetHashes(magnetLink)

            torrentFile != null -> findTorrentFileHashes(torrentFile)

            else -> emptySet()
        }
        if (hashes.isEmpty()) failWith(DownloadClientProblem.INVALID_SOURCE, "It's neither a magnet link nor a torrent file")

        return adding.withLock {
            ask {
                findAdded(request.tag, hashes)?.let { return@ask it }
                addCategory()
                val saveFolder = request.folder ?: findFolder()
                val result = addTorrent {
                    if (magnetLink != null) urls += magnetLink else rawTorrents["${request.tag}.torrent"] = torrentFile!!
                    category = config.category
                    tags += request.tag
                    savepath = saveFolder
                    autoTMM = false
                    contentLayout = ContentLayout.ORIGINAL
                    // The files of a torrent file are known at once, so nothing has to be loaded for them.
                    stopped = request.waitsForStart && torrentFile != null
                    stopCondition = if (request.waitsForStart && magnetLink != null) StopCondition.METADATA_RECEIVED else StopCondition.NONE
                    if (request.isManaged) {
                        // Else the settings of qBittorrent could remove it before its import.
                        ratioLimit = ShareLimits.NO_RATIO_LIMIT
                        seedingTimeLimit = ShareLimits.NO_TIME_LIMIT
                        inactiveSeedingTimeLimit = ShareLimits.NO_TIME_LIMIT
                        shareLimitAction = ShareLimitAction.STOP
                    }
                }
                if (result.status == qbittorrent.models.AddTorrentResult.Status.REFUSED) {
                    findAdded(request.tag, hashes)?.let { return@ask it }
                    failWith(DownloadClientProblem.REFUSED, "qBittorrent didn't accept the torrent")
                }
                repeat(LOOKUPS) {
                    findAdded(request.tag, hashes)?.let { return@ask it }
                    delay(lookupWait)
                }
                failWith(DownloadClientProblem.UNEXPECTED_ANSWER, "qBittorrent accepted the torrent, but doesn't have it")
            }
        }
    }

    /** By the tag first, because the hash of a torrent can change when its metadata arrives. */
    private suspend fun QBittorrentClient.findAdded(
        tag: String,
        hashes: Set<String>,
    ): String? {
        val torrents = getTorrents()
        torrents.find { tag in it.tags }?.let { return it.hash.lowercase() }
        val known = torrents.find { torrent -> torrent.findHashes().any(hashes::contains) } ?: return null
        throw AlreadyAddedException(known.hash.lowercase())
    }

    override suspend fun list(onlyOwn: Boolean): List<ClientDownload> =
        ask {
            getTorrents(category = if (onlyOwn) config.category else null)
                // It also sends those in categories below this one.
                .filter { !onlyOwn || it.category == config.category }
                .toDownloads()
        }

    override suspend fun find(
        tag: String?,
        ids: Set<String>,
        infoHashes: Set<String>,
    ): List<ClientDownload> {
        val hashes = (ids + infoHashes).mapNotNull(::parseTorrentHash).toSet()
        if (tag == null && hashes.isEmpty()) return emptyList()
        // Asking for hashes only finds the one that qBittorrent uses as the id.
        return ask {
            (if (hashes.isEmpty()) getTorrents(tag = tag) else getTorrents())
                .filter { torrent -> (tag != null && tag in torrent.tags) || torrent.findHashes().any(hashes::contains) }
                .toDownloads()
        }
    }

    /** Only looks for the torrent when it has another id by now, as the files of many torrents are asked for in a row. */
    override suspend fun findFiles(id: String): List<ClientFile> {
        val hash = parseTorrentHash(id) ?: throw notFound()
        val files = ask {
            try {
                getTorrentFiles(hash)
            } catch (e: QBittorrentException) {
                if (e.response?.status == HttpStatusCode.NotFound) null else throw e
            }
        }
        return (files ?: askAbout(id) { getTorrentFiles(it) }).map(::toFile)
    }

    override suspend fun start(
        id: String,
        skippedFiles: Set<Int>,
    ) = askAbout(id) { hash ->
        if (skippedFiles.isNotEmpty()) setFilePriority(hash, skippedFiles.sorted(), PRIORITY_SKIPPED)
        failures = failures.filterKeys { !it.startsWith(hash) }
        startTorrents(listOf(hash))
    }

    override suspend fun pause(id: String) = askAbout(id) { hash -> stopTorrents(listOf(hash)) }

    override suspend fun resume(id: String) = start(id, skippedFiles = emptySet())

    /** Starting is not enough when it misses files, it doesn't look for them again by itself. */
    override suspend fun retry(id: String) {
        askAbout(id) { hash -> if (findTorrent(hash)?.state == Torrent.State.MISSING_FILES) recheckTorrents(listOf(hash)) }
        resume(id)
        askAbout(id) { hash ->
            repeat(LOOKUPS) {
                if (findTorrent(hash)?.state != Torrent.State.MISSING_FILES) return@askAbout
                delay(lookupWait)
            }
        }
    }

    override suspend fun findFreeBytes(): Long? = ask { readFreeBytes() }

    override suspend fun remove(
        id: String,
        withFiles: Boolean,
    ) {
        ask {
            val torrent = findTorrent(id) ?: return@ask
            deleteTorrents(listOf(torrent.hash), deleteFiles = withFiles)
            failures -= torrent.failureKey
            val tags = torrent.tags.filter { it.startsWith(OWN_TAG) }
            if (tags.isEmpty()) return@ask
            try {
                // A person can have used one for others, which would lose it.
                val others = getTorrents().filter { it.hash != torrent.hash }.flatMapTo(HashSet()) { it.tags }
                val unused = tags - others
                if (unused.isNotEmpty()) deleteTags(unused)
            } catch (_: QBittorrentException) {
                // The download is gone, which is what counts.
            }
        }
    }

    override fun close() = client.close()

    private suspend fun List<Torrent>.toDownloads(): List<ClientDownload> {
        val failed = filter { it.state == Torrent.State.ERROR }
        val known = failures
        val unknown = failed.filter { it.failureKey !in known }
        val found = if (unknown.isEmpty()) known else known + client.findFailures(unknown)
        // They can fail for another reason after they were started again.
        failures = found - filter { it.state != Torrent.State.ERROR }.mapTo(HashSet()) { it.failureKey }
        return map { torrent -> toDownload(torrent, found[torrent.failureKey].orEmpty()) }
    }

    /** The reasons are only in its log. */
    private suspend fun QBittorrentClient.findFailures(torrents: List<Torrent>): Map<String, String> {
        val entries = try {
            getLogs(normal = false, info = false)
        } catch (_: QBittorrentException) {
            return emptyMap()
        }
        return buildMap {
            torrents.forEach { torrent ->
                // An older entry can be of the same torrent in another folder.
                val message = entries
                    .filter { it.timestamp >= torrent.addedOn && "\"${torrent.name}\"" in it.message }
                    .lastOrNull { torrent.contentPath in it.message }
                    ?.message ?: return@forEach
                put(torrent.failureKey, message.substringAfterLast(LOG_REASON).removeSuffix("\""))
            }
        }
    }

    private fun toDownload(
        torrent: Torrent,
        error: String,
    ): ClientDownload {
        val isOwn = torrent.category == config.category
        return ClientDownload(torrent.hash.lowercase(), torrent.name, stateOf(torrent, isOwn)).apply {
            tags = torrent.tags.toSet()
            category = torrent.category.ifEmpty { null }
            this.isOwn = isOwn
            sizeBytes = torrent.size.coerceAtLeast(0)
            leftBytes = torrent.amountLeft.coerceAtLeast(0)
            isQueued = torrent.state == Torrent.State.QUEUED_DL
            bytesPerSecond = torrent.dlspeed
            uploadBytesPerSecond = torrent.uploadSpeed
            secondsLeft = torrent.eta.takeIf { it in 0 until ENDLESS_SECONDS && state == ClientDownloadState.DOWNLOADING }
            addedAt = torrent.addedOn.takeIf { it > 0 }?.let(Instant::fromEpochSeconds)
            folder = torrent.findFolder(state.isComplete)
            finalFolder = torrent.savePath.ifEmpty { null }.takeIf { it != folder }
            if (state == ClientDownloadState.FAILED) {
                failure = failureOf(error)
                message = cleanClientText(error, config.secret).ifEmpty { null }
            }
            infoHashes = torrent.findHashes()
            seeders = maxOf(torrent.seedsInSwarm, torrent.connectedSeeds, 0)
            ratio = torrent.ratio.toDouble().coerceAtLeast(0.0)
            seededSeconds = torrent.seedingTime
            isPrivate = torrent.isPrivate
        }
    }

    private suspend fun QBittorrentClient.findFolder(): String {
        config.folder?.let { return it }
        val folder = getDefaultSavePath().trim()
        val path = getCategories().find { it.name == config.category }?.savePath.orEmpty()
        return if (isAbsoluteClientPath(path)) path else joinClientPath(folder, path.ifEmpty { config.category })
    }

    /** Returns false when it's missing and can't be added. */
    private suspend fun QBittorrentClient.addCategory(): Boolean {
        if (getCategories().any { it.name == config.category }) return true
        return try {
            createCategory(config.category, config.folder.orEmpty())
            true
        } catch (e: QBittorrentException) {
            // Others mean that the connection has a problem.
            if (e.response?.status != HttpStatusCode.Conflict && e.response?.status != HttpStatusCode.BadRequest) throw e
            false
        }
    }

    /** Null when it has settings that aren't known yet. */
    private suspend fun QBittorrentClient.findPreferences(): QBittorrentPrefs? =
        try {
            getPreferences()
        } catch (e: QBittorrentException) {
            if (e.response != null || e.isConnectionError()) throw e
            null
        }

    private suspend fun QBittorrentClient.readFreeBytes(): Long? =
        try {
            withTimeoutOrNull(FREE_SPACE_TIMEOUT) { getMainData().serverState.freeSpace }
        } catch (_: QBittorrentException) {
            null
        }

    /** qBittorrent accepts changes of torrents that it doesn't have, and takes "all" for every torrent. */
    private suspend fun <T> askAbout(
        id: String,
        request: suspend QBittorrentClient.(hash: String) -> T,
    ): T =
        ask {
            val torrent = findTorrent(id) ?: throw notFound()
            try {
                request(torrent.hash)
            } catch (e: QBittorrentException) {
                throw if (e.response?.status == HttpStatusCode.NotFound) notFound() else e
            }
        }

    /** Also by the hash that it had as a magnet link. qBittorrent uses the newer one of a torrent that has two. */
    private suspend fun QBittorrentClient.findTorrent(id: String): Torrent? {
        val hash = parseTorrentHash(id) ?: return null
        return getTorrents(hashes = listOf(hash)).firstOrNull() ?: getTorrents().find { hash in it.findHashes() }
    }

    private suspend fun <T> ask(
        isCheck: Boolean = false,
        request: suspend QBittorrentClient.() -> T,
    ): T =
        guard.ask(isCheck) {
            if (isCheck) isConnected = false
            connect(isCheck)
            try {
                client.request()
            } catch (e: QBittorrentException) {
                val status = e.response?.status
                if (status != HttpStatusCode.Forbidden && status != HttpStatusCode.Unauthorized) throw e.translate()
                // The password was changed, or the address is blocked. The next login tells which one.
                isConnected = false
                throw if (hasApiKey) loginRefused() else LoginBlockedException("qBittorrent refused the request")
            }
        }

    /** Signs in once by itself, because later requests don't tell why they are refused. */
    private suspend fun connect(isCheck: Boolean) {
        if (isConnected) return
        guard.signIn(isCheck, isNeeded = { !isConnected }) {
            val version = try {
                client.login()
                client.getApiVersion()
            } catch (e: QBittorrentException) {
                throw e.translateLogin()
            }
            val numbers = version.trim().split('.').map { it.toIntOrNull() ?: throw unexpectedAnswer() }
            val difference = numbers.zip(MIN_API_VERSION).map { (number, minimum) -> number.compareTo(minimum) }.find { it != 0 } ?: 0
            if (difference < 0) failWith(DownloadClientProblem.VERSION_TOO_OLD, "qBittorrent has to be 5.0 or newer")
            isConnected = true
        }
    }

    private fun QBittorrentException.translateLogin(): DownloadClientException {
        val status = response?.status
        return when {
            status == HttpStatusCode.Unauthorized -> loginRefused()
            status == HttpStatusCode.Forbidden && hasApiKey -> loginRefused()
            status == HttpStatusCode.Forbidden -> LoginBlockedException("qBittorrent blocks the server after too many wrong logins")
            status?.isSuccess() == true && message.trim().equals("Fails.", ignoreCase = true) -> loginRefused()
            else -> translate()
        }
    }
}

private fun notFound() = DownloadClientException(DownloadClientProblem.NOT_FOUND, "qBittorrent doesn't have this torrent")

private fun loginRefused() = DownloadClientException(DownloadClientProblem.LOGIN_REFUSED, "qBittorrent refused the login")

private fun unexpectedAnswer(detail: String = "") =
    DownloadClientException(DownloadClientProblem.UNEXPECTED_ANSWER, "qBittorrent sent an unexpected answer$detail")

private fun failWith(
    problem: DownloadClientProblem,
    message: String,
): Nothing = throw DownloadClientException(problem, message)

private fun QBittorrentException.translate(): DownloadClientException {
    val status = response?.status
    return when {
        status == null && isConnectionError() -> {
            DownloadClientException(DownloadClientProblem.UNREACHABLE, "qBittorrent can't be reached (${cause?.javaClass?.simpleName})")
        }

        status == null -> {
            unexpectedAnswer(" (${cause?.javaClass?.simpleName})")
        }

        status == HttpStatusCode.UnsupportedMediaType -> {
            DownloadClientException(DownloadClientProblem.INVALID_SOURCE, "qBittorrent can't read the torrent file")
        }

        status == HttpStatusCode.BadRequest || status == HttpStatusCode.Conflict -> {
            DownloadClientException(DownloadClientProblem.REFUSED, "qBittorrent refused the request (${status.value})")
        }

        status.value in 502..504 -> {
            DownloadClientException(DownloadClientProblem.UNREACHABLE, "qBittorrent can't be reached (${status.value})")
        }

        else -> {
            unexpectedAnswer(" (${status.value})")
        }
    }
}

private fun QBittorrentPrefs.removesTorrents(): Boolean {
    val hasLimit = maxRatioEnabled || maxSeedingTimeEnabled || maxInactiveSeedingTimeEnabled == true
    return hasLimit && (maxRatioAction == MaxRatioAction.REMOVE_TORRENT || maxRatioAction == MaxRatioAction.REMOVE_TORRENT_AND_FILES)
}

/** The same torrent can be added again. */
private val Torrent.failureKey: String get() = "$hash-$addedOn"

private fun Torrent.findHashes(): Set<String> = listOf(hash, infohashV1, infohashV2).mapNotNull(::parseTorrentHash).toSet()

/**
 * Where its files are at the moment. A finished torrent stays in the folder for incomplete ones when it can't be moved,
 * and one that is checked again stays in the final folder.
 */
private fun Torrent.findFolder(isComplete: Boolean): String? {
    val folders = listOf(downloadPath, savePath).filter { it.isNotEmpty() }
    return folders.filter { contentPath.isInFolder(it) }.maxByOrNull { it.length }
        ?: if (isComplete) savePath.ifEmpty { null } else folders.firstOrNull()
}

private fun String.isInFolder(folder: String): Boolean {
    val start = folder.trimEnd('/', '\\')
    return startsWith(start) && (length == start.length || this[start.length] == '/' || this[start.length] == '\\')
}

/** A new magnet link has these for a moment, or waits with them for its turn. */
private val LOADING_STATES = setOf(
    Torrent.State.QUEUED_DL,
    Torrent.State.STALLED_DL,
    Torrent.State.DOWNLOADING,
    Torrent.State.FORCED_DL,
    Torrent.State.CHECKING_RESUME_DATA,
)

private fun stateOf(
    torrent: Torrent,
    isOwn: Boolean,
): ClientDownloadState =
    when (torrent.state) {
        in LOADING_STATES if (!torrent.hasMetadata) -> ClientDownloadState.LOADING_METADATA

        Torrent.State.META_DL, Torrent.State.FORCED_META_DL -> ClientDownloadState.LOADING_METADATA

        // Also one that a person stopped at once, which can't be told apart.
        Torrent.State.STOPPED_DL if (isOwn && torrent.hasMetadata && torrent.completed == 0L) -> ClientDownloadState.WAITING_FOR_START

        Torrent.State.STOPPED_DL -> ClientDownloadState.PAUSED

        Torrent.State.QUEUED_DL -> ClientDownloadState.QUEUED

        Torrent.State.DOWNLOADING, Torrent.State.FORCED_DL -> ClientDownloadState.DOWNLOADING

        Torrent.State.STALLED_DL -> ClientDownloadState.STALLED

        Torrent.State.CHECKING_DL,
        Torrent.State.CHECKING_UP,
        Torrent.State.CHECKING_RESUME_DATA,
        -> ClientDownloadState.CHECKING

        Torrent.State.MOVING -> ClientDownloadState.MOVING

        Torrent.State.UPLOADING,
        Torrent.State.STALLED_UP,
        Torrent.State.QUEUED_UP,
        Torrent.State.FORCED_UP,
        -> ClientDownloadState.SEEDING

        Torrent.State.STOPPED_UP -> ClientDownloadState.FINISHED

        Torrent.State.ERROR -> ClientDownloadState.FAILED

        Torrent.State.MISSING_FILES -> ClientDownloadState.FILES_MISSING

        Torrent.State.UNKNOWN -> ClientDownloadState.UNKNOWN
    }

private fun failureOf(error: String): ClientDownloadFailure {
    val text = error.lowercase()
    return when {
        "no space" in text || "disk full" in text || "not enough space" in text -> ClientDownloadFailure.DISK_FULL
        "permission" in text || "access is denied" in text || "read-only" in text -> ClientDownloadFailure.NO_ACCESS
        else -> ClientDownloadFailure.OTHER
    }
}

private fun toFile(file: TorrentFile): ClientFile =
    ClientFile(file.index, file.name, file.size).apply {
        isWanted = file.priority != PRIORITY_SKIPPED
        leftBytes = (file.size * (1.0 - file.progress)).toLong().coerceIn(0, file.size)
    }
