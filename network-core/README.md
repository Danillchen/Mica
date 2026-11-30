# Mica · network-core

Интегрированный консольный клиент для локального WSS. Модуль подключает `../protocol-core` как проект Gradle и использует его JAR, защищённый PacketCodec, Exchange и журнал метаданных. Исходники прежних прототипов и кодека не дублируются. Для TLS переиспользуются тестовые сертификаты из `websocket-prototype/build/test-tls`. Архитектура JDK WebSocket, проверка адреса и сертификата, ограниченная запись, ping/pong и отмена унаследованы из проверенного подхода WebSocket-прототипа. Адаптер JDK реализует WireTransport, а Network и QrSession работают поверх интерфейса.

## Офлайн-сборка

Из каталога модуля укажите локальные пути к Gradle 8.11.1, Temurin JDK 17, kotlinc 2.3.10 и локальному Gson 2.11.0. JAR MessagePack из этапа 2.5 должен находиться в `../protocol-core/build/deps/msgpack-core-0.9.12.jar`. Проверку хешей и изоляции выполняет сборка protocol-core.

```powershell
$env:JAVA_HOME = $jdk
../websocket-prototype/prepare-tls.ps1 -Jdk17 $jdk
& $gradle --offline --no-daemon --gradle-user-home "$PWD/build/gradle-home" "-Dorg.gradle.java.home=$jdk" "-Pjdk17=$jdk" "-PkotlinHome=$kotlin" "-PgsonJar=$gson" assemble check demoNetwork
```

`demoNetwork` запускает существующий имитатор и отдельный консольный клиент с явным режимом `--local`. QR генерируется через ZXing Core и отображается в отдельном окне JVM. Закрытие окна отменяет ожидание. Окно удаляется после результата входа. В headless-среде матрица генерируется в памяти, а консоль сообщает лишь об отсутствии графической среды. QR, его исходный текст и токены не печатаются и не пишутся на диск.

Для сборки требуется локальный `build/deps/zxing-core-3.5.4.jar` (610364 байта, Apache-2.0). Источник — [Maven Central](https://repo.maven.apache.org/maven2/com/google/zxing/core/3.5.4/). Опубликованная SHA-1: `955fcd6bcd0723ddfb8ee6ed502d5fdf0e9676a9`. Сборка требует SHA-256 `71de5d89341b5fcf5dd89da7f44e84d825d0e084cdf3ec77c9abe26b0f0ceb13`. В POM нет сторонних runtime-зависимостей. ZXing используется для преобразования строки в матрицу; окно Swing является частью JVM-консоли.

## Локальный контракт

Отправка идёт бинарными кадрами через существующий PacketCodec. Входящие бинарные и текстовые JSON-кадры передаются тому же кодеку. Будущие номера операций и поля определяются спецификацией разрешённого интерфейса. Текущие идентификаторы OPEN, QR_BEGIN, QR_POLL, QR_COMPLETE и END и статусы тестовых ответов принадлежат только имитатору. Дополнительная сериализация и транспортный формат не создавались.

Из [QR-потока RuMax](https://github.com/junioraww/rumax/blob/97541291b292971cc98a18bf57d5c7d0e1032add/src/api/auth.rs#L443-L617) использовано разделение на выдачу временного состояния, ожидание подтверждения, завершение входа и возможный запрос дополнительного фактора. В Mica срок ожидания ограничен по монотонным часам. Отмена прерывает ожидание и незавершённый запрос. Состояние PASSWORD_REQUIRED заканчивает локальное испытание без ввода или отправки пароля. Тестовый токен находится в состоянии экземпляра в памяти до выхода или ошибки связи. Удаление ссылки не гарантирует физического удаления всех копий JVM. Получение токена не запускает синхронизацию, получение чатов, контактов или истории.

Локальный режим принимает только порт и строит адрес на 127.0.0.1. Сертификат и имя проверяет TLS JDK. Нет глобального доверия к тестовым сертификатам, прокси или перехода по перенаправлению. Буферы фрагментов ограничены 64 КиБ UTF-8, затем действует политика protocol-core. Таймер ограничивает незавершённое фрагментированное сообщение. После ошибок лимита или формата соединение прекращается. Автоматическое восстановление и повтор операций не включены.

## Первое реальное испытание

- Реальный Web-адаптер использует адрес из [RuMax](https://github.com/junioraww/rumax/blob/97541291b292971cc98a18bf57d5c7d0e1032add/src/constants.rs#L4-L8). Разрешён только этот точный WSS URI, адрес из аргументов не принимается. Используются стандартное доверие JSSE и проверка имени. Тестовое хранилище относится только к `--local`. Допуск MAX для Mica не подтверждён. Пользовательское подтверждение запуска имеет отдельное значение. [Условия MAX](https://legal.max.ru/ps)
- При открытии сессии отправляется новый случайный UUID в поле `deviceId` и минимальный профиль `WEB / Mica`. UUID существует в пределах запуска и не берётся из оборудования. HTTP User-Agent идентифицирует Mica. Браузерный Origin и профиль другого клиента не имитируются. App-ID, идентификатор аккаунта и идентификатор экземпляра в пакет не добавляются. Достаточность набора полей сервером не подтверждена. [Web handshake RuMax](https://github.com/junioraww/rumax/blob/97541291b292971cc98a18bf57d5c7d0e1032add/src/lib.rs#L639-L695)
- Вход использует последовательность из [RuMax](https://github.com/junioraww/rumax/blob/97541291b292971cc98a18bf57d5c7d0e1032add/src/api/auth.rs#L443-L617). Серверный временный идентификатор возвращается при опросе и при необходимости в завершении входа. QR отображается только для HTTPS-ссылки на `max.ru` или `web.max.ru`. Mica не открывает эту ссылку. Дополнительный фактор завершает первый пробный вход с отдельным статусом. После выдачи токена Mica удаляет его из локального состояния и закрывает соединение; отзыв серверной сессии не подтверждается.
- После отдельного подтверждения владельцем выполнить один запуск с `--real --confirm-launch`. Без флага команда завершится до открытия транспорта. Нужен графический рабочий стол. Закрытие QR-окна отменяет ожидание, Ctrl+C завершает работу. Пробный вход не запрашивает чаты, историю, контакты или вложения.
- При отказе сервера, ошибке TLS, неизвестном формате, запросе новых категорий данных или появлении неожиданного адреса прекратить испытание без автоматического повтора. Подключение к рабочим адресам и Android-интеграция на этом этапе не проверяются.

Из каталога `network-core` после сборки (переменная `$gson` содержит путь к согласованному JAR):

```powershell
$java = Join-Path $jdk 'bin/java.exe'
$cp = "build/distributions/mica-network-core.jar;../protocol-core/build/distributions/mica-protocol-core.jar;../protocol-core/build/deps/msgpack-core-0.9.12.jar;build/deps/zxing-core-3.5.4.jar;$kotlin/lib/kotlin-stdlib.jar;$gson"
& $java -cp $cp mica.network.MainKt --real --confirm-launch
```

## Мобильный вход по номеру

Альтернативный режим `--mobile --confirm-launch` открывает одно TCP/TLS-соединение к `api2.oneme.ru:443`. Без явного подтверждения или без локальной интерактивной консоли клиент завершает работу до подключения. Команду запускают вручную с тем же Java и classpath:

```powershell
& $java -cp $cp mica.network.MainKt --mobile --confirm-launch
```

Номер, код и дополнительный пароль вводятся в скрытых приглашениях локальной консоли. Способ доставки кода выбирает MAX. Клиент запрашивает один код и не регистрирует новый аккаунт. Успех определяется по токену LOGIN. Токен не сохраняется и не используется для синхронизации. Закрытие TLS и очистка локальных ссылок не означают отзыв серверной сессии.

Фрейминг следует мобильной реализации RuMax. Клиент читает 10 байт заголовка, проверяет его через PacketCodec и только затем выделяет буфер для нагрузки. Заголовок и нагрузка могут приходить частями. Для неполного пакета действует единый срок, штатный вход ограничен тайм-аутами запросов. Имитатор проверяет эти свойства на loopback. [Мобильный транспорт RuMax](https://github.com/junioraww/rumax/blob/97541291b292971cc98a18bf57d5c7d0e1032add/src/transport/mobile.rs#L353-L429) · [Заголовок Kolibri](https://github.com/KometTeam/kolibri/blob/7ffa90e69204f6e07a38b0927ab62bf41b47bbe0/kolibri-net/src/protocol/packet.rs)

В прикладном открытии сессии отправляются случайные `deviceId`, `mt_instanceid`, `clientSessionId` и профиль с именем Mica. Поля платформы, версии официального приложения и аппаратные сведения не подставляются. Запрос кода содержит введённый номер, тип операции и язык. Проверка кода использует временный токен сервера. При явном запросе дополнительного фактора передаются введённый пароль и выданный идентификатор проверки. Категории отказов распознаются только при точном совпадении известных обозначений, а прочие ошибки остаются общим отказом. Названия категорий в локальных тестовых данных не подтверждают, что рабочий сервер возвращает их в таком виде. [Идентификация RuMax](https://github.com/junioraww/rumax/blob/97541291b292971cc98a18bf57d5c7d0e1032add/src/lib.rs#L643-L655) · [Телефонный вход RuMax](https://github.com/junioraww/rumax/blob/97541291b292971cc98a18bf57d5c7d0e1032add/src/api/auth.rs#L132-L218) · [Ввод дополнительного пароля в примере RuMax](https://github.com/junioraww/rumax/blob/97541291b292971cc98a18bf57d5c7d0e1032add/examples/login.rs#L65-L105) · [Проверка кода в Komet](https://github.com/KometTeam/Komet/blob/7bbb73bd2c05877e48b37f6ec6f096471a341404/lib/backend/modules/account.dart#L158-L196)

В исследованном мобильном входе RuMax также обращается к механизму проверки клиента. Mica не воспроизводит его с чужим профилем и не подставляет значение поля `mode`. Допустимость входа с собственным профилем и необходимость специальных данных доступа неизвестны. При отказе испытание завершается. Для прекращения работы достаточно Ctrl+C. HTTP-статус WebSocket при наличии печатается числом, без заголовков или тела ответа. В мобильном режиме DNS, TCP, TLS и этап прикладной сессии различаются по безопасным категориям. Режимы QR и Mobile не переключаются друг на друга автоматически. [Проверка клиента в RuMax](https://github.com/junioraww/rumax/blob/97541291b292971cc98a18bf57d5c7d0e1032add/src/api/auth.rs#L91-L169)

## Persistent user session (current checkpoint)

After sessionInit, the interactive mobile CLI loads the token from the local session file when present and sends LOGIN (opcode 19). A successful phone or 2FA flow saves the returned token and then uses the same LOGIN path. A successful LOGIN can return a replacement token. The store writes it to a temporary file in the same directory, prefers atomic replacement and falls back to ordinary replacement where atomic move is unavailable. A failed restoration keeps the previous file and ends the run. There is no automatic phone fallback in this case.

The Windows session file is %USERPROFILE%\.mica\session.token. It is plaintext for this console milestone. The application relies on the account and directory permissions, with no application-level encryption or explicit ACL hardening. Local verification uses a synthetic token and isolated temporary home directory. The successful real trials reported by the project owner used DESKTOP, appVersion 26.42.0 and buildNumber 216. The release feed remains independent from the advertised protocol configuration.

LOGIN may return a larger response. Kolibri passes the validated normalized frame to Network, which selects the normalized Kotlin decoder. See the protocol-core and native transport notes for limits. Chat listing, message history and message sending are still pending.

## Chat console and reconnect (stage 49)

LOGIN supplies the initial chat list and the current account ID. ChatSync requests at most one additional page with an event-time marker and resolves missing peer names in a bounded batch. ChatHistory reads a 20-message window, and ChatSenderNames resolves the senders in that window. The console supports selection, saved messages, messages in groups, live output, text sending after explicit confirmation, and a manual read mark. No chat history is persisted by these modules.

Network and Exchange correlate a single request to its response. The event reader uses a bounded deduplication set and holds up to 64 events for the selected chat while history is loaded. A matching history entry suppresses a duplicate live display. Incoming events invalidate an unread count when the exact count is unknown. A separate heartbeat worker sends PING every 30 seconds while the chat interface is active.

A retryable transport failure permits at most three reconnects. Every reconnect uses a fresh Network/Exchange and starts with saved-session LOGIN. An explicit LOGIN rejection stops the retry path and preserves the saved token. There is no automatic phone fallback or message replay. The console input remains blocking, so Enter may be needed after a disconnect. An unconfirmed send can already have reached MAX.

For an eventual Android port, reuse protocol-core and the bounded transport/session contracts. Plan protected storage backed by Android Keystore, lifecycle-aware cancellation and reconnect, an observable chat model, and an explicit send confirmation policy. Keep JNI and UI lifecycle verification separate. Android work has not started.
