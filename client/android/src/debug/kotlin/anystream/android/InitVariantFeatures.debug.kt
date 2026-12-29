/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
@file:Suppress("ktlint:standard:filename")

package anystream.android

import android.util.Log
import com.github.anrwatchdog.ANRWatchDog

class InitVariantFeaturesImpl : InitVariantFeatures {
    override fun init() {
        // Slow devices like televisions can need longer than that to start a debug build.
        ANRWatchDog().setANRListener { Log.w("AnyStream", "The app doesn't respond", it) }.start()
    }
}
