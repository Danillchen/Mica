package mica.android

internal data class PollVoteIdentity(val chatId: String, val messageId: String, val pollId: Long)

/** Unsent UI choice, kept separate from the answers already confirmed by the poll. */
internal data class PendingPollVote(val baseline: Set<Long>, val answers: Set<Long>) {
    fun validFor(confirmed: Set<Long>, available: Set<Long>, closed: Boolean): Boolean =
        !closed && baseline == confirmed && answers.isNotEmpty() &&
            answers != confirmed && available.containsAll(answers)

    fun invalidatedBy(confirmed: Set<Long>, available: Set<Long>, closed: Boolean): Boolean =
        closed || (available.isNotEmpty() && !validFor(confirmed, available, closed))

    fun saveFor(identity: PollVoteIdentity): List<String> {
        val answer = answers.singleOrNull() ?: return emptyList()
        return listOf(identity.chatId, identity.messageId, identity.pollId.toString(), answer.toString()) +
            baseline.sorted().map(Long::toString)
    }

    companion object {
        fun restoreFor(identity: PollVoteIdentity, saved: List<String>): PendingPollVote? {
            if (saved.size < 4 || saved[0] != identity.chatId ||
                saved[1] != identity.messageId || saved[2] != identity.pollId.toString()
            ) return null
            val answer = saved[3].toLongOrNull() ?: return null
            val baseline = saved.drop(4).map { it.toLongOrNull() ?: return null }.toSet()
            return choosePollAnswer(baseline, answer)
        }
    }
}

/** Radio choices are idempotent. Pressing a confirmed answer cancels a pending change. */
internal fun choosePollAnswer(confirmed: Set<Long>, answerId: Long): PendingPollVote? =
    if (answerId in confirmed) null else PendingPollVote(confirmed, setOf(answerId))
