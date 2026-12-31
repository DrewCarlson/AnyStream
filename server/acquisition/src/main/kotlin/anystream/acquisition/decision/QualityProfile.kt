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
package anystream.acquisition.decision

import anystream.acquisition.release.AudioCodec
import anystream.acquisition.release.HdrKind
import anystream.acquisition.release.Quality
import anystream.acquisition.release.QualityModifier
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Resolution
import anystream.acquisition.release.VideoCodec
import anystream.models.DownloadProtocol
import anystream.models.QualityProfileId
import anystream.models.api.ReleasePolicy
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlin.time.Instant

internal const val DEFAULT_SERVER_LANGUAGE = "eng"

/** What is accepted and preferred. Its parts are stored as JSON, so their names can't change. */
@Serializable
data class QualityProfile(
    val id: QualityProfileId,
    val name: String,
    val isDefault: Boolean = false,
    /** The best one first. Qualities that aren't in any of them are refused. */
    val tiers: List<QualityTier>,
    /** The place in [tiers] from which on a file isn't replaced anymore. Null to never replace files. */
    val targetTier: Int? = null,
    /** The points that a file of the target needs as well. */
    val targetPoints: Int? = null,
    /** Releases with fewer points are refused, null for no limit. */
    val minimumPoints: Int? = null,
    val audioLanguage: AudioLanguage = AudioLanguage.Original,
    /** How long to wait for a better release after the first one was found. One that meets the target doesn't wait. */
    val waitMinutes: Int = 0,
    /** Null for no preference. */
    val preferredProtocol: DownloadProtocol? = null,
    /** How long releases of the other protocol wait for the preferred one. */
    val protocolWaitMinutes: Int = 0,
    val sizes: List<SizeLimit> = emptyList(),
    val preferences: List<Preference> = emptyList(),
    /** Decides instead of all above except the [sizes]. Those are what comes closest, for whoever doesn't know policies. */
    val policy: ReleasePolicy? = null,
    /** Files from before are only replaced by corrections, null when there is no such time. */
    val policySavedAt: Instant? = null,
    /** When somebody asked to have older files compared too. The days to look for better ones start again then. */
    val policyReplacedAt: Instant? = null,
    /** An ISO 639-2/T code, for policies. */
    val serverLanguage: String = DEFAULT_SERVER_LANGUAGE,
) {
    /** The place of the tier with the [quality], the lowest is the best. Null when it isn't accepted. */
    fun tierOf(quality: Quality): Int? = tiers.indexOfFirst { quality in it.qualities }.takeIf { it >= 0 }

    /** What it looks for, null when that isn't stated. */
    internal val bestResolution: Resolution?
        get() {
            // Without a picture in the policy, the tiers have all there are.
            val isStated = policy?.items?.any { item ->
                item.type == PolicyType.PICTURE && item.points > 0 && item.choices.any { !it.isNever }
            } ?: (targetTier != null)
            if (!isStated) return null
            return tiers
                .getOrNull(targetTier ?: 0)
                ?.qualities
                ?.mapNotNull { it.resolution }
                ?.maxByOrNull { it.height }
        }
}

/** Qualities that are equally good. */
@Serializable
data class QualityTier(
    /** Compared exactly: one without a resolution only stands for releases that don't state it. */
    val qualities: Set<Quality>,
)

/** In MB (1,000,000 bytes) for each minute of the runtime. */
@Serializable
data class SizeLimit(
    /** Null for releases that don't state it. */
    val resolution: Resolution? = null,
    val isRemux: Boolean = false,
    val minimum: Double,
    val preferred: Double,
    val maximum: Double? = null,
)

/** Stored as `original`, `any` or an ISO 639-2/T code. */
@Serializable(AudioLanguageSerializer::class)
sealed interface AudioLanguage {
    data object Original : AudioLanguage

    data object Any : AudioLanguage

    data class Chosen(
        val code: String,
    ) : AudioLanguage

    companion object {
        fun parse(text: String): AudioLanguage =
            when (text) {
                "original" -> Original
                "any" -> Any
                else -> Chosen(text)
            }
    }
}

/** What [AudioLanguage.parse] reads. */
fun AudioLanguage.format(): String =
    when (this) {
        AudioLanguage.Original -> "original"
        AudioLanguage.Any -> "any"
        is AudioLanguage.Chosen -> code
    }

internal object AudioLanguageSerializer : KSerializer<AudioLanguage> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("AudioLanguage", PrimitiveKind.STRING)

    override fun serialize(
        encoder: Encoder,
        value: AudioLanguage,
    ) = encoder.encodeString(value.format())

    override fun deserialize(decoder: Decoder): AudioLanguage = AudioLanguage.parse(decoder.decodeString())
}

enum class PreferenceEffect {
    /** Releases without it are refused. */
    REQUIRE,

    /** Adds the points. */
    PREFER,

    /** Adds the points too, which are negative. */
    AVOID,

    /** Releases with it are refused. */
    NEVER,
}

/**
 * Applies when all kinds of [conditions] are met. Of several conditions of one kind, one is enough, unless they are
 * [required][PreferenceCondition.isRequired].
 */
@Serializable
data class Preference(
    /** Null for one that is described by its conditions. */
    val name: String? = null,
    val conditions: List<PreferenceCondition>,
    val effect: PreferenceEffect,
    /** Not used by [PreferenceEffect.REQUIRE] and [PreferenceEffect.NEVER]. */
    val points: Int = 0,
)

@Serializable
sealed interface PreferenceCondition {
    /** Turns it around. */
    val isNegated: Boolean
    val isRequired: Boolean

    @Serializable
    @SerialName("resolution")
    data class OfResolution(
        val resolution: Resolution,
        override val isNegated: Boolean = false,
        override val isRequired: Boolean = false,
    ) : PreferenceCondition

    @Serializable
    @SerialName("source")
    data class OfSource(
        val source: ReleaseSource,
        override val isNegated: Boolean = false,
        override val isRequired: Boolean = false,
    ) : PreferenceCondition

    @Serializable
    @SerialName("modifier")
    data class OfModifier(
        val modifier: QualityModifier,
        override val isNegated: Boolean = false,
        override val isRequired: Boolean = false,
    ) : PreferenceCondition

    @Serializable
    @SerialName("video_codec")
    data class OfVideoCodec(
        val codec: VideoCodec,
        override val isNegated: Boolean = false,
        override val isRequired: Boolean = false,
    ) : PreferenceCondition

    @Serializable
    @SerialName("hdr")
    data class OfHdr(
        /** One of them is enough. Empty for a release that states none. */
        val kinds: Set<HdrKind>,
        /** Only when it has no other kind, like Dolby Vision without HDR10. */
        val isWithoutFallback: Boolean = false,
        override val isNegated: Boolean = false,
        override val isRequired: Boolean = false,
    ) : PreferenceCondition

    @Serializable
    @SerialName("audio")
    data class OfAudio(
        val codec: AudioCodec? = null,
        val channels: String? = null,
        val isAtmos: Boolean? = null,
        override val isNegated: Boolean = false,
        override val isRequired: Boolean = false,
    ) : PreferenceCondition

    /** An ISO 639-2/T code, or null for the original language of the title. */
    @Serializable
    @SerialName("language")
    data class OfLanguage(
        val code: String?,
        override val isNegated: Boolean = false,
        override val isRequired: Boolean = false,
    ) : PreferenceCondition

    /** Ignores upper and lower case, like the next one. */
    @Serializable
    @SerialName("service")
    data class OfService(
        val service: String,
        override val isNegated: Boolean = false,
        override val isRequired: Boolean = false,
    ) : PreferenceCondition

    @Serializable
    @SerialName("group")
    data class OfGroup(
        val group: String,
        override val isNegated: Boolean = false,
        override val isRequired: Boolean = false,
    ) : PreferenceCondition

    /** A regular expression that is looked for in the edition, without regard to upper and lower case. */
    @Serializable
    @SerialName("edition")
    data class OfEdition(
        val pattern: String,
        override val isNegated: Boolean = false,
        override val isRequired: Boolean = false,
    ) : PreferenceCondition

    /** The same for the complete name of the release. */
    @Serializable
    @SerialName("words")
    data class OfWords(
        val pattern: String,
        override val isNegated: Boolean = false,
        override val isRequired: Boolean = false,
    ) : PreferenceCondition

    /** The minimum doesn't belong to it, the maximum does. */
    @Serializable
    @SerialName("size")
    data class OfSize(
        val minimumBytes: Long,
        val maximumBytes: Long,
        override val isNegated: Boolean = false,
        override val isRequired: Boolean = false,
    ) : PreferenceCondition

    @Serializable
    @SerialName("year")
    data class OfYear(
        val from: Int,
        val to: Int,
        override val isNegated: Boolean = false,
        override val isRequired: Boolean = false,
    ) : PreferenceCondition

    /** The site doesn't count what is downloaded. */
    @Serializable
    @SerialName("freeleech")
    data class IsFreeleech(
        override val isNegated: Boolean = false,
        override val isRequired: Boolean = false,
    ) : PreferenceCondition

    /** How many episodes it has, only for shows. */
    @Serializable
    @SerialName("episodes")
    data class OfEpisodes(
        val kind: EpisodeCount,
        override val isNegated: Boolean = false,
        override val isRequired: Boolean = false,
    ) : PreferenceCondition
}

enum class EpisodeCount { ONE, SEVERAL, SEASON }
