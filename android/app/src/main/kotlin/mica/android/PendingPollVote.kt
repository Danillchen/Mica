package mica.android

/** Unsent UI choice, kept separate from the answers already confirmed by the poll. */
internal data class PendingPollVote(val baseline: Set<Long>, val answers: Set<Long>) {
    fun validFor(confirmed: Set<Long>, available: Set<Long>, closed: Boolean): Boolean =
        !closed && baseline == confirmed && answers != confirmed && available.containsAll(answers)
}
