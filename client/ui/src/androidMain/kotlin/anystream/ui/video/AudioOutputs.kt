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
package anystream.ui.video

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.Spatializer
import android.os.Build
import androidx.annotation.RequiresApi

private const val SURROUND_CHANNELS = 6

private val PCM_ENCODINGS = buildSet {
    add(AudioFormat.ENCODING_PCM_8BIT)
    add(AudioFormat.ENCODING_PCM_16BIT)
    add(AudioFormat.ENCODING_PCM_FLOAT)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        add(AudioFormat.ENCODING_PCM_24BIT_PACKED)
        add(AudioFormat.ENCODING_PCM_32BIT)
    }
}

/** Others play stereo, whatever they accept. */
private val SURROUND_OUTPUTS = buildSet {
    add(AudioDeviceInfo.TYPE_HDMI)
    add(AudioDeviceInfo.TYPE_HDMI_ARC)
    add(AudioDeviceInfo.TYPE_USB_DEVICE)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(AudioDeviceInfo.TYPE_HDMI_EARC)
}

/** They are used instead of all others while they are connected. */
private val HEADPHONES = buildSet {
    add(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
    add(AudioDeviceInfo.TYPE_WIRED_HEADSET)
    add(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) add(AudioDeviceInfo.TYPE_USB_HEADSET)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(AudioDeviceInfo.TYPE_BLE_HEADSET)
}

/** How many channels of a film can be heard right now, null when the device doesn't tell. */
internal fun findOutputChannels(context: Context): Int? {
    val manager = context.getSystemService(AudioManager::class.java)
    val attributes = AudioAttributes
        .Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
        .build()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S_V2 && manager.spatializer.playsSurround(attributes)) {
        return SURROUND_CHANNELS
    }
    val outputs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        manager.getAudioDevicesForAttributes(attributes)
    } else {
        manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
    }
    return findOutputChannels(outputs.map { AudioOutput(it.type, it.findFormats(attributes)) })
}

internal class AudioOutput(
    val type: Int,
    val formats: List<OutputFormat>,
)

/** @param channels all possible counts, empty when they are not known. */
internal data class OutputFormat(
    val encoding: Int,
    val channels: List<Int>,
)

/** Transcoded audio is decoded on the device, so the channels of formats that a receiver decodes don't count. */
internal fun findOutputChannels(outputs: List<AudioOutput>): Int? {
    if (outputs.any { it.type in HEADPHONES }) return null
    return outputs
        .filter { it.type in SURROUND_OUTPUTS }
        .flatMap { it.formats }
        .filter { it.encoding in PCM_ENCODINGS }
        .flatMap { it.channels }
        .maxOrNull()
}

private fun AudioDeviceInfo.findFormats(attributes: AudioAttributes): List<OutputFormat> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        audioProfiles.map { profile ->
            OutputFormat(profile.format, (profile.channelMasks + profile.channelIndexMasks).map { it.countOneBits() })
        }
    } else {
        findFormats(encodings.toList(), channelCounts.toList(), canPlaySurround = canPlaySurroundPcm(attributes))
    }

/** Older versions only tell the [channels] of all [encodings] together. */
internal fun findFormats(
    encodings: List<Int>,
    channels: List<Int>,
    canPlaySurround: Boolean,
): List<OutputFormat> {
    val pcmChannels = when {
        encodings.all { it in PCM_ENCODINGS } -> channels
        canPlaySurround -> listOf(SURROUND_CHANNELS)
        else -> listOf(2)
    }
    return listOf(OutputFormat(AudioFormat.ENCODING_PCM_16BIT, pcmChannels))
}

@Suppress("DEPRECATION")
private fun canPlaySurroundPcm(attributes: AudioAttributes): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && AudioTrack.isDirectPlaybackSupported(surroundPcm(), attributes)

private fun surroundPcm(): AudioFormat =
    AudioFormat
        .Builder()
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .setChannelMask(AudioFormat.CHANNEL_OUT_5POINT1)
        .setSampleRate(48_000)
        .build()

/** Android makes surround sound audible with headphones or the speakers of the device. */
@RequiresApi(Build.VERSION_CODES.S_V2)
private fun Spatializer.playsSurround(attributes: AudioAttributes): Boolean =
    immersiveAudioLevel != Spatializer.SPATIALIZER_IMMERSIVE_LEVEL_NONE &&
        isAvailable &&
        isEnabled &&
        canBeSpatialized(attributes, surroundPcm())
