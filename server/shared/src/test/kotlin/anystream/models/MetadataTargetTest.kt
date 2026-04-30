package anystream.models

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.serialization.json.Json

class MetadataTargetTest : FunSpec({

    val json = Json { encodeDefaults = true }

    test("Show round-trips") {
        val original: MetadataTarget = MetadataTarget.Show(MetadataId("md_show"))
        val text = json.encodeToString(MetadataTarget.serializer(), original)
        json.decodeFromString(MetadataTarget.serializer(), text) shouldBe original
    }

    test("Season round-trips") {
        val original: MetadataTarget = MetadataTarget.Season(MetadataId("md_season"))
        val text = json.encodeToString(MetadataTarget.serializer(), original)
        val decoded = json.decodeFromString(MetadataTarget.serializer(), text)
        decoded.shouldBeInstanceOf<MetadataTarget.Season>()
        decoded.id shouldBe MetadataId("md_season")
    }

    test("Episode round-trips") {
        val original: MetadataTarget = MetadataTarget.Episode(MetadataId("md_ep"))
        val text = json.encodeToString(MetadataTarget.serializer(), original)
        json.decodeFromString(MetadataTarget.serializer(), text) shouldBe original
    }

    test("Movie round-trips") {
        val original: MetadataTarget = MetadataTarget.Movie(MetadataId("md_movie"))
        val text = json.encodeToString(MetadataTarget.serializer(), original)
        json.decodeFromString(MetadataTarget.serializer(), text) shouldBe original
    }

    test("variants are not interchangeable") {
        val show: MetadataTarget = MetadataTarget.Show(MetadataId("md_x"))
        val movie: MetadataTarget = MetadataTarget.Movie(MetadataId("md_x"))
        (show == movie) shouldBe false
    }
})
