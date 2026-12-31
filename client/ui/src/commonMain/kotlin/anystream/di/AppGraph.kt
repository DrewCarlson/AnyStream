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
import anystream.presentation.app.AppPresenter
import anystream.presentation.auth.OidcLauncher
import anystream.presentation.policies.PolicyPresenters
import anystream.presentation.settings.pages.SettingFormPresenter
import anystream.presentation.settings.things.StepsPresenter
import anystream.presentation.settings.things.ThingKind
import anystream.presentation.settings.things.ThingsPresenter
import anystream.routing.DeepLinks
import anystream.ui.Pictures
import anystream.ui.music.MusicPlayer
import anystream.ui.util.MobileData
import anystream.ui.video.CastDevices
import anystream.ui.video.PlayerHandle

interface AppGraph {
    val client: AnyStreamClient
    val playerHandle: () -> PlayerHandle
    val musicPlayer: MusicPlayer
    val pictures: Pictures
    val appPresenter: AppPresenter
    val oidcLauncher: OidcLauncher
    val deepLinks: DeepLinks

    /** For the lists and pages of the settings, by what they have. */
    val things: Map<ThingKind, ThingsPresenter>
    val formPresenter: SettingFormPresenter
    val stepsPresenter: StepsPresenter
    val policyPresenters: PolicyPresenters

    /** Null on televisions and desktops. */
    val mobileData: MobileData?

    /** Null where Google Cast doesn't exist. */
    val castDevices: CastDevices?
}
