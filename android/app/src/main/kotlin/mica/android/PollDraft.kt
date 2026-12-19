package mica.android

import java.util.concurrent.CancellationException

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

    companion object {
        const val QUESTION_LIMIT = 255
        const val OPTION_LIMIT = 100
        const val MIN_OPTIONS = 2
        const val MAX_OPTIONS = 10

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

/** Prevents repeat handoffs from a double tap before the editor closes. */
internal class PollSubmission {
    enum class Result { Unavailable, Started, Failed }
    private var started = false

    fun start(draft: PollDraft, canPublish: Boolean, handoff: (PollDraft) -> Unit): Result {
        if (started || draft.issue(canPublish) != null) return Result.Unavailable
        started = true
        return try {
            handoff(draft)
            Result.Started
        } catch (error: CancellationException) {
            started = false
            throw error
        } catch (_: Exception) {
            started = false
            Result.Failed
        }
    }
}
