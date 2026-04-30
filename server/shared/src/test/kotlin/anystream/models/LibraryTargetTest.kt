package anystream.models

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json

class LibraryTargetTest : FunSpec({
    val json = Json

    test("Library variant round-trips through JSON") {
        val target: LibraryTarget = LibraryTarget.Library(LibraryId("lib-1"), null)
        val encoded = json.encodeToString(LibraryTarget.serializer(), target)
        json.decodeFromString(LibraryTarget.serializer(), encoded) shouldBe target
    }

    test("Directory variant round-trips through JSON") {
        val target: LibraryTarget = LibraryTarget.Directory(DirectoryId("dir-1"))
        val encoded = json.encodeToString(LibraryTarget.serializer(), target)
        json.decodeFromString(LibraryTarget.serializer(), encoded) shouldBe target
    }

    test("MediaLink variant round-trips through JSON") {
        val target: LibraryTarget = LibraryTarget.MediaLink(MediaLinkId("ml-1"))
        val encoded = json.encodeToString(LibraryTarget.serializer(), target)
        json.decodeFromString(LibraryTarget.serializer(), encoded) shouldBe target
    }
})
