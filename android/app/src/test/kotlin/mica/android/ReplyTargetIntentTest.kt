package mica.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ReplyTargetIntentTest {
    private val quote = ReplyTargetIntent("chat-a", "21")

    @Test fun onlyAConfirmedRemovalOfTheExactChatAndMessageClearsReply() {
        assertNull(quote.retainAfterRemoval(ReplyTargetIntent("chat-a", "21")))
        assertSame(quote, quote.retainAfterRemoval(ReplyTargetIntent("chat-b", "21")))
        assertSame(quote, quote.retainAfterRemoval(ReplyTargetIntent("chat-a", "22")))
    }

    @Test fun temporaryAbsenceAndUnrelatedRemovalsDoNotInvalidateTheReply() {
        val observedRemovals = setOf(ReplyTargetIntent("chat-a", "22"), ReplyTargetIntent("chat-b", "21"))
        assertEquals(ReplyDispatchDecision.Reply,
            replyDispatchDecision(quote, "chat-a", "21") { it in observedRemovals })
        // A refresh may have no row for the target; only a positive tombstone observation rejects it.
        assertEquals(ReplyDispatchDecision.Reply, replyDispatchDecision(quote, "chat-a", "21") { false })
    }

    @Test fun bufferedRemovalRefusesCapturedReplyEvenIfTheUiHasAlreadyClearedIt() {
        val bufferedRemoval = ReplyTargetIntent("chat-a", "21")
        for (activeReplyId in listOf("21", null)) {
            assertEquals(ReplyDispatchDecision.TargetRemoved,
                replyDispatchDecision(quote, "chat-a", activeReplyId) { it == bufferedRemoval })
        }
    }

    @Test fun changingChatOrReplyModeCannotTurnACapturedReplyIntoAnUnquotedSend() {
        assertEquals(ReplyDispatchDecision.ScopeChanged, replyDispatchDecision(quote, "chat-b", "21") {
            error("a different chat's removal state cannot affect the captured intent")
        })
        assertEquals(ReplyDispatchDecision.ScopeChanged, replyDispatchDecision(quote, null, null) { false })
        assertEquals(ReplyDispatchDecision.ScopeChanged, replyDispatchDecision(quote, "chat-a", null) { false })
        assertEquals(ReplyDispatchDecision.ScopeChanged, replyDispatchDecision(quote, "chat-a", "22") { false })
    }

    @Test fun onlyAnOriginallyUnquotedSendCanUseTheUnquotedPath() {
        assertEquals(ReplyDispatchDecision.Unquoted, replyDispatchDecision(null, "chat-a", null) {
            error("there is no reply target to validate")
        })
    }
}
