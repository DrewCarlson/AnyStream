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
package anystream.components.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.models.ImageType
import anystream.models.MetadataId
import anystream.presentation.media.pictureDelay
import anystream.state.LocalMediaImageVersions
import kotlinx.coroutines.delay
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Img
import kotlin.time.Duration.Companion.milliseconds

/** As long as the transition of `.as-artwork`, after which nothing is seen through the new picture. */
private val FADE = 300.milliseconds

/**
 * A picture of the server, which can still be loading it. It's asked for again until it's there, and what was shown before stays
 * below it until then.
 *
 * @param earlierUrl of the metadata provider, when the page before has shown that.
 */
@Composable
internal fun MediaArtwork(
    id: MetadataId,
    type: String,
    description: String,
    width: Int,
    earlierUrl: String? = null,
) {
    val client = LocalAnyStreamClient.current
    val version = LocalMediaImageVersions.current.version(id, ImageType.fromLegacyString(type) ?: ImageType.POSTER)
    val url = client.images.buildImageUrl(type, id, width) + if (version > 0L) "&t=$version" else ""
    Artwork(url, type, description, earlierUrl, resetKey = id)
}

/** @param url null as long as the server doesn't have the title. */
@Composable
internal fun Artwork(
    url: String?,
    type: String,
    description: String,
    earlierUrl: String?,
    resetKey: Any? = null,
) {
    var shownUrl by remember(resetKey) { mutableStateOf(earlierUrl) }
    var hasFailed by remember(url) { mutableStateOf(false) }
    Div({ classes("as-artwork") }) {
        val shown = shownUrl
        if (shown == null && (hasFailed || url == null)) {
            Div({
                classes("as-media-artwork-fallback")
                attr("role", "img")
                attr("aria-label", description.ifBlank { "No artwork" })
            }) {
                if (type != "backdrop") MediaIcon("film")
            }
        }
        listOfNotNull(shown, url).distinct().forEach { layer ->
            key(layer) {
                ArtworkLayer(
                    url = layer,
                    type = type,
                    description = if (layer == url) description else "",
                    isRemote = layer == earlierUrl,
                    isShown = layer == shown,
                    onShown = { if (layer == url) shownUrl = layer },
                    onFail = { if (layer == url) hasFailed = true else shownUrl = null },
                )
            }
        }
    }
}

@Composable
private fun ArtworkLayer(
    url: String,
    type: String,
    description: String,
    isRemote: Boolean,
    isShown: Boolean,
    onShown: () -> Unit,
    onFail: () -> Unit,
) {
    val currentOnShown by rememberUpdatedState(onShown)
    val currentOnFail by rememberUpdatedState(onFail)
    var failures by remember { mutableIntStateOf(0) }
    var tries by remember { mutableIntStateOf(0) }
    var isLoaded by remember { mutableStateOf(false) }
    // It was on the screen before.
    val fades = remember { !isShown }
    LaunchedEffect(failures) {
        if (failures == 0) return@LaunchedEffect
        delay(pictureDelay(failures))
        tries = failures
    }
    LaunchedEffect(isLoaded) {
        if (!isLoaded) return@LaunchedEffect
        delay(FADE)
        currentOnShown()
    }
    // The handler belongs to one address, and a new element asks for it again.
    key(tries) {
        Img(url, description) {
            if (type == "backdrop") attr("fetchpriority", "high") else attr("loading", "lazy")
            // Nobody there has to know where the server is.
            if (isRemote) attr("referrerpolicy", "no-referrer")
            ref { element ->
                if (fades) element.classList.add("is-loading")
                element.onload = {
                    element.classList.remove("is-loading")
                    isLoaded = true
                    null
                }
                element.onerror = { _, _, _, _, _ ->
                    failures = tries + 1
                    currentOnFail()
                    null
                }
                onDispose {
                    element.onload = null
                    element.onerror = null
                }
            }
        }
    }
}
