package mica.android

import org.junit.Assert.*
import org.junit.Test

class ReactionActionScopeTest {
    private val session = ReactionActionScope("7", sessionEpoch = 5, resetGeneration = 2)

    @Test fun queuedReactionAllowsSameSessionButNotReplacementOrTombstone() {
        assertTrue(session.allows(session.copy(), knownRemoved = false))
        assertFalse(session.allows(session, knownRemoved = true))
        assertFalse(session.allows(session.copy(accountId = "8"), knownRemoved = false))
        assertFalse(session.allows(session.copy(sessionEpoch = 6), knownRemoved = false))
        assertFalse(session.allows(session.copy(resetGeneration = 3), knownRemoved = false))
        assertFalse(session.allows(null, knownRemoved = false))
    }

    @Test fun finishingOldReactionDoesNotClearOrBlockSameMessageInNewSession() {
        val old = ReactionActionKey(session, "10", "20")
        val new = old.copy(scope = session.copy(sessionEpoch = 6))
        val afterReset = old.copy(scope = session.copy(resetGeneration = 3))
        assertNotEquals(old.operationKey, new.operationKey)
        assertNotEquals(old.operationKey, afterReset.operationKey)
        assertNotEquals(old.operationKey, old.copy(scope = session.copy(accountId = "8")).operationKey)
        assertEquals(old.operationKey, old.copy().operationKey)
        assertEquals(setOf(new, afterReset), setOf(old, new, afterReset) - old)
    }

    @Test fun pendingIndicatorRequiresExactScopeAndChat() {
        val current = ReactionActionKey(session, "10", "20")
        val pending = setOf(
            current, current.copy(chatId = "11", messageId = "21"),
            current.copy(scope = session.copy(accountId = "8"), messageId = "22"),
            current.copy(scope = session.copy(sessionEpoch = 6), messageId = "23"),
            current.copy(scope = session.copy(resetGeneration = 3), messageId = "24")
        )
        assertEquals(setOf("20"), pending.pendingReactionIds(session, "10"))
        assertEquals(setOf("21"), pending.pendingReactionIds(session, "11"))
        assertTrue(pending.pendingReactionIds(null, "10").isEmpty())
    }
}
