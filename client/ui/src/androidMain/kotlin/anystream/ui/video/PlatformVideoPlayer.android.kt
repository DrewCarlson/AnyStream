/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.ui.video

import android.graphics.Rect
import androidx.activity.compose.LocalActivity
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.toAndroidRectF
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.modifiers.resizeWithContentScale
import androidx.media3.ui.compose.state.rememberPresentationState

@OptIn(UnstableApi::class)
@Composable
internal actual fun PlatformVideoPlayer(
    playerHandle: PlayerHandle,
    modifier: Modifier,
) {
    if (playerHandle is CastPlayerHandle) return CastPicture(playerHandle, modifier)
    val media3Handle = remember(playerHandle) { playerHandle as Media3PlayerHandle }
    val activity = LocalActivity.current

    LifecycleEventEffect(Lifecycle.Event.ON_START) { media3Handle.setVisible(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        // The next activity continues at once.
        if (activity?.isChangingConfigurations != true) media3Handle.setVisible(false)
    }

    val isInPictureInPicture by media3Handle.isInPictureInPicture.collectAsState()
    DisposableEffect(media3Handle, activity, isInPictureInPicture) {
        // Everything around a small window would use the refresh rate, too.
        if (!isInPictureInPicture) activity?.window?.let(media3Handle.refreshRate::attach)
        onDispose { media3Handle.refreshRate.detach() }
    }

    val presentationState = rememberPresentationState(media3Handle.player)
    val videoSize = presentationState.videoSizeDp
    val scaledModifier = Modifier.resizeWithContentScale(ContentScale.Fit, videoSize)
    var bounds by remember { mutableStateOf<Rect?>(null) }

    PictureInPicture(
        playerHandle = media3Handle,
        aspectRatio = videoSize?.takeIf { it.isSpecified && it.height > 0f }?.let { it.width / it.height },
        bounds = bounds,
    )

    PlayerSurface(
        player = media3Handle.player,
        modifier = modifier
            .then(scaledModifier)
            .fillMaxSize()
            .onGloballyPositioned { bounds = Rect().apply(it.boundsInWindow().toAndroidRectF()::roundOut) },
    )
}
