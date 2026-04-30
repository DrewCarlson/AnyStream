package anystream.commands

import anystream.models.LifecycleState
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.serialization.json.Json

class CommandAcceptanceTest : FunSpec({

    val json = Json { encodeDefaults = true }

    test("Accepted round-trips") {
        val original: CommandAcceptance = CommandAcceptance.Accepted(JobId(1))
        val text = json.encodeToString(CommandAcceptance.serializer(), original)
        json.decodeFromString(CommandAcceptance.serializer(), text) shouldBe original
    }

    test("Replaced carries both job ids") {
        val original: CommandAcceptance = CommandAcceptance.Replaced(JobId(2), JobId(1))
        val text = json.encodeToString(CommandAcceptance.serializer(), original)
        val decoded = json.decodeFromString(CommandAcceptance.serializer(), text)
        decoded.shouldBeInstanceOf<CommandAcceptance.Replaced>()
        decoded.jobId shouldBe JobId(2)
        decoded.supersededJobId shouldBe JobId(1)
    }

    test("Coalesced round-trips") {
        val original: CommandAcceptance = CommandAcceptance.Coalesced(JobId(7))
        val text = json.encodeToString(CommandAcceptance.serializer(), original)
        json.decodeFromString(CommandAcceptance.serializer(), text) shouldBe original
    }

    test("Rejected with UnsupportedMediaKind round-trips") {
        val original: CommandAcceptance = CommandAcceptance.Rejected(RejectionReason.UnsupportedMediaKind)
        val text = json.encodeToString(CommandAcceptance.serializer(), original)
        json.decodeFromString(CommandAcceptance.serializer(), text) shouldBe original
    }

    test("Rejected with TargetNotFound round-trips") {
        val original: CommandAcceptance = CommandAcceptance.Rejected(RejectionReason.TargetNotFound)
        val text = json.encodeToString(CommandAcceptance.serializer(), original)
        json.decodeFromString(CommandAcceptance.serializer(), text) shouldBe original
    }

    test("Rejected with ConflictsWithRunningJob round-trips") {
        val original: CommandAcceptance = CommandAcceptance.Rejected(
            RejectionReason.ConflictsWithRunningJob(JobId(11)),
        )
        val text = json.encodeToString(CommandAcceptance.serializer(), original)
        json.decodeFromString(CommandAcceptance.serializer(), text) shouldBe original
    }

    test("Rejected with InvalidTransition round-trips") {
        val original: CommandAcceptance = CommandAcceptance.Rejected(
            RejectionReason.InvalidTransition(LifecycleState.READY),
        )
        val text = json.encodeToString(CommandAcceptance.serializer(), original)
        json.decodeFromString(CommandAcceptance.serializer(), text) shouldBe original
    }
})
