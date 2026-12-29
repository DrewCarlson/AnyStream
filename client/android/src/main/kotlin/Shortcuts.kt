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
package anystream.android

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import anystream.ui.util.isTelevision

internal const val ACTION_CONTINUE = "anystream.action.CONTINUE"
internal const val ACTION_SEARCH = "anystream.action.SEARCH"
internal const val ACTION_DOWNLOADS = "anystream.action.DOWNLOADS"

/** Only of a notification. */
internal const val ACTION_REQUESTS = "anystream.action.REQUESTS"

/** Also only of a notification. */
internal const val ACTION_HOUSEHOLD = "anystream.action.HOUSEHOLD"

/** What a long press on the icon of the app offers. Not in a file, as that can't name the package of debug builds. */
internal fun publishShortcuts(context: Context) {
    if (context.packageManager.isTelevision) return

    fun shortcut(
        action: String,
        label: String,
        icon: Int,
    ) = ShortcutInfoCompat
        .Builder(context, action)
        .setShortLabel(label)
        .setIcon(IconCompat.createWithResource(context, icon))
        .setIntent(Intent(action, null, context, MainActivity::class.java))
        .build()

    val shortcuts = listOf(
        shortcut(ACTION_CONTINUE, "Continue watching", R.drawable.ic_shortcut_continue),
        shortcut(ACTION_SEARCH, "Search", R.drawable.ic_shortcut_search),
        shortcut(ACTION_DOWNLOADS, "Saved", R.drawable.ic_shortcut_downloads),
    )
    try {
        ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
    } catch (e: IllegalStateException) {
        // The device is still locked after a restart.
        println("[shortcuts] failed to publish: $e")
    }
}
