package mica.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import mica.network.*
import kotlinx.coroutines.launch

private val PollAccent = Color(0xFF9AC7FA)
@Composable
internal fun PollEditor(
    draft: PollDraft,
    currentDraft: () -> PollDraft?,
    onDraftChange: ((PollDraft) -> PollDraft) -> PollDraft?,
    canPublish: Boolean,
    submission: PollSubmission,
    send: (PollDraft, mica.protocol.Value.Object) -> Unit,
    reviewHistory: () -> Unit,
    close: () -> Unit
) {
    var discard by rememberSaveable { mutableStateOf(false) }
    var focusOption by remember { mutableStateOf<Int?>(null) }
    var preparationFailed by remember(draft) { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val discardScroll = rememberScrollState()
    val issue = draft.issue(canPublish)
    val editable = !submission.locksDraft

    fun requestClose() {
        when {
            submission == PollSubmission.Unconfirmed -> reviewHistory()
            !editable -> Unit
            currentDraft()?.hasEdits != false -> discard = true
            else -> close()
        }
    }

    Dialog(
        onDismissRequest = { if (discard) discard = false else requestClose() },
        properties = DialogProperties(
            dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false
        )
    ) {
        val keyboard = LocalSoftwareKeyboardController.current
        BoxWithConstraints(
            Modifier.fillMaxSize().safeDrawingPadding().imePadding(),
            contentAlignment = Alignment.BottomCenter
        ) {
            // A fixed header and footer can leave no space for fields in landscape with the IME open.
            val compact = maxHeight < 360.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
            val shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth().clip(shape).background(Palette.panel)
                    .border(Metrics.hairline, Palette.line, shape)
                    .semantics { paneTitle = if (discard) "Удалить черновик?" else "Новый опрос" }
                    .then(if (compact) Modifier.verticalScroll(if (discard) discardScroll else scroll) else Modifier)
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (!discard) Box(
                        Modifier.size(36.dp).background(PollAccent.copy(alpha = .14f), Metrics.shape),
                        contentAlignment = Alignment.Center
                    ) { LineIcon(Symbol.Poll, 19.dp, PollAccent) }
                    BasicText(
                        if (discard) "Удалить черновик?" else "Новый опрос",
                        Modifier.weight(1f).semantics { heading() },
                        Type.body.copy(fontSize = 19.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
                    )
                    IconControl(
                        Symbol.Close,
                        when {
                            discard -> "Вернуться к редактированию"
                            submission == PollSubmission.Unconfirmed -> "К истории чата"
                            else -> "Закрыть опрос"
                        },
                        Modifier.size(48.dp),
                        enabled = editable || submission == PollSubmission.Unconfirmed
                    ) {
                        if (discard) discard = false else {
                            keyboard?.hide()
                            requestClose()
                        }
                    }
                }
                DividerLine()
                if (discard) {
                    val content = if (compact) Modifier else Modifier.weight(1f, fill = false).verticalScroll(discardScroll)
                    Column(
                        content.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BasicText("Если удалить черновик, вопрос и варианты ответа не сохранятся.", style = Type.secondary)
                        MenuRow("Продолжить редактирование", { discard = false })
                        MenuRow("Сохранить черновик и закрыть", reviewHistory)
                        MenuRow("Удалить черновик", close, destructive = true, icon = Symbol.Delete)
                    }
                } else {
                    val duplicates = remember(draft) { draft.duplicateIds }
                    val content = if (compact) Modifier else Modifier.weight(1f, fill = false).verticalScroll(scroll)
                    Column(
                        content.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        PollSectionLabel("Вопрос", "${draft.question.length}/${PollDraft.QUESTION_LIMIT}")
                        PollInput(
                            draft.question, "Вопрос", "Что хотите спросить?",
                            { text -> onDraftChange { it.withQuestion(text) } }, Modifier.fillMaxWidth(),
                            emphasized = true, editable = editable, imeAction = ImeAction.Next
                        )
                        Spacer(Modifier.height(2.dp))
                        PollSectionLabel("Варианты ответа", "${draft.options.size}/${PollDraft.MAX_OPTIONS}")
                        draft.options.forEachIndexed { index, option ->
                            key(option.id) {
                                val requester = remember { FocusRequester() }
                                LaunchedEffect(focusOption) {
                                    if (focusOption == option.id) {
                                        requester.requestFocus()
                                        keyboard?.show()
                                        focusOption = null
                                    }
                                }
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        Modifier.size(24.dp).border(Metrics.hairline, Palette.muted, Metrics.pill)
                                            .clearAndSetSemantics {},
                                        contentAlignment = Alignment.Center
                                    ) { BasicText((index + 1).toString(), style = Type.metadata) }
                                    val label = "Вариант ${index + 1}"
                                    PollInput(
                                        option.text, label, label,
                                        { text -> onDraftChange { it.withOptionText(option.id, text) } },
                                        Modifier.weight(1f).focusRequester(requester),
                                        duplicate = option.id in duplicates,
                                        editable = editable,
                                        imeAction = if (index < draft.options.lastIndex) ImeAction.Next else ImeAction.Done
                                    )
                                    if (draft.canRemove) IconControl(
                                        Symbol.Delete, "Удалить вариант ${index + 1}",
                                        Modifier.size(48.dp), color = Palette.muted, enabled = editable
                                    ) { onDraftChange { it.removeOption(option.id) } }
                                }
                            }
                        }
                        if (draft.canAdd) {
                            Control(
                                "Добавить вариант",
                                {
                                    var addedId: Int? = null
                                    val updated = onDraftChange { current ->
                                        current.addOption().also { next ->
                                            if (next !== current) addedId = next.options.last().id
                                        }
                                    }
                                    if (updated != null) focusOption = addedId
                                },
                                Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = editable
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    BasicText("+", style = Type.body.copy(color = PollAccent, fontSize = 22.sp))
                                    BasicText("Добавить вариант", style = Type.sender.copy(color = PollAccent))
                                }
                            }
                        } else BasicText("Достигнут лимит в 10 вариантов.", style = Type.secondary)
                        BasicText("Можно выбрать один ответ. Голоса могут быть видны участникам.", style = Type.secondary)
                    }
                    DividerLine()
                    PollEditorFooter(issue, submission, preparationFailed, reviewHistory) {
                        val candidate = currentDraft()
                        if (candidate != null && candidate.issue(canPublish) == null && submission.canSubmit) {
                            val poll = try {
                                ChatTools.createPoll(candidate.question, candidate.answers)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                preparationFailed = true
                                null
                            }
                            if (poll != null) {
                                preparationFailed = false
                                keyboard?.hide()
                                send(candidate, poll)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PollEditorFooter(
    issue: PollDraft.Issue?, submission: PollSubmission, preparationFailed: Boolean,
    reviewHistory: () -> Unit, publish: () -> Unit
) {
    val hint = when {
        submission == PollSubmission.Sending -> "Отправляем опрос…"
        submission == PollSubmission.Unconfirmed -> "Отправка не подтверждена. Черновик сохранён. Проверьте историю чата."
        issue == PollDraft.Issue.Unavailable -> "Отправка пока недоступна. Можно редактировать опрос."
        issue == PollDraft.Issue.MissingQuestion -> "Введите вопрос."
        issue == PollDraft.Issue.MissingOption -> "Заполните все варианты или удалите лишние."
        issue == PollDraft.Issue.DuplicateOptions -> "Варианты ответа должны различаться."
        preparationFailed -> "Не удалось подготовить опрос. Проверьте вопрос и варианты ответа."
        submission == PollSubmission.Refused -> "Отправка не началась. Можно попробовать ещё раз."
        submission == PollSubmission.Rejected -> "Опрос не отправлен. Можно попробовать ещё раз."
        else -> null
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (hint != null) BasicText(
            hint, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            Type.secondary.copy(
                color = if (issue == PollDraft.Issue.DuplicateOptions || preparationFailed ||
                    submission == PollSubmission.Refused || submission == PollSubmission.Rejected ||
                    submission == PollSubmission.Unconfirmed) Palette.danger
                else Palette.muted
            )
        )
        if (submission == PollSubmission.Unconfirmed) {
            MenuRow("К истории чата", reviewHistory)
            return@Column
        }
        val enabled = issue == null && submission.canSubmit
        val ink = if (enabled) Palette.canvas else Palette.muted
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Metrics.large)
                .background(if (enabled) PollAccent else Palette.control)
                .clickable(enabled = enabled, role = Role.Button, onClick = publish)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
        ) {
            LineIcon(Symbol.Send, 18.dp, ink)
            BasicText("Отправить опрос", style = Type.sender.copy(color = ink))
        }
    }
}

@Composable
private fun PollSectionLabel(title: String, counter: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        BasicText(title, Modifier.weight(1f).semantics { heading() }, Type.sender.copy(color = PollAccent))
        BasicText(counter, style = Type.metadata)
    }
}

@Composable
private fun PollInput(
    text: String,
    label: String,
    placeholder: String,
    onText: (String) -> Unit,
    modifier: Modifier,
    emphasized: Boolean = false,
    duplicate: Boolean = false,
    editable: Boolean = true,
    imeAction: ImeAction
) {
    var focused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val shape = Metrics.shape
    BasicTextField(
        value = text,
        onValueChange = onText,
        readOnly = !editable,
        singleLine = true,
        textStyle = Type.body.copy(fontSize = if (emphasized) 18.sp else 16.sp),
        cursorBrush = SolidColor(PollAccent),
        keyboardOptions = KeyboardOptions(imeAction = imeAction),
        keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
        modifier = modifier.onFocusChanged { focused = it.isFocused }
            .semantics {
                contentDescription = label
                if (duplicate) this.error("Этот вариант повторяется")
            },
        decorationBox = { field ->
            Box(
                Modifier.fillMaxWidth().heightIn(min = if (emphasized) 56.dp else 48.dp)
                    .background(Palette.control, shape)
                    .border(
                        if (focused || duplicate) 1.dp else Metrics.hairline,
                        when {
                            duplicate -> Palette.danger
                            focused -> PollAccent
                            else -> Palette.line
                        }, shape
                    ).padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (text.isEmpty()) BasicText(placeholder, Modifier.clearAndSetSemantics {}, Type.secondary)
                field()
            }
        }
    )
}

private val PendingPollSelectionSaver = listSaver<List<String>, String>(save = { it }, restore = { it })

@Composable
internal fun PollCard(chat: Chat, messageId: String, initial: ChatPoll, catalog: MessageCatalog, interactive: Boolean) {
    key(chat.id, messageId, initial.id) {
        PollCardContent(chat, messageId, initial, catalog, interactive)
    }
}

@Composable
private fun PollCardContent(chat: Chat, messageId: String, initial: ChatPoll, catalog: MessageCatalog, interactive: Boolean) {
    var poll by remember(initial) { mutableStateOf(initial) }
    val confirmed = poll.options.filter { it.mine }.mapTo(mutableSetOf()) { it.id }
    val available = poll.options.mapTo(mutableSetOf()) { it.id }
    val closed = poll.settings and 8 != 0
    val identity = remember(chat.id, messageId, initial.id) { PollVoteIdentity(chat.id, messageId, initial.id) }
    var savedPending by rememberSaveable(stateSaver = PendingPollSelectionSaver) {
        mutableStateOf(emptyList<String>())
    }
    var submitted by remember { mutableStateOf<PendingPollVote?>(null) }
    val snapshot = savedPending
    val observed = remember(identity, snapshot) { PendingPollVote.restoreFor(identity, snapshot) }
    val valid = observed?.takeIf { it.validFor(confirmed, available, closed) }
    val inFlight = submitted?.takeIf { it.validFor(confirmed, available, closed) }
    val selected = (valid ?: inFlight)?.answers ?: confirmed
    // An empty preview may still be loading. Only discard after real option data disagrees.
    if (snapshot.isNotEmpty() && (observed == null || observed.invalidatedBy(confirmed, available, closed))) {
        SideEffect { if (savedPending === snapshot) savedPending = emptyList() }
    }
    var loading by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(initial, attempt) {
        if (attempt == 0 && initial.options.isNotEmpty()) return@LaunchedEffect
        loading = true
        try { poll = catalog.poll(chat, messageId, initial.id); failure = false }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failure = true }
        finally { loading = false }
    }
    BasicText(poll.title, style = uiStyle(color = Palette.ink, fontWeight = FontWeight.Bold, fontSize = 16.sp))
    BasicText("Опрос · Голосов: ${poll.total}", style = uiStyle(color = Palette.muted, fontSize = 13.sp))
    val open = interactive && !loading && !failure && !closed
    poll.options.forEach { option ->
        val chosen = option.id in selected
        val share = if (poll.total > 0) (option.votes.toFloat() / poll.total).coerceIn(0f, 1f) else 0f
        Box(Modifier.fillMaxWidth().padding(top = 6.dp).clip(Metrics.shape)
            .background(Palette.control).semantics { this.selected = chosen }
            .clickable(enabled = open) {
                if (!loading && !failure) {
                    savedPending = choosePollAnswer(confirmed, option.id)?.saveFor(identity).orEmpty()
                }
            }) {
            if (share > 0f) Box(Modifier.matchParentSize()) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(share).background(Palette.line))
            }
            Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(if (chosen) "●  " else "○  ", style = uiStyle(color = Palette.ink))
                BasicText(option.text, Modifier.weight(1f), style = uiStyle(color = Palette.ink))
                BasicText(" ${option.votes}", style = uiStyle(color = Palette.muted))
            }
        }
    }
    if (loading) MicaLoadingIndicator(diameter = 22.dp)
    if (failure) BasicText("Не удалось подтвердить состояние опроса.", style = uiStyle(color = Palette.muted))
    val changed = selected != confirmed
    if (open && selected.isNotEmpty() && changed) {
        BasicText("Ваш выбор может быть виден другим.", style = uiStyle(color = Palette.muted, fontSize = 12.sp))
        MessageActionText("Проголосовать", {
            if (loading || failure) return@MessageActionText
            val requested = PendingPollVote.restoreFor(identity, savedPending)
                ?.takeIf { it.validFor(confirmed, available, closed) } ?: return@MessageActionText
            // This is now an attempt, not an unsent choice. Never restore it as pending.
            savedPending = emptyList()
            submitted = requested
            loading = true
            scope.launch {
                try { poll = catalog.vote(chat, messageId, poll, requested.answers) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { failure = true }
                finally { submitted = null; loading = false }
            }
        })
    }
    if (interactive) MessageActionText("Обновить опрос", { attempt++ }, enabled = !loading)
}
