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
package anystream.ui.platform

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import anystream.ui.util.isTelevision

/** Of [ClipDescription], which only newer versions have. Older ones ignore it. */
private const val IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"

@Composable
internal actual fun rememberSecretCopying(): ((String) -> Unit)? {
    val context = LocalContext.current
    if (isTelevision()) return null
    return remember(context) {
        { secret ->
            // The label can be shown, so it is empty.
            val clip = ClipData.newPlainText("", secret)
            clip.description.extras = PersistableBundle().apply { putBoolean(IS_SENSITIVE, true) }
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.setPrimaryClip(clip)
        }
    }
}
