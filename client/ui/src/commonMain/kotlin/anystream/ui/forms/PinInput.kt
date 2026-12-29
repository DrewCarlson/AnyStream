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
package anystream.ui.forms

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import anystream.ui.theme.Space
import anystream.ui.util.isOk

internal const val PIN_MIN = 4
internal const val PIN_MAX = 8

private const val DELETE = "delete"
private val PAD = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("", "0", DELETE))

private val NUMBER_PAD_KEYS = listOf(
    Key.NumPad0,
    Key.NumPad1,
    Key.NumPad2,
    Key.NumPad3,
    Key.NumPad4,
    Key.NumPad5,
    Key.NumPad6,
    Key.NumPad7,
    Key.NumPad8,
    Key.NumPad9,
)

/** Some remote controls have keys for digits. */
private val DIGIT_KEYS = listOf(
    Key.Zero,
    Key.One,
    Key.Two,
    Key.Three,
    Key.Four,
    Key.Five,
    Key.Six,
    Key.Seven,
    Key.Eight,
    Key.Nine,
)

/**
 * Enters a PIN with a remote control, whose keyboard would show it.
 *
 * @param onDone is called by OK after digits were typed with keys.
 */
@Composable
internal fun PinPad(
    pin: String,
    onChange: (String) -> Unit,
    name: String,
    maxLength: Int,
    modifier: Modifier = Modifier,
    onDone: (() -> Unit)? = null,
) {
    // OK then doesn't mean the digit that has the focus.
    var usesKeys by remember { mutableStateOf(false) }
    // The model answers later than somebody can press the next digit.
    var entered by remember { mutableStateOf(pin) }
    val currentOnChange by rememberUpdatedState(onChange)

    fun change(next: String) {
        if (next.length > maxLength) return
        entered = next
        currentOnChange(next)
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .onPreviewKeyEvent { event ->
                val digit = maxOf(DIGIT_KEYS.indexOf(event.key), NUMBER_PAD_KEYS.indexOf(event.key))
                when {
                    onDone != null && usesKeys && event.key.isOk -> {
                        if (event.type == KeyEventType.KeyDown) onDone()
                        true
                    }

                    digit < 0 -> {
                        if (event.type == KeyEventType.KeyDown) usesKeys = false
                        false
                    }

                    event.type == KeyEventType.KeyDown -> {
                        usesKeys = true
                        change(entered + digit)
                        true
                    }

                    else -> {
                        true
                    }
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Row(
            modifier = Modifier
                .padding(vertical = Space.s)
                .clearAndSetSemantics {
                    contentDescription = "$name, ${entered.length} digits"
                    liveRegion = LiveRegionMode.Polite
                },
            horizontalArrangement = Arrangement.spacedBy(Space.s),
        ) {
            repeat(maxOf(PIN_MIN, entered.length)) { place ->
                val dot = Modifier.size(14.dp).clip(CircleShape)
                Box(if (place < entered.length) dot.background(Color.White) else dot.border(2.dp, FieldBorder, CircleShape))
            }
        }
        PAD.forEach { keys ->
            Row(Modifier.widthIn(max = 280.dp), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                keys.forEach { key ->
                    if (key.isEmpty()) {
                        Box(Modifier.weight(1f))
                    } else {
                        PadButton(key, modifier = Modifier.weight(1f), onClick = {
                            change(if (key == DELETE) entered.dropLast(1) else entered + key)
                        })
                    }
                }
            }
        }
    }
}

@Composable
private fun PadButton(
    key: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) = PressSurface(
    pressModifier = Modifier
        .clickable(role = Role.Button, onClick = onClick)
        .semantics { if (key == DELETE) contentDescription = "Delete the last digit" },
    modifier = modifier.takesFormFocus(),
    shape = FieldCorners,
    color = OptionColor,
    contentAlignment = Alignment.Center,
) {
    Box(Modifier.size(56.dp, 46.dp), contentAlignment = Alignment.Center) {
        if (key == DELETE) {
            Icon(Icons.AutoMirrored.Rounded.Backspace, contentDescription = null, modifier = Modifier.size(22.dp))
        } else {
            Text(key, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        }
    }
}
