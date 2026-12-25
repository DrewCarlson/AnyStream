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
package anystream.ui.video

import android.app.Activity
import android.app.PictureInPictureParams
import android.graphics.Rect
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import anystream.client.LeaveAction
import kotlin.math.roundToInt

/** The system allows up to 2.39:1 in both directions. */
private const val MAX_ASPECT_RATIO = 2.39f
private const val ASPECT_RATIO_SCALE = 1000

/**
 * Continue in a small window when the user leaves the app while something plays.
 *
 * @param aspectRatio of the video, null while it is unknown.
 * @param bounds of the video in the window.
 */
@Composable
internal fun PictureInPicture(
    playerHandle: Media3PlayerHandle,
    aspectRatio: Float?,
    bounds: Rect?,
) {
    val activity = LocalActivity.current as? ComponentActivity ?: return
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || playerHandle.leaveAction != LeaveAction.PICTURE_IN_PICTURE) return

    val playWhenReady by playerHandle.playWhenReadyFlow.collectAsState()
    val state by playerHandle.stateFlow.collectAsState()
    val canEnter = canEnterPictureInPicture(playWhenReady, state)
    val params = remember(canEnter, aspectRatio, bounds) { createParams(canEnter, aspectRatio, bounds) }
    val currentCanEnter by rememberUpdatedState(canEnter)
    val currentParams by rememberUpdatedState(params)

    LaunchedEffect(activity, params) { activity.setPictureInPictureParams(params) }

    DisposableEffect(activity, playerHandle) {
        val onModeChanged = Consumer<PictureInPictureModeChangedInfo> {
            playerHandle.isInPictureInPicture.value = it.isInPictureInPictureMode
        }
        val onLeave = Runnable {
            // Newer versions enter by themselves.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && currentCanEnter) {
                activity.enterPictureInPictureMode(currentParams)
            }
        }
        playerHandle.isInPictureInPicture.value = activity.isInPictureInPictureMode
        activity.addOnPictureInPictureModeChangedListener(onModeChanged)
        activity.addOnUserLeaveHintListener(onLeave)
        onDispose {
            activity.removeOnPictureInPictureModeChangedListener(onModeChanged)
            activity.removeOnUserLeaveHintListener(onLeave)
            playerHandle.isInPictureInPicture.value = false
            activity.disableAutoEnter()
            // Otherwise the small window would show the rest of the app.
            if (activity.isInPictureInPictureMode && !activity.isChangingConfigurations) activity.moveTaskToBack(false)
        }
    }
}

@RequiresApi(Build.VERSION_CODES.O)
private fun Activity.disableAutoEnter() {
    if (!isDestroyed) setPictureInPictureParams(createParams(canEnter = false, aspectRatio = null, bounds = null))
}

@RequiresApi(Build.VERSION_CODES.O)
private fun createParams(
    canEnter: Boolean,
    aspectRatio: Float?,
    bounds: Rect?,
): PictureInPictureParams =
    PictureInPictureParams
        .Builder()
        .setAspectRatio(aspectRatio?.let { Rational(limitAspectRatio(it), ASPECT_RATIO_SCALE) })
        .setSourceRectHint(bounds)
        .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setAutoEnterEnabled(canEnter) }
        .build()

/** Not while paused, after the end or after an error. */
internal fun canEnterPictureInPicture(
    playWhenReady: Boolean,
    state: PlayerHandle.State,
): Boolean = playWhenReady && (state == PlayerHandle.State.BUFFERING || state == PlayerHandle.State.READY)

/** The closest allowed width for a height of [ASPECT_RATIO_SCALE]. */
internal fun limitAspectRatio(aspectRatio: Float): Int {
    val width = (aspectRatio * ASPECT_RATIO_SCALE).roundToInt()
    // Rounded up, as the smallest one is 1:2.39.
    val min = (ASPECT_RATIO_SCALE / MAX_ASPECT_RATIO).toInt() + 1
    return width.coerceIn(min, (ASPECT_RATIO_SCALE * MAX_ASPECT_RATIO).toInt())
}
