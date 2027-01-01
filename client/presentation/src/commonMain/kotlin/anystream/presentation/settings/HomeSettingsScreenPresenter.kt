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
package anystream.presentation.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType
import anystream.models.api.PinnedRowId
import anystream.presentation.core.Presenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.call.NoTransformationFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data object HomeSettingsScreenProps

@SingleIn(AppScope::class)
@Inject
class HomeSettingsScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<HomeSettingsScreenProps, HomeSettingsScreenModel> {
    @Composable
    override fun model(props: HomeSettingsScreenProps): HomeSettingsScreenModel {
        var retryTick by remember { mutableIntStateOf(0) }
        return key(retryTick) { produceRows(onRetry = { retryTick += 1 }) }
    }

    @Composable
    private fun produceRows(onRetry: () -> Unit): HomeSettingsScreenModel {
        val scope = rememberCoroutineScope()
        val saving = remember { Mutex() }
        var saved by remember {
            mutableStateOf(
                client.library.homeLayout.value
                    ?.rows,
            )
        }
        // Shown at once, until it is saved or failed.
        var changed by remember { mutableStateOf<List<HomeRow>?>(null) }
        var failure by remember { mutableStateOf<HomeSettingsScreenModel.LoadingFailed?>(null) }
        var message by remember { mutableStateOf<String?>(null) }

        LaunchedEffect(Unit) {
            try {
                val known = saved
                val rows = client.library.homeLayout
                    .get()
                    .rows
                // The user may have changed them meanwhile.
                if (saved === known) saved = rows
            } catch (e: CancellationException) {
                throw e
            } catch (_: NoTransformationFoundException) {
                // Older servers answer unknown paths with the web client.
                failure = HomeSettingsScreenModel.LoadingFailed("Update your server to customize your home screen.", onRetry = null)
            } catch (_: Throwable) {
                failure = HomeSettingsScreenModel.LoadingFailed("Couldn't load your home screen.", onRetry)
            }
        }

        fun changeRows(rows: List<HomeRow>) {
            val keptIds = rows.map(HomeRow::id)
            val removedIds = (changed ?: saved)
                .orEmpty()
                .map(HomeRow::id)
                .filterNot(keptIds::contains)
                .mapNotNull { PinnedRowId.parse(it) }
            changed = rows
            scope.launch {
                try {
                    // One after the other, so that the last change also is the last for the server.
                    // Leaving the screen must not lose it.
                    withContext(NonCancellable) {
                        saving.withLock {
                            removedIds.forEach { id ->
                                client.library.setPinned(id, false)
                                // It is gone, even when the rest can't be saved.
                                saved = saved?.filterNot { it.id == id.toString() }
                            }
                            if (changed !== rows) return@withLock
                            client.library.saveHomeLayout(rows)
                            saved = rows
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    if (changed === rows) message = "Couldn't save your home screen. Check your connection and try again."
                }
                if (changed === rows) changed = null
            }
        }

        val rows = changed ?: saved ?: return failure ?: HomeSettingsScreenModel.Loading
        val usualRows = rows.inUsualOrder()
        return HomeSettingsScreenModel.Loaded(
            rows = rows,
            onRowsChange = ::changeRows,
            onReset = { changeRows(usualRows) }.takeIf { rows != usualRows },
            message = message,
            onMessageShown = { message = null },
        )
    }
}

/** All of them are shown. Those of newer servers, whose usual place isn't known here, come last. */
private fun List<HomeRow>.inUsualOrder(): List<HomeRow> {
    val places = HomeRowType.entries.associate { it.id to it.ordinal }
    return sortedBy { places[it.id] ?: places.size }.map { it.copy(isHidden = false) }
}
