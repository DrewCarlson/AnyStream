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
package anystream.service.stream.subtitle

import anystream.models.SubtitleCue
import anystream.models.SubtitleTrack
import anystream.service.stream.KillableFFmpeg
import anystream.util.RemovedFiles
import anystream.util.StoredFiles
import anystream.util.listFiles
import anystream.util.listFolders
import anystream.util.removeUnusedFiles
import com.github.kokorin.jaffree.LogLevel
import com.github.kokorin.jaffree.StreamType
import com.github.kokorin.jaffree.ffmpeg.UrlInput
import com.github.kokorin.jaffree.ffmpeg.UrlOutput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.writeText
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS
import kotlin.time.Instant

private val COPIED_CODECS = setOf("subrip", "ass", "webvtt")
private val MICRO_DVD_LINE = Regex("""^\{\d+}\{\d*}""", RegexOption.MULTILINE)
private const val CONVERTED_NAME = "converted.srt"

private const val SOURCE_NAME = "source.sub"

/** What [SubtitleExtractor] creates in its cache. */
private val CACHE_NAME = Regex("[0-9a-f]{32}")
private val VERSION_NAME = Regex("\\d+--?\\d+|partial\\d+")
private val OUTPUT_NAME = Regex("\\d+\\.(ass|vtt|srt)")

/** What is read before the rest of the file, starting a bit earlier for cues that are already shown. */
private val WINDOW = 15.minutes
private val WINDOW_LEAD = 15.seconds
private val WINDOW_TIMEOUT = 5.seconds
private const val MAX_TEXT_SIZE = 32L * 1024 * 1024

/** Reads text subtitles, keeping what ffmpeg made in [cachePath] as it has to read the whole media file. */
class SubtitleExtractor(
    private val cachePath: Path,
    private val retryDelay: Duration = 5.minutes,
    private val ffmpeg: () -> KillableFFmpeg,
) {
    /** Outlives the requests, so an extraction isn't repeated when a player gives up waiting. */
    private val scope = CoroutineScope(SupervisorJob() + IO)

    /** Failed ones stay for [retryDelay], so that not every request reads the whole file again. */
    private val extractions = ConcurrentHashMap<Path, Deferred<Unit>>()

    /**
     * Start to extract the text subtitles of [mediaFile] that are in [tracks], unless that was done before.
     *
     * @return whether they are ready after waiting for [timeout].
     */
    suspend fun extract(
        mediaFile: Path,
        tracks: List<SubtitleTrack>,
        timeout: Duration,
    ): Boolean {
        val extraction = withContext(IO) { extractTracks(mediaFile, tracks, cacheDirectory(mediaFile)) } ?: return true
        return withTimeoutOrNull(timeout) { extraction.await() } != null
    }

    /**
     * Read [track] from [mediaFile]. The first request extracts all of [tracks],
     * the text subtitles of the file, as that takes no longer than extracting one.
     *
     * @param fileStart the timestamp where [mediaFile] starts.
     */
    suspend fun readEmbedded(
        mediaFile: Path,
        track: SubtitleTrack,
        tracks: List<SubtitleTrack>,
        fileStart: Duration,
    ): List<SubtitleCue> {
        require(track in tracks && track.isEmbeddedText()) { "Not an embedded text subtitle: ${track.id}" }
        return withContext(IO) {
            val directory = cacheDirectory(mediaFile)
            extractTracks(mediaFile, tracks, directory)?.await()
            parse(directory.resolve(track.outputName()), track.language).relativeTo(fileStart)
        }
    }

    /**
     * Read what [track] shows for some minutes from [position], without waiting for the whole file.
     *
     * @param fileStart the timestamp where [mediaFile] starts.
     */
    suspend fun readWindow(
        mediaFile: Path,
        track: SubtitleTrack,
        position: Duration,
        fileStart: Duration,
    ): List<SubtitleCue> {
        return withContext(IO) {
            val directory = Files.createTempDirectory("subtitles")
            try {
                val output = directory.resolve(track.outputName())
                val start = (position - WINDOW_LEAD).coerceAtLeast(ZERO)
                val command = ffmpeg()
                command
                    .addInput(
                        UrlInput
                            .fromPath(mediaFile)
                            // Otherwise the first cue starts at zero, wherever it was found.
                            .addArgument("-copyts")
                            .addArguments("-ss", start.toDouble(SECONDS).toString())
                            .addArguments("-t", WINDOW.toDouble(SECONDS).toString()),
                    ).addOutput(
                        createOutput(track, output)
                            .addArguments("-flush_packets", "1")
                            // It would wait for the events before the window, and lose all when it is killed.
                            .apply { if (track.codec == "ass") addArguments("-ignore_readorder", "1") },
                    ).setLogLevel(LogLevel.ERROR)
                // With few subtitles the end of the window is only found much later in the file.
                withTimeoutOrNull(WINDOW_TIMEOUT) { command.executeCancellable() }
                if (!output.exists()) return@withContext emptyList()
                parse(output, track.language)
                    .relativeTo(fileStart)
                    .filter { it.end > start && it.start < start + WINDOW }
            } finally {
                directory.deleteRecursivelyQuietly()
            }
        }
    }

    /**
     * Read a subtitle [file] that is stored next to the video.
     *
     * @param frameRate of the video, some formats count frames.
     */
    suspend fun readExternal(
        file: Path,
        language: String?,
        frameRate: Double?,
    ): List<SubtitleCue> {
        return withContext(IO) {
            if (file.extension.lowercase() == "sub") {
                val directory = cacheDirectory(file, "$language $frameRate")
                extractOnce(directory) { output -> convert(file, language, frameRate, output) }?.await()
                parse(directory.resolve(CONVERTED_NAME), language)
            } else {
                parse(file, language)
            }
        }
    }

    /**
     * Deletes what was extracted from other files than [mediaFiles]. That includes what was made of files with
     * subtitles only, which is quickly made again.
     *
     * @see removeUnusedFiles
     */
    suspend fun removeUnused(
        mediaFiles: Collection<Path>,
        olderThan: Instant,
        allowsMany: Boolean,
    ): RemovedFiles {
        val used = withContext(IO) { mediaFiles.mapTo(HashSet()) { cacheName(it) } }
        val mutex = Mutex()
        val stored = cachePath
            .listFolders()
            .asSequence()
            .filter { CACHE_NAME.matches(it.name) }
            .mapNotNull { folder ->
                val files = folder
                    .listFolders()
                    .filter { VERSION_NAME.matches(it.name) }
                    .flatMap { it.listFiles() }
                    .filter { it.name == CONVERTED_NAME || it.name == SOURCE_NAME || OUTPUT_NAME.matches(it.name) }
                if (files.isEmpty()) null else StoredFiles(folder.name, folder, files)
            }
        return removeUnusedFiles(stored, olderThan, allowsMany, mutex = { mutex }) { names -> names.filterTo(HashSet()) { it in used } }
    }

    /** Returns once ffmpeg has stopped, as it would outlive the server. */
    suspend fun close() = scope.coroutineContext.job.cancelAndJoin()

    private fun extractTracks(
        mediaFile: Path,
        tracks: List<SubtitleTrack>,
        directory: Path,
    ): Deferred<Unit>? {
        val textTracks = tracks.filter { it.isEmbeddedText() }
        if (textTracks.isEmpty()) return null
        return extractOnce(directory) { output ->
            val command = ffmpeg()
            val input = UrlInput
                .fromPath(mediaFile)
                // Otherwise all cues are moved when one lies before the start of the file.
                .addArgument("-copyts")
                // One unreadable track must not fail the others.
                .addArguments("-max_error_rate", "1")
            command.addInput(input).setLogLevel(LogLevel.ERROR)
            textTracks.forEach { track ->
                command.addOutput(createOutput(track, output.resolve(track.outputName())))
            }
            command.executeCancellable()
        }
    }

    private fun createOutput(
        track: SubtitleTrack,
        file: Path,
    ): UrlOutput =
        UrlOutput
            .toPath(file)
            .addMap(0, track.streamIndex().toString())
            // ffmpeg would reject legacy charsets, and lose positions and drawings.
            .apply { if (track.codec in COPIED_CODECS) copyCodec(StreamType.SUBTITLE) }

    private suspend fun convert(
        file: Path,
        language: String?,
        frameRate: Double?,
        directory: Path,
    ) {
        // ffmpeg expects UTF-8.
        val content = readSubtitle(file, language)
        val source = directory.resolve(SOURCE_NAME)
        source.writeText(content)
        val input = UrlInput.fromPath(source)
        // Other formats with this extension reject the option.
        if (frameRate != null && MICRO_DVD_LINE.containsMatchIn(content)) input.addArguments("-subfps", frameRate.toString())
        val command = ffmpeg()
        command
            .addInput(input)
            .addOutput(UrlOutput.toPath(directory.resolve(CONVERTED_NAME)))
            .setLogLevel(LogLevel.ERROR)
        command.executeCancellable()
    }

    /** Let [extract] fill [directory] unless that is done or running, null when there is nothing to wait for. */
    private fun extractOnce(
        directory: Path,
        extract: suspend (Path) -> Unit,
    ): Deferred<Unit>? {
        if (directory.exists()) return null
        return extractions.computeIfAbsent(directory) {
            scope.async(start = CoroutineStart.LAZY) {
                try {
                    // Another request can have finished it in the meantime.
                    if (!directory.exists()) fill(directory, extract)
                    extractions.remove(directory)
                } catch (e: Exception) {
                    scope.launch {
                        delay(retryDelay)
                        extractions.remove(directory)
                    }
                    throw e
                }
            }
        }
    }

    private suspend fun fill(
        directory: Path,
        extract: suspend (Path) -> Unit,
    ) {
        val versions = directory.parent.createDirectories()
        versions.listDirectoryEntries().forEach { it.deleteRecursivelyQuietly() }
        val output = Files.createTempDirectory(versions, "partial")
        try {
            extract(output)
            Files.move(output, directory, ATOMIC_MOVE)
        } finally {
            output.deleteRecursivelyQuietly()
        }
    }

    /** One directory for each version of the file, so changed files are read again. */
    private fun cacheDirectory(
        file: Path,
        options: String = "",
    ): Path {
        return cachePath
            .resolve(cacheName(file, options))
            .resolve("${file.fileSize()}-${file.getLastModifiedTime().toMillis()}")
    }

    private fun cacheName(
        file: Path,
        options: String = "",
    ): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest("${file.toAbsolutePath()}$options".toByteArray())
            .toHexString(0, 16)
}

private fun SubtitleTrack.isEmbeddedText(): Boolean = !isImage && streamIndex() != null

private fun SubtitleTrack.outputName(): String {
    val extension = when (codec) {
        "ass" -> "ass"
        "webvtt" -> "vtt"
        else -> "srt"
    }
    return "${streamIndex()}.$extension"
}

private fun List<SubtitleCue>.relativeTo(fileStart: Duration): List<SubtitleCue> =
    if (fileStart == ZERO) {
        this
    } else {
        map { it.copy(start = (it.start - fileStart).coerceAtLeast(ZERO), end = it.end - fileStart) }.filter { it.end > ZERO }
    }

private fun parse(
    file: Path,
    language: String?,
): List<SubtitleCue> {
    val content = readSubtitle(file, language)
    return when (file.extension.lowercase()) {
        "ass", "ssa" -> parseAss(content)
        "vtt" -> parseWebVtt(content)
        else -> parseSubRip(content)
    }
}

private fun readSubtitle(
    file: Path,
    language: String?,
): String {
    require(file.fileSize() <= MAX_TEXT_SIZE) { "Too large for a subtitle: $file" }
    return decodeSubtitle(file.readBytes(), language)
}

/** Run ffmpeg, ending the process when the caller is cancelled. */
internal suspend fun KillableFFmpeg.executeCancellable() {
    coroutineScope {
        val result = async(IO) { execute() }
        try {
            result.await()
        } catch (e: CancellationException) {
            kill()
            throw e
        }
    }
}

private fun Path.deleteRecursivelyQuietly() {
    @OptIn(kotlin.io.path.ExperimentalPathApi::class)
    runCatching { deleteRecursively() }
}
