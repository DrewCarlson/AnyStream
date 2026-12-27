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

private const val PRIORITY_PAUSED = "-2"
private const val PRIORITY_OF_CATEGORY = "-100"

/** Repair, unpack, and delete the archives, whatever the category is set to. */
private const val FULL_PROCESSING = "3"
private const val KIB = 1024.0
private const val MIB = KIB * KIB
private const val GIB = MIB * KIB
private const val MAX_NAME_LENGTH = 160
private const val NZB_START_BYTES = 65_536

/** "all", "failed" and "completed" would stand for more than one, like a list with commas. */
private val JOB_ID = Regex("SABnzbd_nzo_[A-Za-z0-9_]+")
private val TAG = Regex("anystream-[A-Za-z0-9-]+")

/** SABnzbd can be set to replace spaces or dots in names. */
private val NAME_WITH_TAG = Regex("""(.*?)[ ._]*\[(${TAG.pattern})]""")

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

    /** As SABnzbd writes it, usually in lower case. Its filters only find the exact name. */
    @Volatile
    private var categoryName: String? = null

    /** The tags of jobs that were added by an address. They have another name until the NZB is loaded. */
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
            categoryName = null
            val category = addCategory()
            val settings = findSettings("misc").child("misc") ?: JsonObject(emptyMap())
            val completeFolder = api.get("fullstatus", "skip_dashboard" to "1").child("status")?.text("completedir")
                ?: settings.text("complete_dir")

            DownloadClientStatus(version).apply {
                folder = category?.findFolder(completeFolder.orEmpty())
                freeBytes = queue.number("diskspace2")?.let { (it * GIB).roundToLong() }
                categories = findCategories().mapNotNull { it.text("name") }.filter { it != "*" }
                isCategoryMissing = category == null
                removesDownloads = settings.removesHistory()
                unpacks = settings.flag("enable_unrar") != false
                isPaused = queue.flag("paused") == true || queue.flag("paused_all") == true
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
                if (categoryName == null) addCategory()
                val category = categoryName
                    ?: throw DownloadClientException(DownloadClientProblem.REFUSED, "SABnzbd doesn't have the category of the server")
                val parameters = buildList {
                    add("nzbname" to "${cleanName(request.name)} [${request.tag}]")
                    add("cat" to category)
                    add("priority" to if (request.waitsForStart) PRIORITY_PAUSED else PRIORITY_OF_CATEGORY)
                    add("pp" to FULL_PROCESSING)
                    request.password?.let { add("password" to it) }
                }
                // It compares the names of files to find duplicates, so each one has its own.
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
        ask {
            if (categoryName == null) rememberCategory(findCategory())
            val own = "cat" to (categoryName ?: config.category.lowercase())
            // The queue first, or a job that gets into the history meanwhile would be in neither of them.
            val queue = if (onlyOwn) findQueue(own) else findQueue()
            val others = if (onlyOwn) emptyList() else findHistoryPage(0, OTHER_HISTORY_SIZE)
            merge(queue, findHistory(own) + others).map { it.download }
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
        val idsOfTag = tagsById.filterValues { it == tag }.keys
        val known = (ids + idsOfTag).filter(JOB_ID::matches)
        val byTag = if (tag == null) emptyList() else findJobs("search" to tag).filter { tag in it.download.tags }
        val missing = known - byTag.map { it.download.id }.toSet()
        val byId = if (missing.isEmpty()) emptyList() else findJobs("nzo_ids" to missing.joinToString(","))
        return (byTag + byId.filter { it.download.id in known }).distinctBy { it.download.id }
    }

    private suspend fun findJobs(filter: Pair<String, String>): List<Job> {
        val queue = findQueue(filter)
        val history = findHistory(filter)
        // SABnzbd can be set to move finished jobs into its archive.
        return merge(queue, history.ifEmpty { if (queue.isEmpty()) findHistory(filter, "archive" to "1") else emptyList() })
    }

    /** Usenet only has archives with random names before they are unpacked, so finished ones have no files here. */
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
        changeQueued(id, "resume")
    }

    override suspend fun pause(id: String) = changeQueued(id, "pause")

    override suspend fun resume(id: String) = changeQueued(id, "resume")

    private suspend fun changeQueued(
        id: String,
        action: String,
    ) = ask<Unit> {
        if (!findJob(id).isQueued) throw notSupported("SABnzbd has already downloaded it")
        api.get("queue", "name" to action, "value" to id).requireSuccess()
    }

    override suspend fun stopProcessing(id: String) = ask<Unit> { findJobs(null, setOf(id)).firstOrNull()?.let { stopProcessing(it) } }

    /** SABnzbd ignores that a job is deleted as long as it works on it. */
    private suspend fun stopProcessing(job: Job) {
        if (!job.isProcessed) return
        val id = job.download.id
        try {
            api.get("cancel_pp", "value" to id)
        } catch (e: DownloadClientException) {
            // It has finished meanwhile.
            if (e.problem != DownloadClientProblem.REFUSED) throw e
        }
        repeat(LOOKUPS) {
            if (findJobs(null, setOf(id)).none { it.isProcessed }) return
            delay(lookupWait)
        }
        throw DownloadClientException(DownloadClientProblem.REFUSED, "SABnzbd still works on the download")
    }

    /**
     * SABnzbd only deletes the files of jobs that it hasn't started to unpack, see
     * [DownloadClientAbilities.deletesFinishedFiles].
     */
    override suspend fun remove(
        id: String,
        withFiles: Boolean,
    ) = ask<Unit> {
        val job = findJobs(null, setOf(id)).firstOrNull() ?: return@ask
        val files = "del_files" to if (withFiles) "1" else "0"
        if (job.isQueued) {
            api.get("queue", "name" to "delete", "value" to id, files).requireSuccess()
        } else {
            stopProcessing(job)
            // Without the archive it would only move there.
            api.get("history", "name" to "delete", "value" to id, "archive" to "0", files).requireSuccess()
            // It also says so when it did nothing.
            if (findJobs(null, setOf(id)).isNotEmpty()) {
                throw DownloadClientException(DownloadClientProblem.REFUSED, "SABnzbd didn't remove the download")
            }
        }
        tagsById.remove(id)
    }

    override fun close() = api.close()

    private suspend fun findJob(id: String): Job =
        findJobs(null, setOf(id)).firstOrNull()
            ?: throw DownloadClientException(DownloadClientProblem.NOT_FOUND, "SABnzbd doesn't have this download")

    private suspend fun findQueue(vararg filter: Pair<String, String>): List<Job> {
        var bytesPerSecond = 0L
        val slots = findAll { start ->
            val queue = api
                .get("queue", "start" to "$start", "limit" to "$PAGE_SIZE", *filter)
                .child("queue") ?: throw unexpectedAnswer()
            bytesPerSecond = ((queue.number("kbpersec") ?: 0.0) * KIB).roundToLong()
            queue.children("slots")
        }
        val jobs = slots.mapNotNull(::readQueued)
        // It only tells the speed of all together, and loads one after the other.
        jobs.map { it.download }.find { it.state == ClientDownloadState.DOWNLOADING }?.bytesPerSecond = bytesPerSecond
        return jobs
    }

    private suspend fun findHistory(vararg filter: Pair<String, String>): List<Job> =
        findAll { start -> findHistorySlots(start, PAGE_SIZE, *filter) }.mapNotNull(::readFinished)

    private suspend fun findHistoryPage(
        start: Int,
        limit: Int,
    ): List<Job> = findHistorySlots(start, limit).mapNotNull(::readFinished)

    private suspend fun findHistorySlots(
        start: Int,
        limit: Int,
        vararg filter: Pair<String, String>,
    ): List<JsonObject> =
        api
            .get("history", "start" to "$start", "limit" to "$limit", *filter)
            .child("history")
            ?.children("slots")
            ?: throw unexpectedAnswer()

    private suspend fun findAll(findPage: suspend (start: Int) -> List<JsonObject>): List<JsonObject> =
        buildList {
            do {
                val page = findPage(size)
                addAll(page)
            } while (page.size == PAGE_SIZE)
        }

    private fun merge(
        queue: List<Job>,
        history: List<Job>,
    ): List<Job> {
        val finished = history.associateBy { it.download.id }
        return queue.filter { it.download.id !in finished } + finished.values
    }

    private fun readQueued(slot: JsonObject): Job? {
        val id = slot.text("nzo_id") ?: return null
        val category = slot.text("cat")
        val labels = slot.texts("labels").map(String::uppercase)
        val size = slot.bytesOf("mb")
        val left = slot.bytesOf("mbleft")
        val isOwn = category.equals(config.category, ignoreCase = true)
        val isEncrypted = "ENCRYPTED" in labels
        val state = when (slot.text("status")) {
            "Grabbing" -> ClientDownloadState.LOADING_METADATA

            "Queued", "Propagating" -> ClientDownloadState.QUEUED

            "Downloading", "Fetching" -> ClientDownloadState.DOWNLOADING

            "Checking" -> ClientDownloadState.CHECKING

            "Paused" -> when {
                // It waits for a password that nobody has.
                isEncrypted && isOwn -> ClientDownloadState.FAILED

                // Also one that a person paused at once, which can't be told apart.
                isOwn && left >= size -> ClientDownloadState.WAITING_FOR_START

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
            if (state == ClientDownloadState.FAILED) failure = ClientDownloadFailure.NEEDS_PASSWORD
            message = labels.joinToString().let(::clean)
        }
        return Job(download, isQueued = true)
    }

    private fun readFinished(slot: JsonObject): Job? {
        val id = slot.text("nzo_id") ?: return null
        val state = when (slot.text("status")) {
            "Queued", "QuickCheck", "Verifying", "Repairing", "Fetching" -> ClientDownloadState.VERIFYING
            "Extracting" -> ClientDownloadState.EXTRACTING
            "Moving", "Running" -> ClientDownloadState.MOVING
            "Completed" -> ClientDownloadState.FINISHED
            "Failed" -> ClientDownloadState.FAILED
            else -> ClientDownloadState.UNKNOWN
        }
        val text = slot.text("fail_message").orEmpty()
        val download = createDownload(id, slot.text("name"), state).apply {
            category = slot.text("category")
            isOwn = category.equals(config.category, ignoreCase = true)
            sizeBytes = slot.number("bytes")?.roundToLong() ?: 0
            addedAt = slot.readTime("time_added")
            if (state == ClientDownloadState.FAILED) failure = findSabnzbdFailure(text)
            message = clean(text) ?: clean(slot.text("action_line").orEmpty())
            if (state.isComplete || state == ClientDownloadState.FAILED) {
                val storage = slot.text("storage")?.ifBlank { null }
                // Sorting and some settings of the category put several jobs into one folder.
                val ownFolder = storage?.let { path -> tags.firstNotNullOfOrNull { findOwnFolder(path, it) } }
                folder = ownFolder ?: storage
                isFolderExclusive = ownFolder != null
            }
        }
        return Job(download, isProcessed = state != ClientDownloadState.FINISHED && state != ClientDownloadState.FAILED)
    }

    private fun createDownload(
        id: String,
        fullName: String?,
        state: ClientDownloadState,
    ): ClientDownload {
        val match = NAME_WITH_TAG.matchEntire(fullName.orEmpty())
        val name = match?.groupValues?.get(1) ?: fullName.orEmpty()
        val tag = match?.groupValues?.get(2)
        if (tag != null) tagsById.remove(id)
        // While it loads an NZB, the name has its address.
        return ClientDownload(id, cleanClientText(name, config.secret), state).apply {
            tags = setOfNotNull(tag ?: tagsById[id])
        }
    }

    private suspend fun findSettings(section: String): JsonObject =
        api.get("get_config", "section" to section).child("config") ?: JsonObject(emptyMap())

    private suspend fun findCategories(): List<JsonObject> = findSettings("categories").children("categories")

    private suspend fun findCategory(): JsonObject? = findCategories().find { it.text("name").equals(config.category, ignoreCase = true) }

    /** With its own folder. Null when it's missing and can't be added, because its settings are locked. */
    private suspend fun addCategory(): JsonObject? {
        val category = findCategory() ?: run {
            try {
                api.get(
                    "set_config",
                    "section" to "categories",
                    "name" to config.category,
                    "dir" to (config.folder ?: config.category),
                )
            } catch (e: DownloadClientException) {
                if (e.problem != DownloadClientProblem.REFUSED) throw e
                return null
            }
            findCategory()
        }
        rememberCategory(category)
        return category
    }

    private fun rememberCategory(category: JsonObject?) {
        categoryName = category?.text("name")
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
            api
                .get("warnings")
                .children("warnings")
                .filter { it.text("type") in setOf("WARNING", "ERROR") }
                .sortedByDescending { it.number("time") ?: 0.0 }
                .take(MAX_WARNINGS)
                .mapNotNullTo(this) { clean(it.text("text").orEmpty()) }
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
    val isQueued: Boolean = false,
    /** Whether it's in the history, but still being repaired or unpacked. */
    val isProcessed: Boolean = false,
)

/**
 * The folder of the job with this [tag]. When there is only a single file or folder in it, SABnzbd tells the path of that one,
 * whose name can have the tag as well.
 */
private fun findOwnFolder(
    path: String,
    tag: String,
): String? {
    val separators = if (path.startsWith("/")) charArrayOf('/') else charArrayOf('/', '\\')
    var start = 0
    while (start < path.length) {
        val end = path.indexOfAny(separators, start).takeIf { it >= 0 } ?: path.length
        if (isFolderOf(tag, path.substring(start, end))) return path.take(end)
        start = end + 1
    }
    return null
}

/** The folder of a job, with a number when there was one already. A file with the tag has an ending instead. */
private fun isFolderOf(
    tag: String,
    name: String,
): Boolean = name.substringAfterLast("[$tag]", "-").let { it.isEmpty() || (it[0] == '.' && it.drop(1).all(Char::isDigit)) }

/** What SABnzbd says about a failure, which is only known in English. */
internal fun findSabnzbdFailure(message: String): ClientDownloadFailure {
    val text = message.lowercase()

    fun has(vararg parts: String) = parts.any { it in text }
    return when {
        has("password", "encrypt") -> ClientDownloadFailure.NEEDS_PASSWORD

        has("disk is full", "disk full", "not enough space", "no space") -> ClientDownloadFailure.DISK_FULL

        has("permission", "access denied", "cannot create") -> ClientDownloadFailure.NO_ACCESS

        has("unwanted extension") -> ClientDownloadFailure.DANGEROUS_FILE

        has("post-processing was aborted") -> ClientDownloadFailure.ABORTED

        // The first is the end of a link, which is the same in all languages.
        has(
            "not-complete",
            "cannot be completed",
            "repair",
            "might fail",
            "not on your server",
            "articles",
        ) -> ClientDownloadFailure.INCOMPLETE

        has("unpack", "unusable rar", "crc error") -> ClientDownloadFailure.UNPACKING_FAILED

        else -> ClientDownloadFailure.OTHER
    }
}

/** The name of a job without what SABnzbd would read as something else. */
private fun cleanName(name: String): String =
    name
        .replace(NOT_IN_NAMES, " ")
        .replace(PASSWORD_IN_NAME, "password ")
        .trim()
        .take(MAX_NAME_LENGTH)
        .trimEnd()
        .ifEmpty { "Download" }

private fun isSameFolder(
    folder: String,
    other: String,
): Boolean = folder.replace('\\', '/').trimEnd('/').equals(other.replace('\\', '/').trimEnd('/'), ignoreCase = '\\' in other)

private fun JsonObject.removesHistory(): Boolean =
    text("history_retention_option") in setOf("all-archive", "all-delete") || text("history_retention") == "-1"

private fun JsonObject.bytesOf(name: String): Long = ((number(name) ?: 0.0) * MIB).roundToLong().coerceAtLeast(0)

private fun JsonObject.readTime(name: String): Instant? = number(name)?.toLong()?.takeIf { it > 0 }?.let(Instant::fromEpochSeconds)

/** "0:16:44", with the days in front when there are any. */
private fun readDuration(text: String?): Long? {
    val parts = text?.split(':')?.map { it.trim().toLongOrNull() ?: return null } ?: return null
    return parts.reversed().zip(listOf(1L, 60L, 3_600L, 86_400L)).sumOf { (value, seconds) -> value * seconds }
}

private fun notSupported(message: String) = DownloadClientException(DownloadClientProblem.NOT_SUPPORTED, message)

private fun unexpectedAnswer() = DownloadClientException(DownloadClientProblem.UNEXPECTED_ANSWER, "SABnzbd sent an unexpected answer")

/** Changes of jobs that it doesn't have aren't always an error, and some versions only send the flag. */
private fun JsonObject.requireSuccess() {
    if (flag("status") == false) throw DownloadClientException(DownloadClientProblem.REFUSED, "SABnzbd refused the request")
}
