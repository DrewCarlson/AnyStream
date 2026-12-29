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
import io.ktor.client.engine.HttpClientEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

private const val MIN_MAJOR_VERSION = 4
private const val PAGE_SIZE = 500

/** Of the history of others, which can have years of downloads. */
private const val OTHER_HISTORY_SIZE = 200
private const val MAX_WARNINGS = 5

/** Stopping a job that is repaired or unpacked takes a moment. */
private const val LOOKUPS = 40
private val LOOKUP_WAIT = 500.milliseconds
private const val REMOVALS = 3
private const val LOADING_LOOKUPS = 10

private const val PRIORITY_PAUSED = "-2"
private const val PRIORITY_OF_CATEGORY = "-100"

/** Repair, unpack, and delete the archives, whatever the category is set to. */
private const val FULL_PROCESSING = "3"
private const val KIB = 1024.0
private const val MIB = KIB * KIB
private const val GIB = MIB * KIB

/** It cuts names at 246 bytes, with the tag at the end, and puts "_UNPACK_" in front of the folder. */
private const val MAX_NAME_BYTES = 160
private const val MIN_NAME_LIMIT = 220

private const val RESUME = "resume"

/** The states in which a job goes on by itself, unless all of them are paused. */
private val ACTIVE_STATES = setOf(ClientDownloadState.LOADING_METADATA, ClientDownloadState.QUEUED, ClientDownloadState.DOWNLOADING)

/** What it doesn't load, so that it goes on with the next job. */
private val SKIPPED_STATUSES = setOf("Paused", "Grabbing", "Propagating", "Deleted")

/** It would remove more than what finishes while the server isn't looking. */
private const val MIN_KEPT_JOBS = 20
private const val NZB_START_BYTES = 65_536

/**
 * Before 5.2 with the prefix, and a UUID from then on. "all", "failed" and "completed" would stand for more than one, like a
 * list with commas.
 */
private val JOB_ID = Regex("SABnzbd_nzo_[A-Za-z0-9_]+|[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
private val TAG = Regex("anystream-[A-Za-z0-9-]+")

/** SABnzbd can be set to replace spaces or dots in names, and adds the address when it couldn't load the NZB from there. */
private val NAME_WITH_TAG = Regex("""(.*?)[ ._]*\[(${TAG.pattern})](?: - https?://.*)?""")

/** For a second job with the same name. */
private val FOLDER_NUMBER = Regex("\\.\\d+$")

/** It reads passwords from names with braces or a slash. */
private val NOT_IN_NAMES = Regex("""[\s\p{Cntrl}/\\{}<>:"|?*]+""")
private val PASSWORD_IN_NAME = Regex("password\\s*=", RegexOption.IGNORE_CASE)

/**
 * SABnzbd 4.0 and newer. Its jobs are in the queue while they are downloaded, and in the history from then on.
 *
 * It has no tags, so they are at the end of the name of a job.
 */
class SabnzbdDownloadClient internal constructor(
    private val config: DownloadClientConfig,
    engine: HttpClientEngine,
    private val guard: LoginGuard,
    private val lookupWait: Duration = LOOKUP_WAIT,
) : DownloadClient {
    constructor(config: DownloadClientConfig, engine: HttpClientEngine) : this(config, engine, LoginGuard())

    override val id: String = config.id
    override val name: String = config.name
    override val protocol: ReleaseProtocol = ReleaseProtocol.USENET
    override val abilities: DownloadClientAbilities = DownloadClientAbilities().apply { canWaitForStart = true }

    private val api = SabnzbdApi(engine, config.url, config.secret)
    private val adding = Mutex()

    /** SABnzbd changes the category of jobs to lower case, and then only finds one that is written like that. */
    private val categoryName = config.category.lowercase()

    @Volatile
    private var hasCategory = false

    /** Null until they are needed. */
    @Volatile
    private var texts: SabnzbdTexts? = null

    /**
     * The tags of jobs that were added by an address, until the NZB is loaded. Some versions only show the address of
     * these, and all have none of it for a while when they read the NZB.
     */
    private val tagsById = ConcurrentHashMap<String, String>()

    override suspend fun check(): DownloadClientStatus =
        ask(isCheck = true) {
            // Doesn't need the key, so it tells whether this is SABnzbd at all.
            val version = api.get("version").text("version")
                ?: throw DownloadClientException(DownloadClientProblem.UNEXPECTED_ANSWER, "SABnzbd didn't send its version")
            if ((version.substringBefore('.').toIntOrNull() ?: MIN_MAJOR_VERSION) < MIN_MAJOR_VERSION) {
                throw DownloadClientException(DownloadClientProblem.VERSION_TOO_OLD, "SABnzbd has to be 4.0 or newer")
            }
            val queue = api.get("queue", "limit" to "1").child("queue") ?: throw unexpectedAnswer()
            texts = null
            val category = addCategory()
            val settings = findSettings("misc").child("misc") ?: JsonObject(emptyMap())
            val completeFolder = api.get("fullstatus", "skip_dashboard" to "1").child("status")?.text("completedir")
                ?: settings.text("complete_dir")

            DownloadClientStatus(version).apply {
                folder = category?.findFolder(completeFolder.orEmpty())
                freeBytes = queue.readFreeBytes()
                categories = findCategories().mapNotNull { it.text("name") }.filter { it != "*" }
                isCategoryMissing = category == null
                removesDownloads = settings.removesHistory()
                unpacks = settings.flag("enable_unrar") != false
                isPaused = queue.isPausedCompletely()
                isDiskFull = isPaused && findPauseReason() == ClientDownloadWaiting.DISK_FULL
                warnings = findWarnings(category, settings, folder)
            }
        }

    override suspend fun add(request: DownloadRequest): String {
        val source = request.source
        val file = source.nzbFile
        val link = source.nzbLink
        val isValid = when {
            source.protocol != ReleaseProtocol.USENET -> {
                throw DownloadClientException(DownloadClientProblem.NOT_SUPPORTED, "SABnzbd only downloads from Usenet")
            }

            file != null -> {
                file.decodeToString(0, minOf(file.size, NZB_START_BYTES)).contains("<nzb", ignoreCase = true)
            }

            link != null -> {
                link.startsWith("http://", ignoreCase = true) || link.startsWith("https://", ignoreCase = true)
            }

            else -> {
                false
            }
        }
        if (!isValid) throw DownloadClientException(DownloadClientProblem.INVALID_SOURCE, "It's neither an NZB file nor its address")
        require(TAG.matches(request.tag)) { "The tag must start with anystream-" }

        return adding.withLock {
            ask {
                findJobs(request.tag, emptySet()).firstOrNull()?.let { return@ask it.download.id }
                if (!hasCategory && addCategory() == null) {
                    throw DownloadClientException(DownloadClientProblem.REFUSED, "SABnzbd doesn't have the category of the server")
                }
                val parameters = buildList {
                    add("nzbname" to "${cleanName(request.name)} [${request.tag}]")
                    add("cat" to categoryName)
                    add("priority" to if (request.waitsForStart) PRIORITY_PAUSED else PRIORITY_OF_CATEGORY)
                    add("pp" to FULL_PROCESSING)
                    request.password?.let { add("password" to it) }
                }
                // It can be set to refuse a file whose name it had before, so each one has its own.
                val answer = if (file != null) {
                    api.upload(file, "${request.tag}.nzb", parameters)
                } else {
                    api.get("addurl", "name" to link.orEmpty(), *parameters.toTypedArray())
                }
                val id = answer.texts("nzo_ids").firstOrNull { JOB_ID.matches(it) }
                if (id != null && link != null) tagsById[id] = request.tag
                id
                    ?: findJobs(request.tag, emptySet()).firstOrNull()?.download?.id
                    ?: throw DownloadClientException(DownloadClientProblem.REFUSED, "SABnzbd didn't accept the NZB file")
            }
        }
    }

    override suspend fun list(onlyOwn: Boolean): List<ClientDownload> =
        ask { withLoading({ true }) { listJobs(onlyOwn) }.map { it.download } }

    private suspend fun listJobs(onlyOwn: Boolean): List<Job> {
        val own = "cat" to categoryName
        // The queue first, or a job that gets into the history meanwhile would be in neither of them.
        val queue = if (onlyOwn) findQueue(own) else findQueue()
        val others = if (onlyOwn) emptyList() else findHistoryPage(0, OTHER_HISTORY_SIZE)
        return merge(queue, findHistory(own) + others)
    }

    /** Looks again when a job is missing whose NZB SABnzbd may just read. After a while, somebody has removed it. */
    private suspend fun withLoading(
        isWanted: (id: String) -> Boolean,
        find: suspend () -> List<Job>,
    ): List<Job> {
        repeat(LOADING_LOOKUPS) {
            val loading = tagsById.keys.filter(isWanted)
            val jobs = find()
            val missing = loading.toSet() - jobs.map { it.download.id }.toSet()
            if (missing.isEmpty()) return jobs
            if (it == LOADING_LOOKUPS - 1) {
                missing.forEach(tagsById::remove)
                return jobs
            }
            delay(lookupWait)
        }
        return emptyList()
    }

    override suspend fun find(
        tag: String?,
        ids: Set<String>,
        infoHashes: Set<String>,
    ): List<ClientDownload> = ask { findJobs(tag, ids).map { it.download } }

    private suspend fun findJobs(
        tag: String?,
        ids: Set<String>,
    ): List<Job> {
        val idsOfTag = tagsById.filterValues { it == tag }.keys.toSet()
        return withLoading({ it in ids || it in idsOfTag }) { findJobs(tag, ids, idsOfTag) }
    }

    private suspend fun findJobs(
        tag: String?,
        ids: Set<String>,
        idsOfTag: Set<String>,
    ): List<Job> {
        val known = (ids + idsOfTag).filter(JOB_ID::matches)
        val byTag = if (tag == null) emptyList() else findJobs("search" to tag) { tag in it.download.tags }
        val missing = known - byTag.map { it.download.id }.toSet()
        return byTag + if (missing.isEmpty()) emptyList() else findJobsById(missing)
    }

    private suspend fun findJobs(
        filter: Pair<String, String>,
        isWanted: (Job) -> Boolean,
    ): List<Job> = merge(findQueue(filter), findHistory(filter)).filter(isWanted).ifEmpty { findArchived(filter).filter(isWanted) }

    private suspend fun findJobsById(ids: List<String>): List<Job> {
        val filter = "nzo_ids" to ids.joinToString(",")
        val jobs = merge(findQueue(filter), findHistory(filter))
        val missing = ids - jobs.map { it.download.id }.toSet()
        return (jobs + if (missing.isEmpty()) emptyList() else findArchived("nzo_ids" to missing.joinToString(",")))
            .filter { it.download.id in ids }
    }

    /** SABnzbd can be set to move finished jobs there. */
    private suspend fun findArchived(filter: Pair<String, String>): List<Job> = findHistory(filter, "archive" to "1")

    /**
     * Usenet only has archives with random names before they are unpacked, so finished ones have no files here. The sizes are
     * those of the encoded articles, a few percent more than the files.
     */
    override suspend fun findFiles(id: String): List<ClientFile> =
        ask {
            if (!findJob(id).isQueued) return@ask emptyList()
            api
                .get("get_files", "value" to id)
                .children("files")
                // SABnzbd sorts them by their state, which changes.
                .sortedBy { it.text("nzf_id").orEmpty() }
                .mapIndexed { index, file ->
                    ClientFile(index, file.text("filename").orEmpty(), file.number("bytes")?.roundToLong() ?: 0).apply {
                        leftBytes = file.bytesOf("mbleft").coerceAtMost(sizeBytes)
                    }
                }
        }

    override suspend fun start(
        id: String,
        skippedFiles: Set<Int>,
    ) {
        if (skippedFiles.isNotEmpty()) throw notSupported("SABnzbd can't leave out files")
        changeQueued(id, RESUME, PRIORITY_OF_CATEGORY)
    }

    override suspend fun pause(id: String) = changeQueued(id, "pause", PRIORITY_PAUSED)

    override suspend fun resume(id: String) = changeQueued(id, RESUME, PRIORITY_OF_CATEGORY)

    /** Repairs and unpacks it again, and loads what was missing. It keeps its id. */
    override suspend fun retry(id: String) {
        val isQueued = ask { findJob(id).isQueued }
        if (isQueued) return resume(id)
        ask { api.get("retry", "value" to id).requireSuccess() }
    }

    override suspend fun findFreeBytes(): Long? = ask { api.get("queue", "limit" to "1").child("queue")?.readFreeBytes() }

    override suspend fun findCurrent(ids: Set<String>): String? =
        ask {
            val queue = api.get("queue", "start" to "0", "limit" to "$PAGE_SIZE").child("queue") ?: throw unexpectedAnswer()
            val first = queue.children("slots").find { it.text("status") !in SKIPPED_STATUSES }?.text("nzo_id")
            listOfNotNull(first?.takeIf { it in ids && !queue.isPausedCompletely() && reachesServers() })
        }.firstOrNull()

    /** Only a connection proves it, as some outages leave no error there. */
    private suspend fun reachesServers(): Boolean =
        api
            .get("fullstatus", "skip_dashboard" to "1")
            .child("status")
            ?.children("servers")
            .orEmpty()
            .any { it.flag("serveractive") == true && (it.number("serveractiveconn") ?: 0.0) > 0 }

    override suspend fun findCategoryFolder(): String? =
        ask {
            val completeFolder = findCompleteFolder()
            listOfNotNull(findCategory()?.findFolder(completeFolder))
        }.firstOrNull()

    private suspend fun changeQueued(
        id: String,
        action: String,
        priority: String,
    ) = ask<Unit> {
        val job = findJob(id)
        if (!job.isQueued) throw notSupported("SABnzbd has already downloaded it")
        // While it loads the NZB, only the priority decides whether the job starts afterwards.
        if (job.download.sizeBytes == 0L) api.get("queue", "name" to "priority", "value" to id, "value2" to priority)
        api.get("queue", "name" to action, "value" to id).requireSuccess()
        if (action == RESUME && job.download.tags.isNotEmpty() && job.download.sizeBytes > 0) save(id, job.fullName)
    }

    /**
     * SABnzbd stores that a job is paused, but not that it was resumed, so it would be paused for ever after a crash. Giving it the
     * same name again stores it as it is.
     */
    private suspend fun save(
        id: String,
        name: String,
    ) {
        try {
            api.get("queue", "name" to "rename", "value" to id, "value2" to name)
        } catch (e: DownloadClientException) {
            // It's loaded already.
            if (e.problem != DownloadClientProblem.REFUSED) throw e
        }
    }

    override suspend fun stopProcessing(id: String) = ask<Unit> { findJobs(null, setOf(id)).firstOrNull()?.let { stopProcessing(it) } }

    /**
     * SABnzbd ignores that a job is deleted as long as it works on it. One that still waits for that can't be stopped, only
     * deleted.
     */
    private suspend fun stopProcessing(job: Job) {
        if (!job.isProcessed || job.isWaiting) return
        val id = job.download.id
        var isStopping = false
        repeat(LOOKUPS) {
            // It refuses this when it has finished meanwhile, but also while another job is in front of it.
            if (!isStopping) isStopping = cancelProcessing(id)
            if (findJobs(null, setOf(id)).none { it.isProcessed }) return
            delay(lookupWait)
        }
        throw DownloadClientException(DownloadClientProblem.REFUSED, "SABnzbd still works on the download")
    }

    private suspend fun cancelProcessing(id: String): Boolean =
        try {
            api.get("cancel_pp", "value" to id)
            true
        } catch (e: DownloadClientException) {
            if (e.problem != DownloadClientProblem.REFUSED) throw e
            false
        }

    /**
     * SABnzbd only deletes the files of jobs that it hasn't started to unpack, see
     * [DownloadClientAbilities.deletesFinishedFiles].
     */
    override suspend fun remove(
        id: String,
        withFiles: Boolean,
    ) = ask<Unit> {
        val files = "del_files" to if (withFiles) "1" else "0"
        var wasQueued = false
        // A job can get from the queue into the history, or start to be unpacked, between two requests.
        repeat(REMOVALS) {
            val job = findJobs(null, setOf(id)).firstOrNull()
            if (job == null) return@ask
            if (job.isQueued) {
                wasQueued = true
                if (job.download.sizeBytes == 0L) {
                    // It still adds a job whose NZB it's just loading, so it must not start then, and is looked for again.
                    tagsById[id] = job.download.tags
                        .firstOrNull()
                        .orEmpty()
                    api.get("queue", "name" to "priority", "value" to id, "value2" to PRIORITY_PAUSED)
                } else {
                    tagsById.remove(id)
                }
                api.get("queue", "name" to "delete", "value" to id, files)
            } else {
                stopProcessing(job)
                if (withFiles && wasQueued && findJobs(null, setOf(id)).any { it.download.folder != null }) {
                    // Only the server can delete that folder, which it finds as long as the job is there.
                    throw DownloadClientException(DownloadClientProblem.REFUSED, "SABnzbd has finished the download meanwhile")
                }
                // Without the archive it would only move there.
                api.get("history", "name" to "delete", "value" to id, "archive" to "0", files)
            }
            // The answer of the history is the same when nothing was deleted, so the next lookup tells.
        }
        if (findJobs(null, setOf(id)).isNotEmpty()) {
            throw DownloadClientException(DownloadClientProblem.REFUSED, "SABnzbd didn't remove the download")
        }
    }

    override fun close() = api.close()

    private suspend fun findJob(id: String): Job =
        findJobs(null, setOf(id)).firstOrNull()
            ?: throw DownloadClientException(DownloadClientProblem.NOT_FOUND, "SABnzbd doesn't have this download")

    private suspend fun findQueue(vararg filter: Pair<String, String>): List<Job> {
        var bytesPerSecond = 0L
        var isPaused = false
        val slots = findAll { start ->
            val queue = api
                .get("queue", "start" to "$start", "limit" to "$PAGE_SIZE", *filter)
                .child("queue") ?: throw unexpectedAnswer()
            bytesPerSecond = ((queue.number("kbpersec") ?: 0.0) * KIB).roundToLong()
            isPaused = queue.isPausedCompletely()
            queue.children("slots")
        }
        val texts = if (slots.any { it.isPaused() && it.texts("labels").isNotEmpty() }) findTexts() else SabnzbdTexts.ENGLISH
        val jobs = slots.mapNotNull { readQueued(it, texts) }
        // It only tells the speed of all together, and mostly loads one after the other.
        jobs.map { it.download }.find { it.state == ClientDownloadState.DOWNLOADING }?.bytesPerSecond = bytesPerSecond
        val waiting = if (isPaused) jobs.map { it.download }.filter { it.state in ACTIVE_STATES } else emptyList()
        if (waiting.isNotEmpty()) {
            val reason = findPauseReason()
            waiting.forEach { it.waitsFor = reason }
        }
        return jobs
    }

    /** It pauses itself when its disk is full, and doesn't go on by itself. */
    private suspend fun findPauseReason(): ClientDownloadWaiting {
        val texts = findTexts()
        return if (findMessages().any(texts::isAboutFullDisk)) ClientDownloadWaiting.DISK_FULL else ClientDownloadWaiting.CLIENT_PAUSED
    }

    /** What SABnzbd complains about, the newest first. */
    private suspend fun findMessages(): List<String> =
        api
            .get("warnings")
            .children("warnings")
            .filter { it.text("type") in setOf("WARNING", "ERROR") }
            .sortedByDescending { it.number("time") ?: 0.0 }
            .take(MAX_WARNINGS)
            .mapNotNull { clean(it.text("text").orEmpty()) }

    private suspend fun findHistory(vararg filter: Pair<String, String>): List<Job> =
        readHistory(findAll { start -> findHistorySlots(start, PAGE_SIZE, *filter) })

    private suspend fun findHistoryPage(
        start: Int,
        limit: Int,
    ): List<Job> = readHistory(findHistorySlots(start, limit))

    private suspend fun readHistory(slots: List<HistorySlot>): List<Job> {
        val texts = if (slots.any { it.job.text("status") == "Failed" }) findTexts() else SabnzbdTexts.ENGLISH
        // Only a folder above the last one can be that of other downloads as well, which is rarely asked for.
        val isUnclear = slots.any { slot ->
            val name = slot.job.text("name").orEmpty()
            !NAME_WITH_TAG.matches(name) && slot.job.text("storage")?.let { isParentNamed(it, name) } == true
        }
        val sharedFolders = if (isUnclear) findSharedFolders() else emptyList()
        return slots.mapNotNull { readFinished(it.job, it.isProcessed, texts, sharedFolders) }
    }

    /** Those that all downloads or the ones of a category are in. Null when it doesn't tell them. */
    private suspend fun findSharedFolders(): List<String>? {
        val completeFolder = findCompleteFolder().takeIf(::isAbsoluteClientPath) ?: return null
        return findCategories().mapNotNull { it.findFolder(completeFolder) } + completeFolder
    }

    private suspend fun findCompleteFolder(): String =
        api
            .get("fullstatus", "skip_dashboard" to "1")
            .child("status")
            ?.text("completedir")
            .orEmpty()

    private suspend fun findHistorySlots(
        start: Int,
        limit: Int,
        vararg filter: Pair<String, String>,
    ): List<HistorySlot> {
        val history = api
            .get("history", "start" to "$start", "limit" to "$limit", *filter)
            .child("history") ?: throw unexpectedAnswer()
        // Those that it still works on come first.
        val processed = (history.number("ppslots") ?: 0.0).toInt() - start
        return history.children("slots").mapIndexed { index, slot -> HistorySlot(slot, slot.isProcessed(index < processed)) }
    }

    private suspend fun <T> findAll(findPage: suspend (start: Int) -> List<T>): List<T> =
        buildList {
            do {
                val page = findPage(size)
                addAll(page)
            } while (page.size == PAGE_SIZE)
        }

    /** SABnzbd translates its labels and failures into the language that is set there. */
    private suspend fun findTexts(): SabnzbdTexts {
        texts?.let { return it }
        val language = api
            .get("get_config", "section" to "misc", "keyword" to "language")
            .child("config")
            ?.child("misc")
            ?.text("language")
        val found = if (language.isNullOrBlank() || language == "en") {
            SabnzbdTexts.ENGLISH
        } else {
            SabnzbdTexts(SABNZBD_TEXTS.associateWith { api.get("translate", "value" to it).text("value") ?: it })
        }
        texts = found
        return found
    }

    private fun merge(
        queue: List<Job>,
        history: List<Job>,
    ): List<Job> {
        val finished = history.associateBy { it.download.id }
        return queue.filter { it.download.id !in finished } + finished.values
    }

    private fun readQueued(
        slot: JsonObject,
        texts: SabnzbdTexts,
    ): Job? {
        val id = slot.text("nzo_id") ?: return null
        val category = slot.text("cat")
        val labels = slot.texts("labels")
        val size = slot.bytesOf("mb")
        val left = slot.bytesOf("mbleft")
        val isOwn = category.equals(config.category, ignoreCase = true)
        // It waits for a password that nobody has, or for a person to allow a program.
        val stopReason = if (isOwn && slot.isPaused()) texts.findStopReason(labels) else null
        val state = when (slot.text("status")) {
            "Grabbing" -> ClientDownloadState.LOADING_METADATA

            "Queued", "Propagating" -> ClientDownloadState.QUEUED

            // All jobs that aren't paused have this state, also those that wait for the one in front of them.
            "Downloading" -> if (left >= size) ClientDownloadState.QUEUED else ClientDownloadState.DOWNLOADING

            "Fetching" -> ClientDownloadState.DOWNLOADING

            "Checking" -> ClientDownloadState.CHECKING

            "Paused" -> when {
                stopReason != null -> ClientDownloadState.FAILED

                // Also one that a person paused at once, which can't be told apart. Without a size, its NZB isn't loaded.
                isOwn && size > 0 && left >= size -> ClientDownloadState.WAITING_FOR_START

                else -> ClientDownloadState.PAUSED
            }

            else -> ClientDownloadState.UNKNOWN
        }
        val download = createDownload(id, slot.text("filename"), state).apply {
            this.category = category
            this.isOwn = isOwn
            sizeBytes = size
            leftBytes = left
            if (state == ClientDownloadState.DOWNLOADING) secondsLeft = readDuration(slot.text("timeleft"))?.takeIf { it > 0 }
            addedAt = slot.readTime("time_added")
            failure = stopReason
            message = labels.joinToString().let(::clean)
        }
        // One that was paused before its NZB is loaded isn't in the queue either while SABnzbd reads that.
        if (size > 0) tagsById.remove(id)
        return Job(download, slot.text("filename").orEmpty(), isQueued = true)
    }

    private fun readFinished(
        slot: JsonObject,
        isProcessed: Boolean,
        texts: SabnzbdTexts,
        sharedFolders: List<String>?,
    ): Job? {
        val id = slot.text("nzo_id") ?: return null
        val status = slot.text("status")
        val state = when (status) {
            "Queued", "QuickCheck", "Verifying", "Repairing", "Fetching" -> ClientDownloadState.VERIFYING

            "Extracting" -> ClientDownloadState.EXTRACTING

            "Moving", "Running" -> ClientDownloadState.MOVING

            // These come a moment too early, before it has cleaned up and knows the folder.
            "Completed" -> if (isProcessed) ClientDownloadState.MOVING else ClientDownloadState.FINISHED

            "Failed" -> if (isProcessed) ClientDownloadState.MOVING else ClientDownloadState.FAILED

            else -> ClientDownloadState.UNKNOWN
        }
        val text = slot.text("fail_message").orEmpty()
        val download = createDownload(id, slot.text("name"), state).apply {
            category = slot.text("category")
            isOwn = category.equals(config.category, ignoreCase = true)
            sizeBytes = slot.number("bytes")?.roundToLong() ?: 0
            addedAt = slot.readTime("time_added")
            isQueued = status == "Queued" && slot.flag("loaded") != true
            if (state == ClientDownloadState.FAILED) failure = texts.findFailure(text, slot.findStageLog())
            message = clean(text) ?: clean(slot.text("action_line").orEmpty())
            if (state.isComplete || state == ClientDownloadState.FAILED) {
                val storage = slot.text("storage")?.ifBlank { null }
                // Sorting and some settings of the category put several jobs into one folder.
                val ownFolder = storage?.let { path ->
                    if (tags.isEmpty()) {
                        // The folder of the category has other downloads as well.
                        findFolderByName(path, slot.text("name"), category, sharedFolders)
                    } else {
                        tags.firstNotNullOfOrNull { findOwnFolder(path, it) }
                    }
                }
                folder = ownFolder ?: storage
                isFolderExclusive = ownFolder != null
            }
        }
        tagsById.remove(id)
        return Job(
            download,
            slot.text("name").orEmpty(),
            isProcessed = state != ClientDownloadState.FINISHED && state != ClientDownloadState.FAILED,
            isWaiting = status == "Queued",
        )
    }

    private fun createDownload(
        id: String,
        fullName: String?,
        state: ClientDownloadState,
    ): ClientDownload {
        val match = NAME_WITH_TAG.matchEntire(fullName.orEmpty())
        val name = match?.groupValues?.get(1) ?: fullName.orEmpty()
        val tag = match?.groupValues?.get(2)
        val knownTag = tag ?: tagsById[id]?.ifEmpty { null }
        // The name can have the address of the NZB.
        return ClientDownload(id, cleanClientText(name, config.secret), state).apply { tags = setOfNotNull(knownTag) }
    }

    private suspend fun findSettings(section: String): JsonObject =
        api.get("get_config", "section" to section).child("config") ?: JsonObject(emptyMap())

    private suspend fun findCategories(): List<JsonObject> = findSettings("categories").children("categories")

    /** Jobs never get one that is written with capitals in its settings file. */
    private suspend fun findCategory(): JsonObject? = findCategories().find { it.text("name") == categoryName }

    /** With its own folder. Null when it's missing and can't be added, because its settings are locked. */
    private suspend fun addCategory(): JsonObject? {
        val category = findCategory() ?: run {
            try {
                api.get(
                    "set_config",
                    "section" to "categories",
                    "name" to categoryName,
                    "dir" to (config.folder ?: config.category),
                )
            } catch (e: DownloadClientException) {
                if (e.problem != DownloadClientProblem.REFUSED) throw e
                return null
            }
            findCategory()
        }
        hasCategory = category != null
        return category
    }

    private suspend fun findWarnings(
        category: JsonObject?,
        settings: JsonObject,
        folder: String?,
    ): List<String> =
        buildList {
            if (category?.text("dir").orEmpty().endsWith("*")) {
                add("The category ${config.category} doesn't have a folder for each download. Remove the * from its folder in SABnzbd.")
            }
            if (config.folder != null && folder != null && !isSameFolder(config.folder, folder)) {
                add("SABnzbd saves the category ${config.category} in $folder. The folder can only be changed there.")
            }
            if (isSorted(settings)) {
                add("SABnzbd sorts the category ${config.category}. Turn that off, or finished downloads can't be found.")
            }
            if (listOf("no_dupes", "no_smart_dupes", "no_series_dupes").any { (settings.number(it) ?: 0.0) in 1.0..3.0 }) {
                add("SABnzbd stops duplicates, so downloading something again may not work.")
            }
            if ((settings.number("max_foldername_length") ?: Double.MAX_VALUE) < MIN_NAME_LIMIT) {
                add("SABnzbd shortens the names of folders, so downloads can't be found. Set max_foldername_length to 246 in SABnzbd.")
            }
            addAll(findMessages())
        }

    private suspend fun isSorted(settings: JsonObject): Boolean {
        fun JsonObject.hasCategory(name: String) = texts(name).any { it.equals(config.category, ignoreCase = true) }
        val sorters = findSettings("sorters").children("sorters")
        return sorters.any { it.flag("is_active") != false && it.hasCategory("sort_cats") } ||
            // Before there were lists of them.
            listOf("tv", "movie", "date").any { settings.flag("enable_${it}_sorting") == true && settings.hasCategory("${it}_categories") }
    }

    private fun JsonObject.findFolder(completeFolder: String): String? {
        val folder = text("dir").orEmpty().removeSuffix("*").trimEnd('/', '\\')
        return when {
            isAbsoluteClientPath(folder) -> folder
            !isAbsoluteClientPath(completeFolder) -> null
            folder.isEmpty() -> completeFolder
            else -> joinClientPath(completeFolder, folder)
        }
    }

    private fun clean(text: String): String? = cleanClientText(text, config.secret).ifEmpty { null }

    private suspend fun <T> ask(
        isCheck: Boolean = false,
        request: suspend () -> T,
    ): T =
        guard.ask(isCheck) {
            try {
                request()
            } catch (e: DownloadClientException) {
                throw if (e.problem == DownloadClientProblem.LOGIN_REFUSED && canOnlyAdd()) {
                    DownloadClientException(DownloadClientProblem.KEY_TOO_LIMITED, "The key of SABnzbd can only add downloads")
                } else {
                    e
                }
            }
        }

    /** There is a second key for that, which gets the same answer as a wrong one. So this adds nothing, to see how that fails. */
    private suspend fun canOnlyAdd(): Boolean =
        try {
            api.get("addurl")
            true
        } catch (e: DownloadClientException) {
            e.problem == DownloadClientProblem.REFUSED
        }
}

private class Job(
    val download: ClientDownload,
    /** With the tag. */
    val fullName: String,
    val isQueued: Boolean = false,
    /** Whether it's in the history, but still being repaired or unpacked, or waits for that. */
    val isProcessed: Boolean = false,
    val isWaiting: Boolean = false,
)

private class HistorySlot(
    val job: JsonObject,
    val isProcessed: Boolean,
)

private fun JsonObject.isPaused(): Boolean = text("status") == "Paused"

/** Whether the queue is. It also is for a while when it's set to pause while it unpacks something, which ends by itself. */
private fun JsonObject.isPausedCompletely(): Boolean = flag("paused") == true || flag("paused_all") == true

/** Only finished jobs have a folder, except for those whose NZB couldn't be loaded. */
private fun JsonObject.isProcessed(isInFront: Boolean): Boolean = text("storage").isNullOrEmpty() && (isInFront || flag("loaded") == true)

private fun JsonObject.findStageLog(): List<String> = children("stage_log").flatMap { it.texts("actions") }

/**
 * The folder of the job with this [tag]. When there is only a single file or folder in it, SABnzbd tells the path of that one,
 * whose name can have the tag as well.
 */
private fun findOwnFolder(
    path: String,
    tag: String,
): String? {
    return path.findParts().firstOrNull { isFolderOf(tag, path.substring(it)) }?.let { path.take(it.last + 1) }
}

/**
 * The folder of a job that a person has added, which only has the name of the job. Null when neither the end of the path nor the
 * folder above it is named like that, as the folder has other downloads as well then.
 *
 * @param sharedFolders null when they aren't known.
 */
private fun findFolderByName(
    path: String,
    name: String?,
    category: String?,
    sharedFolders: List<String>?,
): String? {
    val wanted = name?.toComparable()?.ifEmpty { null } ?: return null
    if (wanted == category?.toComparable()) return null
    val parts = path.findParts()
    // A single file or folder in it can have the same name.
    if (isParentNamed(path, name) && sharedFolders != null) {
        val parent = path.take(parts[parts.size - 2].last + 1)
        if (sharedFolders.none { it.isInFolder(parent) }) return parent
    }
    val last = parts.lastOrNull()?.takeIf { path.substring(it).isNamed(wanted) } ?: return null
    return path.take(last.last + 1)
}

/** Whether the folder above the end of the path has the name of the job. */
private fun isParentNamed(
    path: String,
    name: String?,
): Boolean {
    val wanted = name?.toComparable()?.ifEmpty { null } ?: return false
    val parts = path.findParts()
    return parts.size >= 2 && path.substring(parts[parts.size - 2]).isNamed(wanted)
}

private fun String.isNamed(wanted: String): Boolean = toComparable() == wanted || replace(FOLDER_NUMBER, "").toComparable() == wanted

private fun String.isInFolder(folder: String): Boolean {
    val parts = findParts().map(::substring)
    val others = folder.findParts().map(folder::substring)
    return parts.size >= others.size && others.indices.all { parts[it].equals(others[it], ignoreCase = true) }
}

private fun String.findParts(): List<IntRange> {
    val separators = if (startsWith("/")) charArrayOf('/') else charArrayOf('/', '\\')
    val path = trimEnd(*separators)
    val parts = mutableListOf<IntRange>()
    var start = 0
    while (start < path.length) {
        val end = path.indexOfAny(separators, start).takeIf { it >= 0 } ?: path.length
        if (end > start) parts += start until end
        start = end + 1
    }
    return parts
}

/** SABnzbd can be set to change spaces, dots and special characters in folders. */
private fun String.toComparable(): String = filter(Char::isLetterOrDigit).lowercase()

/** The folder of a job, with a number when there was one already. A file with the tag has an ending instead. */
internal fun isFolderOf(
    tag: String,
    name: String,
): Boolean = name.substringAfterLast("[$tag]", "-").let { it.isEmpty() || (it[0] == '.' && it.drop(1).all(Char::isDigit)) }

private val TAG_IN_NAME = Regex("""[ ._]*\[${TAG.pattern}]""")

/** For people, as only the name of a job in SABnzbd needs a tag. Files and folders can be named after it. */
internal fun String.withoutTags(): String = replace(TAG_IN_NAME, "")

/** The name of a job without what SABnzbd would read as something else. */
private fun cleanName(name: String): String =
    name
        .replace(NOT_IN_NAMES, " ")
        .replace(PASSWORD_IN_NAME, "password ")
        .trim()
        .takeBytes(MAX_NAME_BYTES)
        .trimEnd()
        .ifEmpty { "Download" }

private fun String.takeBytes(limit: Int): String {
    var bytes = 0
    var end = 0
    while (end < length) {
        val character = codePointAt(end)
        bytes += when {
            character < 0x80 -> 1
            character < 0x800 -> 2
            character < 0x10000 -> 3
            else -> 4
        }
        if (bytes > limit) break
        end += Character.charCount(character)
    }
    return take(end)
}

private fun isSameFolder(
    folder: String,
    other: String,
): Boolean = folder.replace('\\', '/').trimEnd('/').equals(other.replace('\\', '/').trimEnd('/'), ignoreCase = '\\' in other)

private fun JsonObject.removesHistory(): Boolean =
    when (text("history_retention_option")) {
        // Those in its archive are still found.
        "all-delete" -> true

        "number-delete" -> (number("history_retention_number") ?: 0.0) < MIN_KEPT_JOBS

        else -> text("history_retention") == "-1"
    }

private fun JsonObject.readFreeBytes(): Long? = number("diskspace2")?.let { (it * GIB).roundToLong() }

private fun JsonObject.bytesOf(name: String): Long = ((number(name) ?: 0.0) * MIB).roundToLong().coerceAtLeast(0)

private fun JsonObject.readTime(name: String): Instant? = number(name)?.toLong()?.takeIf { it > 0 }?.let(Instant::fromEpochSeconds)

/** "0:16:44", with the days in front when there are any. */
private fun readDuration(text: String?): Long? {
    val parts = text?.split(':')?.map { it.trim().toLongOrNull() ?: return null } ?: return null
    return parts.reversed().zip(listOf(1L, 60L, 3_600L, 86_400L)).sumOf { (value, seconds) -> value * seconds }
}

private fun notSupported(message: String) = DownloadClientException(DownloadClientProblem.NOT_SUPPORTED, message)

private fun unexpectedAnswer() = DownloadClientException(DownloadClientProblem.UNEXPECTED_ANSWER, "SABnzbd sent an unexpected answer")

/** Changes of jobs that it doesn't have aren't always an error. */
private fun JsonObject.requireSuccess() {
    if (flag("status") == false) throw DownloadClientException(DownloadClientProblem.REFUSED, "SABnzbd refused the request")
}
