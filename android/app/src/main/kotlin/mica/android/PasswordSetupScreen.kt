package mica.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.launch

@Composable
internal fun PasswordSetupScreen(screen: ChatScreen, create: () -> PasswordSetup?, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var step by remember { mutableStateOf<PasswordSetup.Result?>(null) }
    var busy by remember { mutableStateOf(false) }
    var setup by remember { mutableStateOf<PasswordSetup?>(null) }
    val confirming = setup != null
    DisposableEffect(Unit) { onDispose { setup?.close() } }
    LaunchedEffect(screen.connection) {
        if (screen.connection != Connection.Ready) {
            setup?.close()
            setup = null
            password = ""
            repeat = ""
            code = ""
        }
    }
    Dialog(onDismissRequest = { if (!busy) back() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
            securePolicy = SecureFlagPolicy.SecureOn, dismissOnClickOutside = false)) {
        val focus = LocalFocusManager.current
        Column(Modifier.fillMaxSize().background(Palette.canvas).safeDrawingPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().background(Palette.panel).heightIn(min = Metrics.topBar),
                verticalAlignment = Alignment.CenterVertically) {
                IconControl(Symbol.Back, "Назад", enabled = !busy, onClick = back)
                BasicText("Пароль для входа", style = Type.title)
            }
            DividerLine()
            Column(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 460.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(Metrics.edge),
                verticalArrangement = Arrangement.spacedBy(Metrics.inset)) {
                when {
                    step == PasswordSetup.Result.Saved || screen.passwordEnabled -> {
                        BasicText("Пароль включён", style = Type.title)
                        BasicText("При следующем входе MAX запросит пароль после кода. Сохраните его в надёжном месте.",
                            style = Type.body)
                        ActionButton("Готово", true, back)
                    }
                    screen.connection != Connection.Ready || screen.localAccountId == null ->
                        BasicText("Для настройки пароля дождитесь подключения к аккаунту.", style = Type.body)
                    step == PasswordSetup.Result.Unknown -> {
                        BasicText("Ответ MAX не получен. Не повторяйте установку, пока не проверите состояние защиты аккаунта.",
                            style = Type.body)
                        ActionButton("Закрыть", true, back)
                    }
                    else -> {
                        if (confirming) {
                            BasicText("Проверьте почту", style = Type.title)
                            BasicText("Введите код, отправленный MAX на $email. После подтверждения пароль будет установлен для всего аккаунта.",
                                style = Type.body)
                            SecretField("Код из письма", code, !busy, KeyboardType.NumberPassword) {
                                code = it.filter { c -> c in '0'..'9' }.take(12)
                            }
                        } else {
                            BasicText("Защита аккаунта MAX", style = Type.title)
                            BasicText("Новый пароль потребуется при входе на любом устройстве. Укажите свою почту для восстановления. Не сообщайте пароль и коды другим людям.",
                                style = Type.secondary)
                            SecretField("Новый пароль", password, !busy) { password = it }
                            BasicText("Минимум 6 символов. Нужны заглавные и строчные латинские буквы, цифры и спецсимвол из набора $ # \\ _ @ & *.",
                                style = Type.secondary)
                            SecretField("Повторите пароль", repeat, !busy) { repeat = it }
                            if (repeat.isNotEmpty() && password != repeat)
                                BasicText("Пароли не совпадают", style = Type.secondary.copy(color = Palette.danger))
                            SecretField("Почта для восстановления", email, !busy, KeyboardType.Email) { email = it.trim() }
                        }
                        val problem = when (step) {
                            PasswordSetup.Result.Refused -> "MAX не разрешил установку. Проверьте, не включён ли пароль, и доступна ли настройка на этом устройстве."
                            PasswordSetup.Result.CodeRejected -> "MAX не принял код из письма. Проверьте код или начните настройку заново."
                            PasswordSetup.Result.Disconnected -> "Соединение прервано. Проверьте подключение и повторите настройку."
                            PasswordSetup.Result.Invalid -> "Проверьте пароль, адрес почты и код."
                            else -> null
                        }
                        if (problem != null) BasicText(problem, style = Type.secondary.copy(color = Palette.danger))
                        val valid = if (confirming) code.length in 4..12 else strongMaxPassword(password) &&
                            password == repeat && android.util.Patterns.EMAIL_ADDRESS.matcher(email).matches()
                        ActionButton(if (busy) "Проверка…" else if (confirming) "Установить пароль" else "Получить код на почту",
                            valid && !busy) {
                            if (!busy) {
                                focus.clearFocus()
                                busy = true
                                step = null
                                scope.launch {
                                    try {
                                        val active = setup ?: create()
                                        if (active == null) {
                                            step = PasswordSetup.Result.Disconnected
                                        } else {
                                            val result = if (confirming) active.confirm(code) else active.begin(password, email)
                                            step = result
                                            code = ""
                                            when (result) {
                                                PasswordSetup.Result.Sent -> { setup = active; password = ""; repeat = "" }
                                                PasswordSetup.Result.CodeRejected -> Unit
                                                else -> { active.close(); setup = null }
                                            }
                                        }
                                    } finally { busy = false }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SecretField(label: String, value: String, enabled: Boolean,
    keyboard: KeyboardType = KeyboardType.Password, change: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Metrics.small)) {
        BasicText(label, style = Type.label)
        BasicTextField(value, { if (it.length <= 256) change(it) }, enabled = enabled, singleLine = true,
            modifier = Modifier.fillMaxWidth().background(Palette.control, Metrics.shape)
                .border(Metrics.hairline, Palette.line, Metrics.shape).padding(Metrics.inset)
                .semantics { contentDescription = label },
            keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
            textStyle = Type.body, cursorBrush = SolidColor(Palette.ink),
            visualTransformation = if (keyboard == KeyboardType.Email) VisualTransformation.None else PasswordVisualTransformation())
    }
}
