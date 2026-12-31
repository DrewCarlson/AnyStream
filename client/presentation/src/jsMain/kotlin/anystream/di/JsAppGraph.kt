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
package anystream.di

import anystream.client.AnyStreamClient
import anystream.client.CoreBindings
import anystream.presentation.app.AppPresenter
import anystream.presentation.pairing.PairingScannerScreenPresenter
import anystream.presentation.policies.PolicyPresenters
import anystream.presentation.profile.StartScreenPresenter
import anystream.presentation.settings.AllSettingsPresenter
import anystream.presentation.settings.pages.SettingFormPresenter
import anystream.presentation.settings.pages.SettingsPlatform
import anystream.presentation.settings.things.StepsPresenter
import anystream.presentation.settings.things.ThingKind
import anystream.presentation.settings.things.ThingsPresenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.DependencyGraph
import dev.zacsweers.metro.Provides

@ContributesTo(AppScope::class)
@BindingContainer
object JsBindings {
    @Provides
    fun provideSettingsPlatform(): SettingsPlatform = SettingsPlatform(isBrowser = true, asksForGoogleCast = true)
}

@DependencyGraph(
    AppScope::class,
    bindingContainers = [CoreBindings::class],
)
interface JsAppGraph {
    val client: AnyStreamClient
    val appPresenter: AppPresenter
    val startScreenPresenter: StartScreenPresenter
    val allSettingsPresenter: AllSettingsPresenter
    val things: Map<ThingKind, ThingsPresenter>
    val formPresenter: SettingFormPresenter
    val stepsPresenter: StepsPresenter
    val policyPresenters: PolicyPresenters
    val pairingPresenter: PairingScannerScreenPresenter

    @DependencyGraph.Factory
    fun interface Factory {
        fun create(): JsAppGraph
    }
}
