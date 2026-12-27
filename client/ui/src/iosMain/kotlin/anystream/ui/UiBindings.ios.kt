/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.ui

import anystream.client.AnyStreamClient
import anystream.client.downloads.Downloads
import anystream.presentation.settings.pages.SettingsPlatform
import anystream.ui.downloads.StoredDownloadFiles
import anystream.ui.downloads.UrlSessionTransfers
import anystream.ui.downloads.downloadDirectory
import anystream.ui.music.MusicPlayer
import anystream.ui.util.IosMobileData
import anystream.ui.util.MobileData
import anystream.ui.util.findSupportedLeaveActions
import anystream.ui.video.AvPlayerHandle
import anystream.ui.video.CastDevices
import anystream.ui.video.PlayerHandle
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn

@ContributesTo(AppScope::class)
@BindingContainer
object UiBindings {
    @Provides
    fun providePlayerHandle(
        client: AnyStreamClient,
        downloads: Downloads?,
        mobileData: MobileData?,
    ): PlayerHandle {
        return AvPlayerHandle(
            client = client,
            downloads = downloads,
            mobileData = mobileData,
        )
    }

    @SingleIn(AppScope::class)
    @Provides
    fun provideMobileData(): MobileData? = IosMobileData()

    @SingleIn(AppScope::class)
    @Provides
    fun provideSettingsPlatform(): SettingsPlatform = SettingsPlatform(hasMobileData = true, leaveActions = findSupportedLeaveActions())

    @Provides
    fun provideCastDevices(): CastDevices? = null

    @SingleIn(AppScope::class)
    @Provides
    fun provideMusicPlayer(
        client: AnyStreamClient,
        downloads: Downloads?,
        mobileData: MobileData?,
    ): MusicPlayer =
        MusicPlayer(client, downloads = downloads) { isBook ->
            AvPlayerHandle(client, downloads, isMusic = true, isBook = isBook, mobileData = mobileData)
        }

    @SingleIn(AppScope::class)
    @Provides
    fun provideTransfers(
        client: AnyStreamClient,
        mobileData: MobileData?,
    ): UrlSessionTransfers = UrlSessionTransfers(client, "$downloadDirectory/media", mobileData)

    @SingleIn(AppScope::class)
    @Provides
    fun provideDownloads(
        client: AnyStreamClient,
        transfers: UrlSessionTransfers,
    ): Downloads? = Downloads(client, StoredDownloadFiles("$downloadDirectory/users"), transfers)
}
