# Mica, адаптация Kolibri

Источник — https://github.com/KometTeam/kolibri/tree/7ffa90e69204f6e07a38b0927ab62bf41b47bbe0/kolibri-net . В upstream/kolibri-net сохранён оригинал этой ревизии для сравнения. Cargo собирает только src. Оригинальные уведомления MIT и Apache-2.0 находятся рядом.

* codec.rs адаптирует формат и исходящий LZ4-кодировщик Kolibri. framing.rs проверяет заявленную длину до выделения памяти. compress.rs ограничивает размер результата, окно Zstd и класс блоков LZ4 Frame. packet.rs проверяет структуру MessagePack без построения дерева.
* JNI использует идентификатор сессии в ограниченном реестре и Arc на время вызова. Один получатель, один писатель, системный DNS, разрешён только api2.oneme.ru:443. Rustls использует Mozilla roots. Для фиксированного узла api2.oneme.ru:443 дополнительно включён проверенный Russian Trusted Root CA.
* Kotlin WireTransport выдаёт канонический несжатый кадр. Network и Exchange сохраняют единоличное управление открытием прикладной сессии, таймерами, корреляцией ответов и очередью событий. Собственный профиль задаёт MaxMobileContract. Вся сборка kolibri-kotlin, supervisor, media, calls, wiretap, отпечатки и внешние DNS-резолверы исключены.
* Отмена и закрытие используют один идемпотентный JNI-вызов. Один процессный runtime живёт до выхода JVM. Операции одной сессии удерживают сокет только до завершения или отмены. Фабрика не вызывается автоматически.

Сборка Windows выполняется из этого каталога командой cargo build --locked --release. Проверки Rust — cargo test --locked --release. Для локального сравнения собрать отдельную DLL с --features loopback-check --target-dir <loopback-target>. Только она экспортирует подключение к 127.0.0.1 с тестовым сертификатом. Обе сборки используют Cargo.lock. В тестовом classpath network-core запустить mica.network.KolibriChecksKt с каталогом тестовых сертификатов и аргументом kotlin или kolibri. Аргумент lifecycle запускает проверку релизной библиотеки.

Для будущего ручного испытания требуется обычный интерактивный терминал, JVM-параметр -Djava.library.path=<cargo-target>/release перед главным классом и параметры приложения --mobile --kolibri --confirm-launch. Kotlin-профиль Mica, формат ввода и остановка при отказе общие с прежним мобильным режимом.

## Receive limits and JNI normalization

Rust accepts incoming wire frames up to 16 MiB including the 10-byte header. Incoming wire length is still encoded in 24 bits. The outgoing cap remains 64 KiB. Decompressed payloads are bounded at 32 MiB. Raw LZ4 grows its output buffer within that cap, LZ4 frames support linked or independent standard blocks up to 4 MiB, and Zstd uses a maximum window log of 25.

The JNI receive method still returns a byte array. Its internal header now uses a full big-endian u32 length for the decompressed payload, with Kotlin selecting decodeNormalized only for Kolibri. Incoming validation allows 16,384 entries per container and 262,144 total values, while depth and outgoing validation limits are preserved. Integer-key normalization occurs in the Kotlin decoder.
