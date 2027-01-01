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
package anystream.ui.downloads

import anystream.client.AnyStreamClient
import anystream.client.api.AnyStreamApiCore
import anystream.client.downloads.DownloadKey
import anystream.client.downloads.DownloadStatus
import anystream.client.downloads.DownloadStatus.Failed
import anystream.client.downloads.DownloadStatus.Waiting
import anystream.client.downloads.DownloadTransfers
import anystream.client.downloads.TransferState
import anystream.models.ClientCapabilities
import anystream.models.UserId
import anystream.ui.util.MobileData
import anystream.ui.video.findAvPlayerCapabilities
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.*
import platform.darwin.NSObject
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val WIFI_SESSION = "dev.anystream.downloads.wifi"
private const val ANY_NETWORK_SESSION = "dev.anystream.downloads.any"
private const val MOBILE_DATA_KEY = "DOWNLOADS_ALLOW_MOBILE_DATA"
private const val RESUME_EXTENSION = "resume"

/** Like `ENOSPC`. */
private const val NO_SPACE_ERROR = 28L

/** The system tells the progress many times per second. */
private val PROGRESS_INTERVAL = 500.milliseconds

/**
 * Downloads in the background with the system, which goes on while the app is suspended and starts it again when all is
 * done. Files are at `user/file/version.mp4`, or with the extension of their type, next to what is needed to continue one
 * that was interrupted.
 */
class UrlSessionTransfers(
    private val client: AnyStreamClient,
    private val directory: String,
    private val mobileData: MobileData? = null,
) : DownloadTransfers {
    /** The delegates are called on the main thread as well. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val defaults = NSUserDefaults.standardUserDefaults

    private val _states = MutableStateFlow<Map<DownloadKey, TransferState>?>(null)
    override val states: StateFlow<Map<DownloadKey, TransferState>?> = _states.asStateFlow()

    private val _allowsMobileData = MutableStateFlow(defaults.boolForKey(MOBILE_DATA_KEY))
    override val allowsMobileData: StateFlow<Boolean> = _allowsMobileData.asStateFlow()

    override val capabilities: suspend () -> ClientCapabilities = { findAvPlayerCapabilities() }

    /** The rest is only used on the main thread. */
    private val tasks = mutableMapOf<DownloadKey, NSURLSessionDownloadTask>()

    /** Paused or removed here. Their tasks still report that they were cancelled. */
    private val stopped = mutableSetOf<DownloadKey>()

    private val progressTimes = mutableMapOf<DownloadKey, TimeMark>()

    /** What the system waits for after it has started the app, by the session. */
    private val completionHandlers = mutableMapOf<String, () -> Unit>()
    private val delegate = Delegate()

    /** A session can't change its networks, so there are two. */
    private val wifiSession by lazy { createSession(WIFI_SESSION, allowsMobileData = false) }
    private val anySession by lazy { createSession(ANY_NETWORK_SESSION, allowsMobileData = true) }

    init {
        scope.launch {
            val running = (wifiSession.findDownloads() + anySession.findDownloads()).mapNotNull { task -> task.key?.let { it to task } }
            // Some can have finished since the system was asked.
            val files = findFiles()
            val unfinished = running.filter { (key) -> files[key]?.status != DownloadStatus.Complete && key !in stopped }
            tasks += unfinished
            _states.value = files + unfinished.associate { (key, task) -> key to task.describe() }
        }
    }

    private fun createSession(
        id: String,
        allowsMobileData: Boolean,
    ): NSURLSession {
        val configuration = NSURLSessionConfiguration.backgroundSessionConfigurationWithIdentifier(id)
        configuration.allowsCellularAccess = allowsMobileData
        // One after the other, so that the first one can be watched soon.
        configuration.HTTPMaximumConnectionsPerHost = 1
        return NSURLSession.sessionWithConfiguration(configuration, delegate = delegate, delegateQueue = NSOperationQueue.mainQueue)
    }

    private suspend fun NSURLSession.findDownloads(): List<NSURLSessionDownloadTask> =
        suspendCancellableCoroutine { continuation ->
            getAllTasksWithCompletionHandler { tasks -> continuation.resume(tasks.orEmpty().filterIsInstance<NSURLSessionDownloadTask>()) }
        }

    /** Everything on the disk: complete files, and those that were interrupted. */
    private fun findFiles(): Map<DownloadKey, TransferState> =
        listDirectory(directory)
            .flatMap { user -> listDirectory("$directory/$user").map { "$user/$it" } }
            .flatMap { path -> listDirectory("$directory/$path").map { "$path/$it" } }
            .sortedBy { it.endsWith(".$RESUME_EXTENSION") }
            .mapNotNull { path -> DownloadKey.parse(path.substringBeforeLast('.'))?.let { it to path } }
            .distinctBy { (key) -> key }
            .associate { (key, path) ->
                key to if (path.endsWith(".$RESUME_EXTENSION")) {
                    TransferState(Failed(Failed.Reason.OTHER))
                } else {
                    TransferState(DownloadStatus.Complete, progress = 1f, receivedBytes = sizeOf("$directory/$path"))
                }
            }

    override fun setAllowsMobileData(isAllowed: Boolean) {
        if (isAllowed == allowsMobileData.value) return
        defaults.setBool(isAllowed, forKey = MOBILE_DATA_KEY)
        _allowsMobileData.value = isAllowed
        scope.launch {
            tasks.keys.toList().forEach { key -> pause(key) { if (key !in tasks && states.value?.containsKey(key) == true) begin(key) } }
        }
    }

    override fun start(key: DownloadKey) {
        queue(key)
        scope.launch {
            // It can be running already.
            if (states.value == null) {
                states.first { it != null }
                queue(key)
            }
            if (key !in tasks) begin(key)
        }
    }

    private fun queue(key: DownloadKey) =
        _states.update { states ->
            states?.let { it + (key to TransferState(Waiting(Waiting.Reason.QUEUE), it[key]?.progress ?: 0f)) }
        }

    private fun begin(key: DownloadKey) {
        val server = client.core.serverUrl
        val token = client.user.token
        if (server == null || token == null || client.user.authedUser()?.id != key.userId) return fail(key, Failed.Reason.OTHER)
        val session = if (allowsMobileData.value) anySession else wifiSession
        val resumePath = pathOf(key, RESUME_EXTENSION)
        val task = NSData.dataWithContentsOfFile(resumePath)?.let { session.downloadTaskWithResumeData(it) } ?: run {
            val url = "$server/api/downloads/${key.mediaLinkId}/file?version=${key.version}"
            val request = NSMutableURLRequest(checkNotNull(NSURL.URLWithString(url)))
            request.setValue(token, forHTTPHeaderField = AnyStreamApiCore.SESSION_KEY)
            session.downloadTaskWithRequest(request)
        }
        deleteFile(resumePath)
        task.taskDescription = key.toString()
        stopped -= key
        progressTimes -= key
        tasks[key] = task
        task.resume()
    }

    /** Keeps what was received, if the system can continue it. */
    private fun pause(
        key: DownloadKey,
        onPaused: () -> Unit = {},
    ) {
        val task = tasks.remove(key) ?: return
        stopped += key
        task.cancelByProducingResumeData { data ->
            scope.launch {
                storeResumeData(key, data)
                onPaused()
            }
        }
    }

    private fun storeResumeData(
        key: DownloadKey,
        data: NSData?,
    ) {
        if (data == null || states.value?.containsKey(key) == false) return
        val path = pathOf(key, RESUME_EXTENSION)
        createDirectory(path.substringBeforeLast('/'))
        data.writeToFile(path, atomically = true)
    }

    override fun remove(key: DownloadKey) {
        _states.update { it?.minus(key) }
        scope.launch {
            stopped += key
            tasks.remove(key)?.cancel()
            (FILE_EXTENSIONS + RESUME_EXTENSION).forEach { deleteFile(pathOf(key, it)) }
        }
    }

    override fun canLoadPictures(): Boolean = allowsMobileData.value || mobileData?.isActive() != true

    override fun freeSpace(): Long {
        val attributes = NSFileManager.defaultManager.attributesOfFileSystemForPath(NSHomeDirectory(), error = null)
        return (attributes?.get(NSFileSystemFreeSize) as? NSNumber)?.longLongValue ?: 0
    }

    /** Null while the app starts, too, and what somebody downloads is removed when they sign out. So nothing stops then. */
    override fun setCurrentUser(userId: UserId?) {
        if (userId == null) return
        scope.launch {
            tasks.keys.filter { it.userId != userId }.forEach { key ->
                pause(key)
                fail(key, Failed.Reason.OTHER)
            }
        }
    }

    /** The app does it when it is opened, the system offers nothing that waits for a connection. */
    override fun requestSync() = Unit

    override fun urlOf(key: DownloadKey): String {
        val path = FILE_EXTENSIONS.map { pathOf(key, it) }.find { NSFileManager.defaultManager.fileExistsAtPath(it) }
        return checkNotNull(NSURL.fileURLWithPath(path ?: pathOf(key, FILE_EXTENSIONS.first())).absoluteString)
    }

    /** The system has started the app for [sessionId], and wants to know when everything is done. */
    fun onEvents(
        sessionId: String,
        onDone: () -> Unit,
    ) {
        scope.launch {
            completionHandlers[sessionId] = onDone
            // They tell the delegate what has happened once they exist.
            if (sessionId == WIFI_SESSION) wifiSession else anySession
        }
    }

    private fun fail(
        key: DownloadKey,
        reason: Failed.Reason,
    ) = _states.update { states ->
        states?.let { if (key in it) it + (key to TransferState(Failed(reason), it.getValue(key).progress)) else it }
    }

    /** Those that ended while the app wasn't running aren't among [tasks]. */
    private fun isCurrent(
        key: DownloadKey,
        task: NSURLSessionTask,
    ): Boolean = tasks[key]?.let { it == task } ?: (key !in stopped)

    @OptIn(BetaInteropApi::class)
    private fun finish(
        key: DownloadKey,
        task: NSURLSessionDownloadTask,
        location: NSURL,
    ) {
        when (val status = (task.response as? NSHTTPURLResponse)?.statusCode) {
            200L, 206L -> {
                val target = pathOf(key, findFileExtension(readStart(location)))
                createDirectory(target.substringBeforeLast('/'))
                deleteFile(target)
                memScoped {
                    val error = alloc<ObjCObjectVar<NSError?>>()
                    val url = NSURL.fileURLWithPath(target)
                    if (!NSFileManager.defaultManager.moveItemAtURL(location, toURL = url, error = error.ptr)) {
                        println("[downloads] couldn't keep the file: ${error.value?.localizedDescription}")
                        return fail(key, if (error.value?.isNoSpace() == true) Failed.Reason.SPACE else Failed.Reason.OTHER)
                    }
                }
                val state = TransferState(DownloadStatus.Complete, progress = 1f, receivedBytes = sizeOf(target))
                // Before the states are known, the file is found with all others.
                _states.update { it?.plus(key to state) }
            }

            else -> {
                println("[downloads] the server answered $status")
                fail(key, findFailure(status))
            }
        }
    }

    private inner class Delegate :
        NSObject(),
        NSURLSessionDownloadDelegateProtocol {
        /** The file is gone afterwards. */
        override fun URLSession(
            session: NSURLSession,
            downloadTask: NSURLSessionDownloadTask,
            didFinishDownloadingToURL: NSURL,
        ) {
            val key = downloadTask.key?.takeIf { isCurrent(it, downloadTask) } ?: return
            finish(key, downloadTask, didFinishDownloadingToURL)
        }

        override fun URLSession(
            session: NSURLSession,
            downloadTask: NSURLSessionDownloadTask,
            didWriteData: Long,
            totalBytesWritten: Long,
            totalBytesExpectedToWrite: Long,
        ) {
            val key = downloadTask.key?.takeIf { isCurrent(it, downloadTask) } ?: return
            if (progressTimes[key]?.let { it.elapsedNow() < PROGRESS_INTERVAL } == true) return
            progressTimes[key] = TimeSource.Monotonic.markNow()
            _states.update { states -> states?.let { if (key in it) it + (key to downloadTask.describe()) else it } }
        }

        override fun URLSession(
            session: NSURLSession,
            task: NSURLSessionTask,
            didCompleteWithError: NSError?,
        ) {
            val key = task.key?.takeIf { isCurrent(it, task) } ?: return
            tasks.remove(key)
            val error = didCompleteWithError ?: return
            println("[downloads] interrupted: ${error.localizedDescription}")
            storeResumeData(key, error.userInfo[NSURLSessionDownloadTaskResumeData] as? NSData)
            fail(key, if (error.isNoSpace()) Failed.Reason.SPACE else Failed.Reason.OTHER)
        }

        override fun URLSessionDidFinishEventsForBackgroundURLSession(session: NSURLSession) {
            completionHandlers.remove(session.configuration.identifier)?.invoke()
        }
    }

    private val NSURLSessionTask.key: DownloadKey? get() = taskDescription?.let(DownloadKey::parse)

    private fun NSURLSessionDownloadTask.describe(): TransferState {
        val received = countOfBytesReceived
        val expected = countOfBytesExpectedToReceive
        return TransferState(
            status = if (received > 0) DownloadStatus.Running else Waiting(Waiting.Reason.QUEUE),
            progress = if (expected > 0) (received.toFloat() / expected).coerceIn(0f, 1f) else 0f,
            receivedBytes = received,
        )
    }

    private fun readStart(file: NSURL): ByteArray {
        val data = file.path?.let { NSFileHandle.fileHandleForReadingAtPath(it) }?.readDataOfLength(FILE_TYPE_BYTES.toULong())
        return data?.bytes?.readBytes(data.length.toInt()) ?: ByteArray(0)
    }

    private fun sizeOf(path: String): Long =
        (NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null)?.get(NSFileSize) as? NSNumber)?.longLongValue ?: 0

    private fun deleteFile(path: String) {
        NSFileManager.defaultManager.removeItemAtPath(path, error = null)
    }

    private fun pathOf(
        key: DownloadKey,
        extension: String,
    ) = "$directory/$key.$extension"
}

/** What AVPlayer opens. It believes the name of a file, not its content. */
private val FILE_EXTENSIONS = listOf("mp4", "mov", "mp3", "flac", "wav", "aiff")

/** The length and `ftyp`, followed by the brand. */
private const val FILE_TYPE_BYTES = 12

/** @param start the first bytes of a file. */
internal fun findFileExtension(start: ByteArray): String {
    fun textAt(index: Int) = if (start.size >= index + 4) start.decodeToString(index, index + 4) else ""
    return when {
        textAt(4) == "ftyp" -> if (textAt(8) == "qt  ") "mov" else "mp4"

        textAt(0) == "fLaC" -> "flac"

        textAt(0) == "RIFF" -> "wav"

        textAt(0) == "FORM" -> "aiff"

        textAt(0).startsWith("ID3") || start.isMp3Frame() -> "mp3"

        // Old QuickTime files don't tell their type.
        else -> "mov"
    }
}

/** It starts with 11 bits that are set, the version and the third layer. */
private fun ByteArray.isMp3Frame() = size > 1 && this[0].toInt() and 0xFF == 0xFF && this[1].toInt() and 0xE6 == 0xE2

/** Of a request or of moving a file. */
internal fun NSError.isNoSpace(): Boolean {
    val underlying = userInfo[NSUnderlyingErrorKey] as? NSError
    return code == NSURLErrorCannotWriteToFile ||
        listOfNotNull(this, underlying).any {
            (it.domain == NSPOSIXErrorDomain && it.code == NO_SPACE_ERROR) ||
                (it.domain == NSCocoaErrorDomain && it.code == NSFileWriteOutOfSpaceError)
        }
}

/** @param status of the response, null without one. */
internal fun findFailure(status: Long?): Failed.Reason =
    when (status) {
        404L -> Failed.Reason.MISSING
        409L -> Failed.Reason.REPLACED
        else -> Failed.Reason.OTHER
    }
