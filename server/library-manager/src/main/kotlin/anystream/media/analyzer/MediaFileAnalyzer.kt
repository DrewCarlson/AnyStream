/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.media.analyzer

import anystream.db.MediaLinkDao
import anystream.di.ServerScope
import anystream.disc.Disc
import anystream.disc.DiscException
import anystream.disc.discInputArguments
import anystream.disc.openDisc
import anystream.disc.toDiscException
import anystream.library.files.MeasuredFile
import anystream.media.VIDEO_EXTENSIONS
import anystream.media.util.toStreamEncoding
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingType
import anystream.models.api.MediaAnalyzerResult
import anystream.models.isDisc
import com.github.kokorin.jaffree.JaffreeException
import com.github.kokorin.jaffree.LogLevel
import com.github.kokorin.jaffree.StreamType
import com.github.kokorin.jaffree.ffprobe.FFprobe
import com.github.kokorin.jaffree.process.JaffreeAbnormalExitException
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.io.path.Path
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.jvm.java

/** What FFmpeg says about files that it could read, but doesn't understand. */
private const val INVALID_DATA = "Invalid data found"
private const val CHECKED_BYTES = 1024 * 1024

/** An album has many files, which are read at the same time. */
private const val AUDIO_READERS = 4

private val STREAM_ORDER = listOf(StreamEncodingType.VIDEO, StreamEncodingType.AUDIO, StreamEncodingType.SUBTITLE)

@SingleIn(ServerScope::class)
@Inject
class MediaFileAnalyzer(
    private val ffprobe: () -> FFprobe,
    private val mediaLinkDao: MediaLinkDao,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** @throws DiscException when one of them is a disc that can't be played. */
    suspend fun analyzeMediaFiles(
        mediaLinkIds: List<MediaLinkId>,
        overwrite: Boolean = false,
    ): List<MediaAnalyzerResult> {
        val mediaLinks = mediaLinkDao.findByIds(mediaLinkIds)

        logger.debug(
            "Importing stream details for {} item(s), ignored {} invalid item(s)",
            mediaLinkIds.size,
            mediaLinkIds.size - mediaLinks.size,
        )

        return mediaLinks
            .filter { mediaLink ->
                val extension = mediaLink.filePath?.substringAfterLast('.', "")?.lowercase()
                mediaLink.isDisc || (!extension.isNullOrBlank() && VIDEO_EXTENSIONS.contains(extension))
            }.mapNotNull { mediaLink ->
                val hasDetails = mediaLinkDao.countStreamDetails(mediaLink.id) > 0
                if (!hasDetails || overwrite) {
                    val result = processCurrentFile(mediaLink)
                    if (result !is MediaAnalyzerResult.Success) return@mapNotNull result
                    try {
                        if (result.streams.isNotEmpty()) {
                            mediaLinkDao.insertStreamDetails(result.streams)
                        }
                        result
                    } catch (e: Throwable) {
                        currentCoroutineContext().ensureActive()
                        logger.error("Failed to update stream data", e)
                        MediaAnalyzerResult.ErrorDatabaseException(e.stackTraceToString())
                    }
                } else {
                    null
                }
            }.also { results -> logger.debug("Processed {} item(s)", results.size) }
            .ifEmpty { listOf(MediaAnalyzerResult.ErrorNothingToImport) }
    }

    /** The streams of files with sound only, which are read when somebody asks for them. */
    suspend fun readAudioFiles(mediaLinks: List<MediaLink>): Map<MediaLinkId, List<StreamEncoding>> =
        coroutineScope {
            val slots = Semaphore(AUDIO_READERS)
            mediaLinks
                .map { mediaLink -> async { mediaLink.id to slots.withPermit { readAudioFile(mediaLink) } } }
                .awaitAll()
                .filter { (_, streams) -> streams.isNotEmpty() }
                .toMap()
        }

    private suspend fun readAudioFile(mediaLink: MediaLink): List<StreamEncoding> {
        val path = mediaLink.filePath ?: return emptyList()
        val streams = measure(Path(path))?.streams.orEmpty()
        return streams.filter { it.type == StreamEncodingType.AUDIO }.map { it.copy(mediaLinkId = mediaLink.id) }
    }

    /** Reads a file that isn't in a library, or not yet. Without any streams when it's broken, and null when that isn't known. */
    suspend fun measure(file: Path): MeasuredFile? {
        val streams = try {
            if (!withContext(Dispatchers.IO) { file.isRegularFile() }) return null
            readStreams(MediaLinkId(file.toString()), file.toString(), disc = null)
        } catch (e: JaffreeException) {
            // The disk can be the reason as well.
            if (!e.isAboutContent() || !withContext(Dispatchers.IO) { file.canBeRead() }) {
                logger.warn("A video couldn't be checked: {}", e.message)
                return null
            }
            emptyList()
        }
        return MeasuredFile(streams.mapNotNull { it.duration }.maxOrNull(), streams)
    }

    /** Everything else can be the fault of the server, like a missing program or too little memory. */
    private fun JaffreeException.isAboutContent(): Boolean =
        this is JaffreeAbnormalExitException && processErrorLogMessages.any { INVALID_DATA in it.message }

    /** The start and the end, where the structure of a video is. */
    private fun Path.canBeRead(): Boolean =
        try {
            FileChannel.open(this, StandardOpenOption.READ).use { channel ->
                listOf(0, channel.size() - CHECKED_BYTES).all { position ->
                    val buffer = ByteBuffer.allocate(CHECKED_BYTES)
                    val start = position.coerceAtLeast(0)
                    while (buffer.hasRemaining() && channel.read(buffer, start + buffer.position()) >= 0) {}
                    buffer.position().toLong() == minOf(channel.size(), CHECKED_BYTES.toLong())
                }
            }
        } catch (_: IOException) {
            false
        }

    /** Reads the file again when a scan noticed meanwhile that it was replaced, or moved before it could be read. */
    private suspend fun processCurrentFile(mediaLink: MediaLink): MediaAnalyzerResult {
        val result: Result<MediaAnalyzerResult> = try {
            Result.success(processMediaFileStreams(mediaLink))
        } catch (e: DiscException) {
            // It can still have been copied.
            Result.failure(e)
        }
        val current = mediaLinkDao.findById(mediaLink.id) ?: return MediaAnalyzerResult.ErrorFileNotFound
        val isReplaced = mediaLink.modifiedAt != null &&
            (current.sizeBytes != mediaLink.sizeBytes || current.modifiedAt != mediaLink.modifiedAt)
        val isMoved = current.filePath != mediaLink.filePath && result.getOrNull() !is MediaAnalyzerResult.Success
        return if (isReplaced || isMoved) processCurrentFile(current) else result.getOrThrow()
    }

    private suspend fun processMediaFileStreams(mediaLink: MediaLink): MediaAnalyzerResult {
        if (!Path(mediaLink.filePath.orEmpty()).exists()) {
            logger.error("Media file reference path does not exist: {} {}", mediaLink.id, mediaLink.filePath)
            return MediaAnalyzerResult.ErrorFileNotFound
        }

        logger.debug("Processing media streams for {}", mediaLink)
        val disc = if (mediaLink.isDisc) withContext(Dispatchers.IO) { openDisc(Path(mediaLink.filePath.orEmpty())) } else null
        return try {
            val streams = readStreams(mediaLink.id, mediaLink.filePath.orEmpty(), disc)
            MediaAnalyzerResult.Success(mediaLink.id.value, streams)
        } catch (e: JaffreeException) {
            if (disc != null) throw e.toDiscException()
            logger.error("FFProbe error, failed to extract stream details", e)
            MediaAnalyzerResult.ProcessError(e.stackTraceToString())
        }
    }

    private suspend fun readStreams(
        mediaLinkId: MediaLinkId,
        filePath: String,
        disc: Disc?,
    ): List<StreamEncoding> {
        val result = try {
            runInterruptible(Dispatchers.IO) {
                ffprobe().run {
                    setShowStreams(true)
                    setShowFormat(true)
                    if (disc == null) {
                        setInput(filePath)
                    } else {
                        setLogLevel(LogLevel.ERROR)
                        discInputArguments(disc.script).forEach { addArgument(it) }
                        setInput(disc.script)
                    }
                    execute()
                }
            }
        } catch (e: JaffreeException) {
            // ffprobe also fails when the caller was cancelled.
            currentCoroutineContext().ensureActive()
            throw e
        }
        return result.streams
            // Covers are no videos.
            .filterNot { it.codecType == StreamType.VIDEO && it.disposition?.attachedPic == true }
            .mapNotNull { stream ->
                val encoding = stream.toStreamEncoding(mediaLinkId, result.format?.duration)
                disc?.languageOf(stream.index)?.let { encoding?.copy(language = it) } ?: encoding
            }.sortedBy { STREAM_ORDER.indexOf(it.type) }
    }
}
