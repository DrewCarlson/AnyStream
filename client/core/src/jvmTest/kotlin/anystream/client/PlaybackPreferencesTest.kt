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
package anystream.client

import anystream.client.api.InMemoryDataStore
import anystream.models.PlaybackLimits
import anystream.models.VideoQuality
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class PlaybackPreferencesTest :
    FunSpec({
        val store = InMemoryDataStore()
        val preferences = PlaybackPreferences(store)

        test("the quality is kept until the original is chosen") {
            preferences.maxQuality shouldBe null

            val quality = VideoQuality(720, 4_000_000)
            preferences.maxQuality = quality
            PlaybackPreferences(store).maxQuality shouldBe quality

            preferences.maxQuality = null
            preferences.maxQuality shouldBe null
            store.read("MAX_QUALITY") shouldBe null
        }

        test("the best quality that is allowed is no wish for less") {
            val options = listOf(VideoQuality(1080, 6_000_000), VideoQuality(720, 3_000_000))
            val limits = PlaybackLimits(maxBitrate = 6_000_000, isRemote = true)
            preferences.chooseQuality(options[1], options, limits)
            preferences.maxQuality shouldBe options[1]
            preferences.chooseQuality(options[0], options, limits)
            preferences.maxQuality shouldBe null

            listOf(null, PlaybackLimits(allowsEncoding = false)).forEach {
                preferences.chooseQuality(options[0], options, it)
                preferences.maxQuality shouldBe options[0]
            }
            preferences.chooseQuality(null, options, limits = null)
            preferences.maxQuality shouldBe null
        }

        test("automatic quality is off by default and keeps the maximum") {
            val quality = VideoQuality(720, 4_000_000)
            preferences.maxQuality = quality
            preferences.isQualityAutomatic shouldBe false
            preferences.isQualityAutomatic = true
            PlaybackPreferences(store).run { isQualityAutomatic to maxQuality } shouldBe (true to quality)
            preferences.isQualityAutomatic = false
            preferences.isQualityAutomatic shouldBe false
        }

        test("night mode is kept until it is turned off") {
            preferences.isNightModeOn shouldBe false
            preferences.isNightModeOn = true
            PlaybackPreferences(store).isNightModeOn shouldBe true
            preferences.isNightModeOn = false
            preferences.isNightModeOn shouldBe false
        }

        test("theme music is off until it is turned on") {
            preferences.playsThemeMusic shouldBe false
            preferences.playsThemeMusic = true
            PlaybackPreferences(store).playsThemeMusic shouldBe true
        }

        test("leaving the app does what was chosen, if the device can") {
            preferences.leaveAction shouldBe LeaveAction.PICTURE_IN_PICTURE
            preferences.leaveAction = LeaveAction.SOUND
            PlaybackPreferences(store).leaveAction shouldBe LeaveAction.SOUND
            preferences.findLeaveAction(LeaveAction.entries) shouldBe LeaveAction.SOUND
            preferences.findLeaveAction(emptyList()) shouldBe LeaveAction.PAUSE

            store.write("LEAVE_ACTION", "RADIO")
            preferences.leaveAction shouldBe LeaveAction.PICTURE_IN_PICTURE
        }

        test("an unreadable value means the original quality") {
            listOf("", "720p", "{\"height\":", "null", "[]", "{\"height\":720}").forEach { value ->
                store.write("MAX_QUALITY", value)
                preferences.maxQuality shouldBe null
            }
        }

        test("a button is shown for intros until something else is chosen") {
            preferences.skipMode shouldBe SkipMode.BUTTON
            SkipMode.entries.forEach { mode ->
                preferences.skipMode = mode
                PlaybackPreferences(store).skipMode shouldBe mode
            }
            store.write("SKIP_MODE", "SOMETHING_NEW")
            preferences.skipMode shouldBe SkipMode.BUTTON
        }

        test("the display only switches without interruption until something else is chosen") {
            preferences.refreshRateMode shouldBe RefreshRateMode.SEAMLESS
            preferences.refreshRateMode = RefreshRateMode.ALWAYS
            PlaybackPreferences(store).refreshRateMode shouldBe RefreshRateMode.ALWAYS
        }
    })
