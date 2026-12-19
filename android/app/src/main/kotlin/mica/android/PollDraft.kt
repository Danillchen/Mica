package mica.android

@ConsistentCopyVisibility
internal data class PollDraft private constructor(
    val question: String,
    val options: List<Option>,
    private val nextId: Int
) {
    constructor() : this("", List(MIN_OPTIONS) { Option(it) }, MIN_OPTIONS)

    data class Option(val id: Int, val text: String = "")
    enum class Issue { Unavailable, MissingQuestion, MissingOption, DuplicateOptions }

    val answers get() = options.map { it.text }
    val hasContent get() = question.isNotBlank() || options.any { it.text.isNotBlank() }
    val hasEdits get() = options.size != MIN_OPTIONS || question.isNotEmpty() || options.any { it.text.isNotEmpty() }
    val canAdd get() = options.size < MAX_OPTIONS
    val canRemove get() = options.size > MIN_OPTIONS

    val duplicateIds: Set<Int>
        get() = options.filter { it.text.isNotBlank() }
            .groupBy { it.text.trim().lowercase() }.values
            .filter { it.size > 1 }.flatten().mapTo(mutableSetOf()) { it.id }

    fun withQuestion(text: String): PollDraft =
        if (text.length <= QUESTION_LIMIT) copy(question = text) else this

    fun withOptionText(id: Int, text: String): PollDraft = if (text.length <= OPTION_LIMIT) {
        copy(options = options.map { if (it.id == id) it.copy(text = text) else it })
    } else this

    fun addOption(): PollDraft =
        if (canAdd) copy(options = options + Option(nextId), nextId = nextId + 1) else this

    fun removeOption(id: Int): PollDraft =
        if (canRemove) copy(options = options.filterNot { it.id == id }) else this

    fun issue(canPublish: Boolean): Issue? = when {
        !canPublish -> Issue.Unavailable
        question.isBlank() -> Issue.MissingQuestion
        options.any { it.text.isBlank() } -> Issue.MissingOption
        duplicateIds.isNotEmpty() -> Issue.DuplicateOptions
        else -> null
    }

    // Only the editable text and order need to survive configuration changes.
    fun save(): List<String> = listOf(question) + answers
    fun saveForChat(chatId: String): List<String> = listOf(chatId) + save()

    companion object {
        const val QUESTION_LIMIT = 255
        const val OPTION_LIMIT = 100
        const val MIN_OPTIONS = 2
        const val MAX_OPTIONS = 10

        fun restoreForChat(chatId: String, saved: List<String>): PollDraft? =
            saved.takeIf { it.firstOrNull() == chatId }?.let { restore(it.drop(1)) }

        fun restore(saved: List<String>): PollDraft {
            val question = saved.firstOrNull().orEmpty().take(QUESTION_LIMIT)
            val answers = saved.drop(1).take(MAX_OPTIONS)
            val count = answers.size.coerceAtLeast(MIN_OPTIONS)
            return PollDraft(question, List(count) { index ->
                Option(index, answers.getOrNull(index).orEmpty().take(OPTION_LIMIT))
            }, count)
        }
    }
}

/** View-model receipt state, distinct from keeping the editor's draft. */
internal enum class PollSubmission {
    Editing, Refused, Sending, Rejected, Unconfirmed, Accepted;

    enum class Result { Rejected, Unconfirmed, Accepted }

    val canSubmit: Boolean get() = this == Editing || this == Refused || this == Rejected
    val locksDraft: Boolean get() = this == Sending || this == Unconfirmed || this == Accepted
    val closesEditor: Boolean get() = this == Accepted

    fun start(available: Boolean): PollSubmission =
        if (!canSubmit) this else if (available) Sending else Refused

    fun complete(result: Result): PollSubmission = if (this != Sending) this else when (result) {
        Result.Rejected -> Rejected
        Result.Unconfirmed -> Unconfirmed
        Result.Accepted -> Accepted
    }

    fun historyChecked(confirmed: Boolean): PollSubmission =
        if (this != Unconfirmed) this else if (confirmed) Accepted else Editing
}
