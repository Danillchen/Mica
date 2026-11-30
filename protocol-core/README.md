# Mica · protocol-core

Независимый Kotlin/JVM-модуль для бинарных сообщений и входящего JSON. `PacketCodec` работает с уже собранными сообщениями. Транспорт отвечает за TLS, границы WebSocket-сообщений и ограниченное накопление фрагментов до передачи их кодеку. `Exchange` создаётся на одно физическое соединение и не открывает сокетов. Транспорт закрывает обмен при разрыве и создаёт новый экземпляр после повторного подключения. Вызывающая сторона определяет ответ или событие по подтверждённому контракту и вызывает соответствующий метод.

## Бинарный и текстовый форматы

- Заголовок занимает 10 байт, содержит версию (1 байт), команду (1), последовательность (2), операцию (2) и упакованную длину (4). Многобайтовые поля используют big-endian. Старшие 8 бит длины отведены под признак сжатия, младшие 24 — под количество байтов полезной нагрузки. Исходящий блок MessagePack отправляется без прикладного сжатия. Пустая входящая нагрузка трактуется как Nil. Ненулевой признак сжатия и лишние байты отклоняются. [Бинарный кодек RuMax](https://github.com/junioraww/rumax/blob/97541291b292971cc98a18bf57d5c7d0e1032add/src/transport/mobile.rs#L273-L376) · [Заголовок Kolibri](https://github.com/KometTeam/kolibri/blob/7ffa90e69204f6e07a38b0927ab62bf41b47bbe0/kolibri-net/src/protocol/packet.rs#L1-L33)
- Web-ветка RuMax отправляет бинарные сообщения и читает бинарные и текстовые. JSON использует поля `ver`, `cmd`, `seq`, `opcode`, `payload`. Дополнительные поля JSON валидируются и не используются для заполнения конверта. Поля вложенной карты остаются данными. Установленные здесь пределы, включая диапазон идентификатора JSON в 16 бит, — политика модуля. [Web-транспорт](https://github.com/junioraww/rumax/blob/97541291b292971cc98a18bf57d5c7d0e1032add/src/transport/web.rs#L34-L79) · [Конверт](https://github.com/junioraww/rumax/blob/97541291b292971cc98a18bf57d5c7d0e1032add/src/models/common.rs#L79-L98)
- Корреляция опирается на `seq` и ожидаемый `opcode`. Поздние или неизвестные ответы не превращаются в события. Идентификатор после выдачи не используется повторно на том же соединении. После исчерпания пространства требуется сменить соединение. Нет автоматического воспроизведения запросов. [Диспетчеризация RuMax](https://github.com/junioraww/rumax/blob/97541291b292971cc98a18bf57d5c7d0e1032add/src/lib.rs#L1037-L1108)

## Защитные свойства

Пределы централизованы в `Limits`: пакет 64 КиБ вместе с заголовком, 16 уровней контейнеров, 256 элементов массива или пар карты, 4096 значений с учётом ключей, 16 КиБ UTF-8 на строку, 32 КиБ на бинарное поле, 16 ожидающих запросов и 64 события.

Для входящего MessagePack используется собственный итеративный обход. Количество членов контейнера проверяется до удвоения для карт, а нижняя граница необходимых байтов — до выделения контейнера. Строки и бинарные данные проверяются на размер и наличие байтов до создания буфера. Контролируются повторные ключи, ключи допустимого типа, корректность UTF-8, неожиданный конец и остаток входа. Карты поддерживают строковые ключи. Расширения MessagePack, нечисловые плавающие значения и сжатие отклоняются. JSON ограничивается размером всего текста до запуска Gson, а затем лимитируется по значениям и вложенности. Gson может создавать строковый токен в пределах общего входного лимита до проверки его индивидуального предела.

Журнал принимает только время, код операции и категорию результата. Исключения кодека содержат стабильную категорию, без исходного текста, байтов или сообщения исключения внешней библиотеки.

## Зафиксированные зависимости

- `org.msgpack:msgpack-core:0.9.12`, Apache-2.0, 126925 байт, без runtime-зависимостей в опубликованном POM. Источник — [Maven Central](https://repo.maven.apache.org/maven2/org/msgpack/msgpack-core/0.9.12/). Файл сверен с опубликованной SHA-1 `7ed93230c1d5ded2eab11908031132fa3649a30b`, SHA-256 закреплена в сборке как `261e78e32227d298f25c328aecd532a789d487d8073f97ba9b6aa6dbe41a2be3`. Отдельная проверка подписи не проводилась.
- `com.google.code.gson:gson:2.11.0`, Apache-2.0, 298435 байт — ранее проверенный локальный JAR, SHA-256 `57928d6e5a6edeb2abd3770a8f95ba44dce45f3b23b7a9dc2b309c581552a78b`. [Maven Central](https://central.sonatype.com/artifact/com.google.code.gson/gson/2.11.0)
- Стандартная библиотека локального компилятора Kotlin 2.3.10. Gradle не разрешает удалённые зависимости и версии автоматически.

## Изоляция MessagePack

`MessagePackAdapter` — единственная точка обращения к библиотеке. Входящий allowlist: `newDefaultUnpacker(byte[], int, int)`, `getTotalReadBytes`, `getNextFormat`, `unpackNil`, `unpackBoolean`, `unpackBigInteger`, `unpackDouble`, `unpackRawStringHeader`, `unpackBinaryHeader`, `unpackArrayHeader`, `unpackMapHeader`, `readPayload(byte[])` и закрытие через `Closeable`. Формат проверяется до вызова специализированного метода.

Проверка исходников 0.9.12 проследила создание входа на массиве, просмотр формата и чтение примитивов, чтение длин через `readNextLength8/16/32` и копирование в переданный массив. 32-битные размеры вне положительного диапазона `Int` отклоняются библиотекой. Размеры в диапазоне дополнительно проверяет адаптер. Эти пути не вызывают `unpackValue` и `skipValue`. Автоматическая проверка использует Kotlin-исходники и инструкции JVM из `javap`, проверяет изоляцию и список разрешённых вызовов распаковщика. [Распаковщик v0.9.12](https://github.com/msgpack/msgpack-java/blob/v0.9.12/msgpack-core/src/main/java/org/msgpack/core/MessageUnpacker.java) · [Фабрика ввода v0.9.12](https://github.com/msgpack/msgpack-java/blob/v0.9.12/msgpack-core/src/main/java/org/msgpack/core/MessagePack.java)

CVE-2026-90472 и CVE-2026-90473 остаются рисками зависимости. Компенсирующие меры — исключение соответствующих высокоуровневых путей, лимиты и синтетические проверки на границах политики Mica. Изоляция не является исправлением библиотеки или доказательством безопасности будущей версии. [Ограничение глубины](https://www.vulncheck.com/advisories/msgpack-java-through-0.9.12-stack-overflow-via-nested-arrays) · [Переполнение счётчика](https://github.com/advisories/GHSA-9vjp-f3jg-99pq)

## Сборка

Положите только проверенный JAR MessagePack в `build/deps/msgpack-core-0.9.12.jar`. Используйте установленный Gradle 8.11.1 и явный JDK 17. Из каталога модуля в PowerShell:

```powershell
$env:JAVA_HOME = $jdk
& $gradle --offline --no-daemon --gradle-user-home "$PWD/build/gradle-home" "-Dorg.gradle.java.home=$jdk" "-Pjdk17=$jdk" "-PkotlinHome=$kotlin" "-PgsonJar=$gson" assemble check
```

`coreJar` содержит классы Mica, а зависимости остаются отдельными. `check` запускает изоляцию, функциональные проверки и 4000 псевдослучайных входов с фиксированным seed и бюджетом 5 секунд между проверками итераций. Тесты работают с JVM heap cap 128 МиБ и печатают суммарные аллокации тестового потока, включая создание входных массивов и исключений.

До реального испытания нужны разрешённый сценарий доступа MAX, контракт форматов и кодов операций, подтверждённые TLS-узлы, документированный штатный вход и согласованные обязательные поля. Необходимость сжатия и его алгоритм нужно подтвердить отдельно. Android-сборка и совместимость с рабочим сервисом не проверены.

## Kolibri normalized replies

The Kotlin transport-facing frame starts with the same version, command, sequence and opcode. The final four header bytes are a big-endian payload size with no compression flag on this internal path. The normalized payload limit is 32 MiB. Normalized decoding allows up to 16,384 elements or map pairs per collection and 262,144 total values including keys. The existing 16-level depth, string and binary limits remain in effect.

Only normalized replies accept MessagePack integer map keys. Their decimal text becomes the Kotlin map key. A text key and integer key that normalize to the same value are rejected as duplicates. Ordinary Kotlin frame decoding and outbound serialization retain their stricter limits.
