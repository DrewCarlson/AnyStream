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
package anystream.client.util

import anystream.commands.CommandAcceptance
import anystream.commands.JobId
import anystream.commands.RejectionReason
import anystream.models.LifecycleState
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain

class CommandFeedbackTest :
    FunSpec({
        val accepted = CommandAcceptance.Accepted(JobId(316))
        val existing = CommandAcceptance.Coalesced(JobId(316))

        test("accepted work is queued, not completed") {
            val feedback = commandFeedback(CommandAction.Scan, listOf(accepted))
            feedback.title shouldBe "Scan queued"
            feedback.level shouldBe FeedbackLevel.Success
            feedback.toString() shouldNotContain "316"
        }
        test("duplicate requests identify work already queued or running") {
            val feedback = commandFeedback(CommandAction.Scan, listOf(existing, existing))
            feedback.title shouldBe "Scan already queued or running"
            feedback.level shouldBe FeedbackLevel.Info
        }
        test("mixed batch outcomes cannot report full success") {
            val feedback = commandFeedback(CommandAction.Scan, listOf(accepted, CommandAcceptance.Rejected(RejectionReason.TargetNotFound)))
            feedback.title shouldBe "Scan partially queued"
            feedback.level shouldBe FeedbackLevel.Warning
            feedback.detail shouldBe RejectionReason.TargetNotFound.message()
        }
        test("a lost response does not claim the server failed to queue the work") {
            val feedback = commandFeedback(CommandAction.Scan, emptyList(), failedRequests = 1)
            feedback.level shouldBe FeedbackLevel.Error
            feedback.title shouldBe "Scan may not have started"
            feedback.detail shouldBe "Couldn't confirm the request. Check the status before trying again."
        }
        test("rejection messages explain the cause without internal identifiers or enum names") {
            val reasons = listOf(
                RejectionReason.TargetNotFound,
                RejectionReason.UnsupportedMediaKind,
                RejectionReason.ConflictsWithRunningJob(JobId(316)),
                RejectionReason.InvalidTransition(LifecycleState.SCANNED),
            )
            reasons.forEach { reason ->
                val feedback = commandFeedback(CommandAction.Match, listOf(CommandAcceptance.Rejected(reason)))
                feedback.level shouldBe FeedbackLevel.Error
                feedback.detail shouldBe reason.message()
                feedback.toString() shouldNotContain "316"
                feedback.toString() shouldNotContain "SCANNED"
            }
        }
        test("replacement explains the request change without job IDs") {
            val feedback = commandFeedback(CommandAction.RefreshImages, listOf(CommandAcceptance.Replaced(JobId(317), JobId(316))))
            feedback.title shouldBe "Artwork refresh queued"
            feedback.detail shouldBe "The previous request was replaced."
            feedback.toString() shouldNotContain "316"
        }
        test("empty scans don't claim to have queued work") {
            val feedback = commandFeedback(CommandAction.Scan, emptyList())
            feedback.title shouldBe "Nothing to scan"
            feedback.level shouldBe FeedbackLevel.Info
        }

        test("preview requests report how many files started") {
            previewFeedback(0, 0).level shouldBe FeedbackLevel.Info
            previewFeedback(2, 2).level shouldBe FeedbackLevel.Success
            previewFeedback(3, 1).let {
                it.level shouldBe FeedbackLevel.Warning
                it.detail shouldBe "2 of 3 files couldn't start."
            }
            previewFeedback(1, 0).level shouldBe FeedbackLevel.Error
        }
    })
