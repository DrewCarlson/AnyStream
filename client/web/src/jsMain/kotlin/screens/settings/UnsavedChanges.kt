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
package anystream.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import anystream.components.settings.CopiedQuestion
import anystream.components.settings.DiscardQuestion
import app.softwork.routingcompose.Path
import app.softwork.routingcompose.Router
import kotlinx.browser.window
import org.w3c.dom.events.Event

/** Keeps the page of a form with changes until the user has decided what happens with them. */
internal class UnsavedChanges {
    private class Form(
        val address: String,
        val isShownOnce: Boolean,
        val onDiscard: () -> Unit,
    )

    private var form: Form? = null

    /** What has to be asked for, null without a question. Leads to where the user wanted to go. */
    var wanted: (() -> Unit)? by mutableStateOf(null)
        private set

    /** Whether it is about a secret that can't be seen again, and not about a form. */
    val isShownOnce: Boolean get() = form?.isShownOnce == true

    /** Until [release]. Dialogs and places of the page at [address] can still be opened. */
    fun hold(
        address: String,
        isShownOnce: Boolean = false,
        onDiscard: () -> Unit,
    ) {
        form = Form(address, isShownOnce, onDiscard)
    }

    fun release() {
        form = null
        wanted = null
    }

    /** Whether [address] can be opened without asking. Otherwise the question is open and [onLeave] waits for the answer. */
    fun canLeave(
        address: String,
        onLeave: () -> Unit,
    ): Boolean {
        val form = form ?: return true
        if (address.withoutPlace() == form.address.withoutPlace()) return true
        wanted = onLeave
        return false
    }

    fun keepEditing() {
        wanted = null
    }

    fun discard() {
        val leave = wanted
        val discarded = form
        release()
        discarded?.onDiscard?.invoke()
        leave?.invoke()
    }

    /** By then the browser has already changed the address, so it gets the one of the form again before the router notices. */
    @Composable
    fun WatchBrowser() {
        DisposableEffect(Unit) {
            val onBack: (Event) -> Unit = onBack@{ event ->
                val address = form?.address ?: return@onBack
                // The entry with the form is the newest one then, so what was wanted is the one before it.
                if (canLeave(window.location.pathname + window.location.search) { window.history.back() }) return@onBack
                event.stopImmediatePropagation()
                window.history.pushState(null, "", address)
            }
            // The router has a listener for the same event, which must not be the first.
            window.addEventListener("popstate", onBack, true)
            onDispose { window.removeEventListener("popstate", onBack, true) }
        }
    }
}

private fun String.withoutPlace(): String = substringBefore('#').substringBefore('?')

internal val LocalUnsavedChanges = staticCompositionLocalOf { UnsavedChanges() }

/** Nothing leaves [address] without a question while a form there [hasChanges]. */
@Composable
internal fun HoldUnsavedChanges(
    hasChanges: Boolean,
    address: String,
    isShownOnce: Boolean = false,
    onDiscard: () -> Unit,
) {
    val changes = LocalUnsavedChanges.current
    val currentOnDiscard by rememberUpdatedState(onDiscard)
    DisposableEffect(changes, hasChanges, address) {
        if (hasChanges) changes.hold(address, isShownOnce) { currentOnDiscard() }
        onDispose { if (hasChanges) changes.release() }
    }
}

/** The router of the app. All links use it, so none of them loses what isn't saved, and each one can lead to a place of a page. */
internal class GuardedRouter(
    private val router: Router,
    private val changes: UnsavedChanges,
) : Router {
    override val currentPath: Path get() = router.currentPath

    override fun navigate(
        to: String,
        hide: Boolean,
        replace: Boolean,
    ) {
        if (changes.canLeave(to) { open(to, hide, replace) }) open(to, hide, replace)
    }

    private fun open(
        to: String,
        hide: Boolean,
        replace: Boolean,
    ) {
        router.navigate(to, hide, replace)
        SettingsPlace.open(to.substringAfter('#', ""))
    }

    @Composable
    override fun getPath(initPath: String): State<String> = router.getPath(initPath)
}

@Composable
internal fun UnsavedChangesDialog(changes: UnsavedChanges) {
    when {
        changes.wanted == null -> Unit
        changes.isShownOnce -> CopiedQuestion(onKeep = changes::keepEditing, onLeave = changes::discard)
        else -> DiscardQuestion(onKeep = changes::keepEditing, onDiscard = changes::discard)
    }
}
