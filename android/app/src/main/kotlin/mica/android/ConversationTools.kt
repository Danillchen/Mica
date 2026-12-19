package mica.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import mica.network.*

@Composable
internal fun WorkspacePane(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = close, properties = androidx.compose.ui.window.DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(Palette.canvas).safeDrawingPadding()
            .semantics { paneTitle = title }) {
            Row(Modifier.fillMaxWidth().background(Palette.panel).heightIn(min = Metrics.topBar)
                .padding(horizontal = Metrics.small), verticalAlignment = Alignment.CenterVertically) {
                IconControl(Symbol.Back, "Закрыть окно", onClick = close)
                BasicText(title, Modifier.weight(1f), style = Type.title)
            }
            DividerLine()
            Column(Modifier.weight(1f).fillMaxWidth().padding(Metrics.inset),
                verticalArrangement = Arrangement.spacedBy(Metrics.gap), content = content)
        }
    }
}

@Composable
internal fun ToolInput(text: String, hint: String, max: Int, update: (String) -> Unit) {
    BasicTextField(text, { if (it.length <= max) update(it) }, singleLine = true,
        textStyle = uiStyle(color = Palette.ink, fontSize = 16.sp), cursorBrush = SolidColor(Palette.ink),
        modifier = Modifier.fillMaxWidth().background(Palette.control, Metrics.shape)
            .semantics { contentDescription = hint }.padding(12.dp),
        decorationBox = { field -> Box {
            if (text.isEmpty()) BasicText(hint, style = uiStyle(color = Palette.muted, fontSize = 15.sp))
            field()
        } })
}

@Composable
internal fun MessageLookup(
    state: ConversationState, catalog: MessageCatalog, delayed: Boolean, pinnedId: String?,
    jump: (String) -> Unit, close: () -> Unit,
    localQuery: String = "", onLocalQueryChange: (String) -> Unit = {},
    hiddenMessageIds: Set<String> = emptySet()
) {
    var attempt by remember { mutableIntStateOf(0) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val normal = !delayed && pinnedId == null
    val query = localQuery.takeIf { normal }.orEmpty()
    var hits by remember(query, attempt) { mutableStateOf<List<MessageHit>?>(null) }
    var loading by remember(query, attempt) { mutableStateOf(false) }
    var failed by remember(query, attempt) { mutableStateOf(false) }
    val local = remember(normal, query, state.messages) {
        if (!normal || query.isBlank()) emptyList() else state.messages.asReversed()
            .filter { !it.removed && matchesLocalMessageLookup(it.text, query) }
            .map { MessageHit(it.id, it.text.orEmpty(), it.time, it.extras, rawBody = it.text) }
    }
    val canonicalPlainText = remember(normal, state.messages) {
        if (!normal) emptyMap() else state.messages.asSequence()
            .filter { !it.removed && it.extras.poll == null && it.extras.sticker == null }
            .mapNotNull { row ->
                MessageLookupCanonical.fromLoadedBody(row.text, row.partial, row.preservesText) { display ->
                    val extras = if (row.text.isNullOrBlank()) row.extras.copy(marks = emptyList()) else row.extras
                    MessageHit(row.id, display, row.time, extras, rawBody = row.text)
                }?.let { row.id to it }
            }.toMap()
    }
    val availability = remember(state.messages, hiddenMessageIds) {
        MessageLookupAvailability.from(state.messages, hiddenMessageIds, ConversationMessage::id, ConversationMessage::removed)
    }
    val latestAvailability by rememberUpdatedState(availability)
    LaunchedEffect(query, attempt) {
        if (!shouldStartMessageLookup(normal, attempt)) return@LaunchedEffect
        loading = true
        try {
            val found = catalog.search(state.chat, query.takeIf { normal }, pinnedId)
            ensureActive()
            hits = found
        }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
        finally { loading = false }
    }
    val list = remember(normal, query, local, hits, availability, canonicalPlainText) {
        if (normal) availability.mergeNormalSearch(query, local, hits.orEmpty(), canonicalPlainText, MessageHit::id, MessageHit::rawBody)
        else availability.merge(local, hits.orEmpty(), MessageHit::id)
    }
    val latestHits by rememberUpdatedState(remember(list) { list.associateBy(MessageHit::id) })
    WorkspacePane(if (delayed) "Отложенные" else if (normal) "Поиск сообщений" else "Исходное сообщение", close) {
        if (normal) {
            SearchField(query, "Поиск в переписке") { onLocalQueryChange(it); attempt = 0 }
            MessageActionText("Искать во всей истории", { attempt++ }, enabled = !loading && query.isNotBlank())
        }
        if (loading) MicaLoadingIndicator(diameter = 22.dp)
        if (failed) MessageActionText("Не удалось загрузить · Повторить", { attempt++ })
        if (list.isEmpty() && !loading && !failed && (query.isNotBlank() || !normal))
            BasicText(if (delayed) "Нет отложенных сообщений" else "Ничего не найдено", style = uiStyle(color = Palette.muted))
        LazyColumn(Modifier.weight(1f)) {
            items(list, key = { it.id }) { hit ->
                DividerLine()
                Column(Modifier.fillMaxWidth().padding(vertical = Metrics.inset)) {
                    hit.time?.let {
                        BasicText(java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault()).format(java.util.Date(it)),
                            style = uiStyle(color = Palette.muted, fontSize = 12.sp))
                    }
                    RichMessage(hit.text, hit.extras.marks, true)
                    Row {
                        if (!delayed && availability.canJump(hit.id)) MessageActionText("Перейти", {
                            val current = latestHits[hit.id]
                            if (current != null && latestAvailability.canJump(current.id)) {
                                close()
                                jump(current.id)
                            }
                        })
                        MessageActionText("Копировать", {
                            val current = latestHits[hit.id]
                            if (current != null && latestAvailability.canDisplay(current.id)) {
                                context.getSystemService(android.content.ClipboardManager::class.java)
                                    ?.setPrimaryClip(android.content.ClipData.newPlainText("Сообщение", current.text))
                            }
                        })
                    }
                }
            }
        }
    }
}

@Composable
internal fun rememberDeliveryDialogDraft(scope: DeliveryDialogScope, active: Boolean): MutableState<DeliveryDialogDraft> =
    key(scope, active) {
        if (!active || !scope.canRestore) remember { mutableStateOf(DeliveryDialogDraft.Closed) }
        else {
            val saver = remember(scope) {
                listSaver<DeliveryDialogDraft, String>(
                    save = { it.save(scope) }, restore = { DeliveryDialogDraft.restore(scope, it) }
                )
            }
            rememberSaveable(stateSaver = saver) { mutableStateOf(DeliveryDialogDraft.Closed) }
        }
    }

@Composable
internal fun DeliveryDialog(draftState: MutableState<DeliveryDialogDraft>, send: (Delivery) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val appContext = context.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var draft by draftState
    var clock by remember { mutableStateOf(deliveryWallClock()) }
    var clockSignal by remember { mutableIntStateOf(0) }
    val selectedTime = draft.scheduledAt

    if (selectedTime != null) DisposableEffect(appContext) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { clockSignal++ }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= 33) appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else appContext.registerReceiver(receiver, filter)
        onDispose { appContext.unregisterReceiver(receiver) }
    }
    LaunchedEffect(lifecycle, selectedTime, clockSignal) {
        if (selectedTime == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                val reading = deliveryWallClock()
                clock = reading
                delay(checkNotNull(deliveryScheduleRefreshDelayMillis(selectedTime, reading.now)))
            }
        }
    }

    val schedule = deliveryScheduleStatus(selectedTime, clock.now)
    ActionPanel("Отправка", { draft = DeliveryDialogDraft.Closed }) {
        FeatureButton(if (draft.silent) "✓ Без звука" else "Без звука", draft.silent) { draft = draft.toggleSilent() }
        MessageActionText("Выбрать дату и время", {
            val c = java.util.Calendar.getInstance().apply { add(java.util.Calendar.MINUTE, 10) }
            android.app.DatePickerDialog(context, R.style.MimpDialog, { _, y, m, d ->
                android.app.TimePickerDialog(context, R.style.MimpDialog, { _, h, min ->
                    c.set(y, m, d, h, min, 0)
                    c.set(java.util.Calendar.MILLISECOND, 0)
                    clock = deliveryWallClock()
                    draft = draft.withTime(c.timeInMillis)
                }, c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE), true).show()
            }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH))
                .apply { datePicker.minDate = System.currentTimeMillis() }.show()
        })
        selectedTime?.let { time ->
            val label = remember(time, clock.zone) {
                java.text.SimpleDateFormat("dd.MM.yyyy HH:mm z", java.util.Locale.getDefault())
                    .apply { timeZone = clock.zone }.format(java.util.Date(time))
            }
            BasicText(label, style = uiStyle(color = Palette.ink, fontSize = 16.sp))
            if (schedule == DeliveryScheduleStatus.Expired) BasicText(
                "Укажите время в будущем.", Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = uiStyle(color = Palette.ink)
            )
        }
        MessageActionText(if (selectedTime == null) "Отправить сейчас" else "Запланировать", {
            val reading = deliveryWallClock()
            clock = reading
            val current = draft
            if (current.isOpen && current.scheduledAt == selectedTime) {
                submitDeliveryIfCurrent(current.scheduledAt, current.silent, reading.now) { notify, time ->
                    draft = DeliveryDialogDraft.Closed
                    send(Delivery(notify, time))
                }
            }
        }, enabled = schedule != DeliveryScheduleStatus.Expired)
    }
}

private data class DeliveryWallClock(val now: Long, val zone: java.util.TimeZone)

private fun deliveryWallClock() = DeliveryWallClock(System.currentTimeMillis(), java.util.TimeZone.getDefault())

@Composable
internal fun MentionSuggestions(members: Map<String, String>, catalog: MessageCatalog, query: String,
                                choose: (String, String) -> Unit) {
    var names by remember(members) { mutableStateOf(members) }
    LaunchedEffect(members) {
        try { names = members + catalog.names(members.filterValues { it.isBlank() }.keys.toList()) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Keep the IDs that were already available in this chat. */ }
    }
    val results = names.filter { (id, name) -> id.startsWith(query) || name.contains(query, true) }
    LazyRow(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        items(results.keys.toList()) { id ->
            val title = results[id].orEmpty().ifBlank { "ID $id" }
            FeatureButton("@$title") { choose(id, title) }
        }
    }
}
