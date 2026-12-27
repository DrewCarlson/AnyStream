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
package anystream.presentation.settings.things

import anystream.presentation.core.Presenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.MapKey
import dev.zacsweers.metro.Multibinds

/**
 * The list of all things of a [ThingKind], and the page or form of the one that is open.
 *
 * Presenters add themselves with `@ContributesIntoMap(AppScope::class)` and [ThingKindKey]. A kind without one isn't shown.
 */
interface ThingsPresenter : Presenter<ThingsProps, ThingsModel>

@MapKey
annotation class ThingKindKey(
    val kind: ThingKind,
)

/** What the graphs of all apps and the web client have. */
@ContributesTo(AppScope::class)
interface ThingsBindings {
    @Multibinds(allowEmpty = true)
    val things: Map<ThingKind, ThingsPresenter>
}
