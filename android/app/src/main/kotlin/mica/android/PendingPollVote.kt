package mica.android

/** Unsent UI choice, kept separate from the answers already confirmed by the poll. */
internal data class PendingPollVote(val baseline: Set<Long>, val answers: Set<Long>) {
    fun validFor(confirmed: Set<Long>, available: Set<Long>, closed: Boolean): Boolean =
        !closed && baseline == confirmed && answers.isNotEmpty() &&
            answers != confirmed && available.containsAll(answers)
}

/** Radio choices are idempotent. Pressing a confirmed answer cancels a pending change. */
internal fun choosePollAnswer(confirmed: Set<Long>, answerId: Long): PendingPollVote? =
    if (answerId in confirmed) null else PendingPollVote(confirmed, setOf(answerId))
