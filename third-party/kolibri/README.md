# Mica, адаптация Kolibri

Источник — https://github.com/KometTeam/kolibri/tree/7ffa90e69204f6e07a38b0927ab62bf41b47bbe0/kolibri-net . В upstream/kolibri-net сохранён оригинал этой ревизии для сравнения. Cargo собирает только src. Оригинальные уведомления MIT и Apache-2.0 находятся рядом.

* codec.rs адаптирует формат и исходящий LZ4-кодировщик Kolibri. framing.rs проверяет заявленную длину до выделения памяти. compress.rs ограничивает размер результата, окно Zstd и класс блоков LZ4 Frame. packet.rs проверяет структуру MessagePack без построения дерева.
* JNI использует идентификатор сессии в ограниченном реестре и Arc на время вызова. Один получатель, один писатель, системный DNS, разрешён только api2.oneme.ru:443. Rustls использует Mozilla roots. Для фиксированного узла api2.oneme.ru:443 дополнительно включён проверенный Russian Trusted Root CA.
* Kotlin WireTransport выдаёт канонический несжатый кадр. Network и Exchange сохраняют единоличное управление открытием прикладной сессии, таймерами, корреляцией ответов и очередью событий. Собственный профиль задаёт MaxMobileContract. Вся сборка kolibri-kotlin, supervisor, media, calls, wiretap, отпечатки и внешние DNS-резолверы исключены.
* Отмена и закрытие используют один идемпотентный JNI-вызов. Один процессный runtime живёт до выхода JVM. Операции одной сессии удерживают сокет только до завершения или отмены. Фабрика не вызывается автоматически.

Сборка Windows выполняется из этого каталога командой cargo build --locked --release. Проверки Rust — cargo test --locked --release. Для локального сравнения собрать отдельную DLL с --features loopback-check --target-dir D:/MicaBuild/loopback-target. Только она экспортирует подключение к 127.0.0.1 с тестовым сертификатом. Обе сборки используют Cargo.lock. В тестовом classpath network-core запустить mica.network.KolibriChecksKt с каталогом тестовых сертификатов и аргументом kotlin или kolibri. Аргумент lifecycle запускает проверку релизной библиотеки.

Для будущего ручного испытания требуется обычный интерактивный терминал, JVM-параметр -Djava.library.path=D:/MicaBuild/target/release перед главным классом и параметры приложения --mobile --kolibri --confirm-launch. Kotlin-профиль Mica, формат ввода и остановка при отказе общие с прежним мобильным режимом.
