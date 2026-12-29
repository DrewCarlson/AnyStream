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
package anystream.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import anystream.presentation.media.pictureDelay
import anystream.ui.theme.Motion
import anystream.ui.util.prefersReducedMotion
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

/**
 * A picture that the server can still be loading. It's asked for again until it's there, and [earlierUrl] is shown meanwhile.
 *
 * @param earlierUrl what was on the screen before, like the picture of the metadata provider.
 */
@Composable
internal fun TitlePicture(
    url: String?,
    earlierUrl: String?,
    modifier: Modifier = Modifier,
    fadeMillis: Int = Motion.STANDARD,
    alignment: Alignment = Alignment.Center,
) {
    val fade = if (prefersReducedMotion()) 0 else fadeMillis
    var shownUrl by remember { mutableStateOf<String?>(null) }
    Box(modifier) {
        val isCovered = url != null && url == shownUrl
        if (earlierUrl != null && earlierUrl != url && !isCovered) Picture(earlierUrl, tries = 0, fade, alignment)
        if (url != null) key(url) { StoredPicture(url, fade, alignment, onShow = { shownUrl = url }) }
    }
}

@Composable
private fun StoredPicture(
    url: String,
    fadeMillis: Int,
    alignment: Alignment,
    onShow: () -> Unit,
) {
    val currentOnShow by rememberUpdatedState(onShow)
    var failures by remember { mutableIntStateOf(0) }
    var tries by remember { mutableIntStateOf(0) }
    var isLoaded by remember { mutableStateOf(false) }
    LaunchedEffect(failures) {
        if (failures == 0) return@LaunchedEffect
        delay(pictureDelay(failures))
        tries = failures
    }
    LaunchedEffect(isLoaded) {
        if (!isLoaded) return@LaunchedEffect
        delay(fadeMillis.milliseconds)
        currentOnShow()
    }
    // A request that is equal to the last one isn't sent.
    key(tries) { Picture(url, tries, fadeMillis, alignment, onLoad = { isLoaded = true }, onError = { failures = tries + 1 }) }
}

@Composable
private fun Picture(
    url: String,
    tries: Int,
    fadeMillis: Int,
    alignment: Alignment,
    onLoad: () -> Unit = {},
    onError: () -> Unit = {},
) {
    val context = LocalPlatformContext.current
    AsyncImage(
        model = remember(context, url, tries, fadeMillis) {
            ImageRequest
                .Builder(context)
                .data(url)
                // The cache also remembers that a picture is missing.
                .diskCachePolicy(if (tries == 0) CachePolicy.ENABLED else CachePolicy.WRITE_ONLY)
                .crossfade(fadeMillis)
                .build()
        },
        contentDescription = null,
        contentScale = ContentScale.Crop,
        alignment = alignment,
        onSuccess = { onLoad() },
        onError = { onError() },
        modifier = Modifier.fillMaxSize(),
    )
}
