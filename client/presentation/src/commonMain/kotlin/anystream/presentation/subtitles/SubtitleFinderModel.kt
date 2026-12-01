/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.presentation.subtitles

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClientException
import anystream.client.api.SubtitlesApiClient
import anystream.models.KNOWN_LANGUAGES
import anystream.models.MediaLinkId
import anystream.models.SubtitleTrack
import anystream.models.api.DownloadedSubtitle
import anystream.models.api.OnlineSubtitle
import anystream.models.languageName
import io.ktor.client.call.NoTransformationFoundException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Lets the user find subtitles at an online provider and download them to the server. */
data class SubtitleFinderModel(
    /** The code of the language to look for, null until it is known. */
    val language: String? = null,
    /** Codes and names. */
    val languages: List<Pair<String, String>> = emptyList(),
    /** The best one comes first. Null while they are searched, or when that isn't possible. */
    val results: List<OnlineSubtitle>? = null,
    /** What the server has downloaded for this file before. */
    val downloaded: List<DownloadedSubtitle> = emptyList(),
    /** Nothing else can be started until it is done. */
    val downloading: OnlineSubtitle? = null,
    val message: String? = null,
    val onSelectLanguage: (String) -> Unit = {},
    /** Null when it wouldn't help. */
    val onRetry: (() -> Unit)? = null,
    val onDownload: (OnlineSubtitle) -> Unit = {},
    val onDelete: (DownloadedSubtitle) -> Unit = {},
) {
    val isSearching: Boolean get() = results == null && message == null

    fun isDownloaded(subtitle: OnlineSubtitle): Boolean =
        downloaded.any { it.provider == subtitle.provider && it.fileId == subtitle.fileId }
}

/**
 * @param sessionToken of the player that shows what is downloaded.
 * @param onDownload gets the new track and the token that it was requested with.
 */
@Composable
fun produceSubtitleFinder(
    client: SubtitlesApiClient,
    mediaLinkId: MediaLinkId,
    sessionToken: () -> String? = { null },
    onDownload: (track: SubtitleTrack, token: String?) -> Unit = { _, _ -> },
): SubtitleFinderModel =
    key(mediaLinkId) {
        val scope = rememberCoroutineScope()
        var attempt by remember { mutableIntStateOf(0) }
        var state by remember { mutableStateOf(SubtitleFinderModel()) }

        LaunchedEffect(attempt) {
            state = state.copy(message = null, onRetry = null, results = null)
            state = try {
                if (state.language == null) {
                    val downloads = client.getDownloads(mediaLinkId)
                    state = state.copy(
                        // Without a problem the language is searched next.
                        language = downloads.language.takeIf { downloads.problem == null },
                        languages = (KNOWN_LANGUAGES + (downloads.language to languageName(downloads.language))).toList(),
                        downloaded = downloads.subtitles,
                        message = downloads.problem,
                    )
                }
                val language = state.language ?: return@LaunchedEffect
                val response = client.search(mediaLinkId, language)
                val problem = response.problem
                when {
                    problem != null -> state.copy(message = problem, onRetry = { attempt++ })
                    response.subtitles.isEmpty() -> state.copy(results = emptyList(), message = "No subtitles found in this language.")
                    else -> state.copy(results = response.subtitles)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                state.copy(message = e.explain("Couldn't search for subtitles."), onRetry = { attempt++ })
            }
        }

        fun download(subtitle: OnlineSubtitle) {
            if (state.downloading != null) return
            state = state.copy(downloading = subtitle, message = null)
            scope.launch {
                val token = sessionToken()
                val problem = try {
                    val response = client.download(mediaLinkId, subtitle, token)
                    val track = response.track
                    if (track == null) {
                        response.problem ?: "The subtitles couldn't be downloaded."
                    } else {
                        onDownload(track, token)
                        // They are stored, so failing to show them in the list isn't worth a message.
                        runCatching { client.getDownloads(mediaLinkId) }.onSuccess { state = state.copy(downloaded = it.subtitles) }
                        null
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    e.explain("Couldn't download the subtitles.")
                }
                state = state.copy(downloading = null, message = problem)
            }
        }

        fun delete(subtitle: DownloadedSubtitle) {
            scope.launch {
                val message = try {
                    client.delete(mediaLinkId, subtitle.id)
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // Somebody else was faster.
                    if (e.status == HttpStatusCode.NotFound) null else e.explain("Couldn't remove the subtitles.")
                }
                val remaining = if (message == null) state.downloaded - subtitle else state.downloaded
                state = state.copy(downloaded = remaining, message = message)
            }
        }
        state.copy(
            onSelectLanguage = {
                if (it != state.language) {
                    state = state.copy(language = it)
                    attempt++
                }
            },
            onDownload = ::download,
            onDelete = ::delete,
        )
    }

private val Throwable.status: HttpStatusCode? get() = (this as? AnyStreamClientException)?.response?.status

private fun Throwable.explain(failure: String): String =
    when {
        // Older servers answer unknown paths with the web client.
        this is NoTransformationFoundException -> "This server doesn't support searching for subtitles yet."

        status == HttpStatusCode.NotFound -> "This file was removed or isn't shared with you."

        else -> "$failure Check your connection and try again."
    }
