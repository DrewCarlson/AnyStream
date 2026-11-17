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
package anystream.ui.video

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.dp
import anystream.client.isAtTop
import anystream.client.toSpans
import anystream.models.SubtitleCue

/** Compared to the height of the picture. */
private const val TEXT_HEIGHT = 0.052f
private const val MARGIN = 0.05f
private val MIN_TEXT_SIZE = 15.dp

/** Draw [cues] over the picture, at least [bottomInset] above the lower end. */
@Composable
internal fun Subtitles(
    cues: List<SubtitleCue>,
    bottomInset: Dp,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        // Most videos fill this, the bars around it are far away from the picture on upright phones.
        val pictureHeight = (maxWidth * 9 / 16).coerceAtMost(maxHeight)
        val margin = (maxHeight - pictureHeight) / 2 + pictureHeight * MARGIN
        val bottomMargin by animateDpAsState(margin.coerceAtLeast(bottomInset))
        val textSize = with(LocalDensity.current) { (pictureHeight * TEXT_HEIGHT).coerceAtLeast(MIN_TEXT_SIZE).toSp() }
        val style = TextStyle(
            color = Color.White,
            fontSize = textSize,
            lineHeight = textSize * 1.25f,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
        val (topCues, bottomCues) = cues.partition(SubtitleCue::isAtTop)
        CueColumn(topCues, style, Modifier.align(Alignment.TopCenter).padding(top = margin))
        CueColumn(bottomCues, style, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomMargin))
    }
}

@Composable
private fun CueColumn(
    cues: List<SubtitleCue>,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(0.9f),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        cues.forEach { cue ->
            val text = remember(cue) { cue.toAnnotatedString() }
            val outline = with(LocalDensity.current) { Stroke(width = style.fontSize.toPx() * 0.16f, join = StrokeJoin.Round) }
            Box {
                Text(text, style = style.copy(color = Color.Black, drawStyle = outline), modifier = Modifier.clearAndSetSemantics {})
                Text(text, style = style)
            }
        }
    }
}

private fun SubtitleCue.toAnnotatedString(): AnnotatedString =
    buildAnnotatedString {
        toSpans().forEach { span ->
            val style = SpanStyle(
                fontWeight = FontWeight.Bold.takeIf { span.isBold },
                fontStyle = FontStyle.Italic.takeIf { span.isItalic },
                textDecoration = TextDecoration.Underline.takeIf { span.isUnderlined },
            )
            withStyle(style) { append(span.text) }
        }
    }
