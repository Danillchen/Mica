package mica.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SettingsScreen(
    ghost: Boolean,
    setGhost: (Boolean) -> Boolean,
    showDeletedMessages: Boolean,
    setShowDeletedMessages: (Boolean) -> Boolean,
    reset: () -> Unit,
    back: () -> Unit
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var cacheSize by remember { mutableStateOf<String?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    fun size() = runCatching { android.text.format.Formatter.formatFileSize(context, MediaCache.size(context)) }.getOrNull()
    LaunchedEffect(Unit) { cacheSize = withContext(Dispatchers.IO) { size() } ?: "Недоступно" }
    BackHandler { if (confirm) confirm = false else back() }
    Row(Modifier.fillMaxWidth().heightIn(min = Metrics.topBar).background(Palette.panel),
        verticalAlignment = Alignment.CenterVertically) {
        IconControl(Symbol.Back, "Назад", onClick = back)
        BasicText("Настройки", style = Type.title)
    }
    DividerLine()
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Metrics.edge),
        verticalArrangement = Arrangement.spacedBy(Metrics.inset)) {
        BasicText("Конфиденциальность", style = Type.metadata)
        Control("Отчёты о прочтении", {
            if (!setGhost(!ghost)) notice = "Настройку не удалось сохранить."
        }, Modifier.fillMaxWidth().semantics {
            role = Role.Switch
            stateDescription = if (ghost) "Выключено" else "Включено"
        }) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BasicText("Отчёты о прочтении", Modifier.weight(1f), style = Type.label)
                StatusDot(if (ghost) Palette.disabled else Palette.active)
                Spacer(Modifier.width(Metrics.gap))
                BasicText(if (ghost) "Выкл" else "Вкл", style = Type.label)
            }
        }
        BasicText("Когда отчёты выключены, Mimp не отправляет отметку о прочтении при просмотре сообщений.", style = Type.secondary)
        DividerLine()
        BasicText("Переписка", style = Type.metadata)
        val deletedLabel = "Показывать удалённые сообщения"
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Metrics.shape)
                .semantics {
                    contentDescription = deletedLabel
                    stateDescription = if (showDeletedMessages) "Включено" else "Выключено"
                }
                .toggleable(value = showDeletedMessages, role = Role.Switch) { enabled ->
                    notice = if (setShowDeletedMessages(enabled)) null else "Настройку не удалось сохранить."
                },
            verticalAlignment = Alignment.CenterVertically
        ) {
            BasicText(deletedLabel, Modifier.weight(1f).clearAndSetSemantics {}, style = Type.label)
            StatusDot(if (showDeletedMessages) Palette.active else Palette.disabled)
            Spacer(Modifier.width(Metrics.gap))
            BasicText(
                if (showDeletedMessages) "Вкл" else "Выкл",
                Modifier.clearAndSetSemantics {},
                style = Type.label
            )
        }
        BasicText(
            "Ранее полученный текст удалённых входящих сообщений и их уже скачанные вложения меньше 10 МБ " +
                "остаются только на этом устройстве, в том числе после перезапуска. " +
                "Для этой функции вложения не скачиваются автоматически. При выключении эти копии удаляются.",
            style = Type.secondary
        )
        DividerLine()
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText("Кеш приложения", Modifier.weight(1f), style = Type.label)
            BasicText(cacheSize ?: "…", style = Type.metadata)
        }
        val cacheAction = when {
            clearing -> "Очистка…"
            cacheSize == null -> "Подсчёт кеша…"
            else -> "Очистить кеш"
        }
        ActionButton(cacheAction, cacheSize != null && !clearing) {
            // Guard against another click before Compose has disabled the action.
            if (cacheSize != null && !clearing) {
                clearing = true
                notice = null
                scope.launch {
                    try {
                        val (ok, bytes) = withContext(Dispatchers.IO) {
                            runCatching { MediaCache.clear(context) }.getOrDefault(false) to size()
                        }
                        cacheSize = bytes ?: "Недоступно"
                        notice = if (ok) "Кеш очищен." else "Не удалось очистить кеш полностью."
                    } finally {
                        clearing = false
                    }
                }
            }
        }
        BasicText(
            notice.orEmpty(),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = Type.secondary
        )
        DividerLine()
        BasicText("Сессия на этом устройстве", style = Type.metadata)
        if (confirm) ResetConfirmation(reset) { confirm = false }
        else MenuRow("Сбросить сессию", { confirm = true }, destructive = true)
    }
}

@Composable
private fun ResetConfirmation(reset: () -> Unit, cancel: () -> Unit) {
    BasicText("Удалить сохранённую сессию с этого устройства? Для входа снова понадобится код.", style = Type.secondary)
    Row(verticalAlignment = Alignment.CenterVertically) {
        MessageActionText("Отмена", cancel)
        MenuRow("Подтвердить сброс", reset, Modifier.weight(1f), destructive = true)
    }
}

@Composable
private fun ActionButton(label: String, enabled: Boolean, action: () -> Unit) {
    Control(label, action, Modifier.fillMaxWidth(), enabled = enabled, framed = true) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Metrics.inset), verticalAlignment = Alignment.CenterVertically) {
            val tint = if (enabled) Palette.ink else Palette.muted
            BasicText(label, Modifier.weight(1f), style = Type.label.copy(color = tint))
            LineIcon(Symbol.Arrow, 16.dp, tint)
        }
    }
}

@Composable
internal fun AuthorizationScreen(
    screen: ChatScreen, submit: (AuthForm, String) -> Unit, retry: () -> Unit, reset: () -> Unit
) {
    val form = screen.form
    var value by remember(form) { mutableStateOf("") }
    var focused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    var confirm by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Palette.canvas).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = Metrics.topBar).background(Palette.panel).padding(horizontal = Metrics.edge),
            verticalAlignment = Alignment.CenterVertically) {
            WindowMark()
            Spacer(Modifier.width(Metrics.inset))
            BasicText("Mimp", style = Type.title)
            Spacer(Modifier.weight(1f))
            ConnectionLabel(screen.connection)
        }
        DividerLine()
        Column(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 460.dp).fillMaxWidth()
            .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.spacedBy(Metrics.inset)) {
            if (form != null) {
                val prompt = when (form) {
                    AuthForm.Phone -> "Номер телефона"
                    AuthForm.Code -> "Код подтверждения"
                    AuthForm.Password -> "Пароль двухфакторной защиты"
                }
                fun send() {
                    if (value.isBlank()) return
                    focusManager.clearFocus()
                    submit(form, if (form == AuthForm.Password) value else value.trim())
                    value = ""
                }
                BasicText(prompt, style = Type.title.copy(fontSize = 18.sp, lineHeight = 26.sp))
                BasicText(when (form) {
                    AuthForm.Phone -> "Введите номер с кодом страны для входа в MAX."
                    AuthForm.Code -> "Введите одноразовый код, полученный от MAX."
                    AuthForm.Password -> "Введите постоянный пароль вашего аккаунта."
                }, style = Type.secondary)
                BasicTextField(
                    value, { value = it.take(if (form == AuthForm.Password) 256 else 32) },
                    singleLine = true, textStyle = Type.title,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).clip(Metrics.shape)
                        .background(Palette.control).border(Metrics.hairline, if (focused) Palette.muted else Palette.line, Metrics.shape)
                        .onFocusChanged { focused = it.isFocused }.semantics { contentDescription = prompt },
                    cursorBrush = SolidColor(Palette.ink),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, keyboardType = when (form) {
                        AuthForm.Phone -> KeyboardType.Phone
                        AuthForm.Code -> KeyboardType.Number
                        AuthForm.Password -> KeyboardType.Password
                    }),
                    keyboardActions = KeyboardActions(onDone = { send() }),
                    visualTransformation = if (form == AuthForm.Password) PasswordVisualTransformation() else VisualTransformation.None,
                    decorationBox = { field ->
                        Box(Modifier.fillMaxWidth().padding(Metrics.inset), contentAlignment = Alignment.CenterStart) {
                            if (value.isEmpty()) BasicText(when (form) {
                                AuthForm.Phone -> "+7"
                                AuthForm.Code -> "Код"
                                AuthForm.Password -> "Пароль"
                            }, style = Type.label.copy(color = Palette.muted))
                            field()
                        }
                    })
                ActionButton(if (form == AuthForm.Phone) "Получить код" else "Продолжить", value.isNotBlank(), ::send)
            } else if (screen.error == null) {
                MicaLoadingIndicator(diameter = 24.dp)
            }
            screen.error?.let {
                BasicText(it, style = Type.secondary.copy(color = Palette.danger))
                ActionButton("Повторить", true, retry)
            }
            if (screen.resetAvailable) {
                if (confirm) ResetConfirmation(reset) { confirm = false }
                else MenuRow("Сбросить локальную сессию", { confirm = true }, destructive = true)
            }
        }
    }
}
