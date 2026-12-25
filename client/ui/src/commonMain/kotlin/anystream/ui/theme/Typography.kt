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
package anystream.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import anystream.ui.generated.resources.Res
import anystream.ui.generated.resources.urbanist_bold
import anystream.ui.generated.resources.urbanist_medium
import anystream.ui.generated.resources.urbanist_regular
import anystream.ui.generated.resources.urbanist_semibold
import org.jetbrains.compose.resources.Font

/**
 * `headlineMedium` is the title of a page and `headlineSmall` the one of a section, `titleMedium` and `titleSmall` name items, and
 * `bodySmall` tells more about them.
 *
 * @param isTelevision everything small is larger there, it is read from across the room.
 */
@Composable
internal fun getTypography(isTelevision: Boolean): Typography {
    val fonts = listOf(
        Font(Res.font.urbanist_regular, FontWeight.Normal, FontStyle.Normal),
        Font(Res.font.urbanist_bold, FontWeight.Bold, FontStyle.Normal),
        Font(Res.font.urbanist_semibold, FontWeight.SemiBold, FontStyle.Normal),
        Font(Res.font.urbanist_medium, FontWeight.Medium, FontStyle.Normal),
    )
    // A new one would compose every text again.
    return remember(fonts, isTelevision) { typography(FontFamily(fonts), isTelevision) }
}

private fun typography(
    urbanist: FontFamily,
    isTelevision: Boolean,
): Typography =
    Typography(
        displayLarge = TextStyle(
            fontFamily = urbanist,
            fontWeight = FontWeight.Bold,
            fontSize = 48.sp,
            lineHeight = 57.6.sp,
        ),
        displayMedium = TextStyle(
            fontFamily = urbanist,
            fontWeight = FontWeight.Bold,
            fontSize = 40.sp,
            lineHeight = 48.sp,
        ),
        displaySmall = TextStyle(
            fontFamily = urbanist,
            fontWeight = FontWeight.Bold,
            fontSize = 32.sp,
            lineHeight = 38.4.sp,
        ),
        headlineLarge = TextStyle(
            fontFamily = urbanist,
            fontWeight = FontWeight.Bold,
            fontSize = 32.sp,
            lineHeight = 38.sp,
        ),
        headlineMedium = TextStyle(
            fontFamily = urbanist,
            fontWeight = FontWeight.Bold,
            fontSize = 28.sp,
            lineHeight = 34.sp,
        ),
        headlineSmall = TextStyle(
            fontFamily = urbanist,
            fontWeight = FontWeight.SemiBold,
            fontSize = if (isTelevision) 22.sp else 20.sp,
            lineHeight = if (isTelevision) 28.sp else 26.sp,
        ),
        titleLarge = TextStyle(
            fontFamily = urbanist,
            fontWeight = FontWeight.SemiBold,
            fontSize = if (isTelevision) 18.sp else 16.sp,
            lineHeight = if (isTelevision) 24.sp else 22.sp,
        ),
        titleMedium = TextStyle(
            fontFamily = urbanist,
            fontWeight = FontWeight.Medium,
            fontSize = if (isTelevision) 17.sp else 15.sp,
            lineHeight = if (isTelevision) 24.sp else 20.sp,
        ),
        titleSmall = TextStyle(
            fontFamily = urbanist,
            fontWeight = FontWeight.Medium,
            fontSize = if (isTelevision) 16.sp else 14.sp,
            lineHeight = if (isTelevision) 20.sp else 18.sp,
        ),
        bodyLarge = TextStyle(
            fontFamily = urbanist,
            fontWeight = FontWeight.Normal,
            fontSize = if (isTelevision) 18.sp else 16.sp,
            lineHeight = if (isTelevision) 24.sp else 22.sp,
        ),
        bodyMedium = TextStyle(
            fontFamily = urbanist,
            fontWeight = FontWeight.Normal,
            fontSize = if (isTelevision) 16.sp else 14.sp,
            lineHeight = if (isTelevision) 22.sp else 20.sp,
        ),
        bodySmall = TextStyle(
            fontFamily = urbanist,
            fontWeight = FontWeight.Normal,
            fontSize = if (isTelevision) 15.sp else 13.sp,
            lineHeight = if (isTelevision) 20.sp else 18.sp,
        ),
        labelLarge = TextStyle(
            fontFamily = urbanist,
            fontWeight = FontWeight.SemiBold,
            fontSize = if (isTelevision) 16.sp else 14.sp,
            lineHeight = if (isTelevision) 22.sp else 20.sp,
        ),
        labelMedium = TextStyle(
            fontFamily = urbanist,
            fontWeight = FontWeight.Medium,
            fontSize = if (isTelevision) 14.sp else 12.sp,
            lineHeight = if (isTelevision) 18.sp else 16.sp,
        ),
        labelSmall = TextStyle(
            fontFamily = urbanist,
            fontWeight = FontWeight.Medium,
            fontSize = if (isTelevision) 14.sp else 12.sp,
            lineHeight = if (isTelevision) 18.sp else 16.sp,
        ),
    )
