# Mica · локальный сетевой прототип

Прототип использует синтетические данные и TLS поверх IPv4 loopback. Тестовый протокол с собственным бинарным форматом не предназначен для подключения к MAX.

## Сборка и запуск

Требуются локальные Gradle 8.11.1, Temurin JDK 17 и комплект kotlinc 2.3.10 из Android Studio. Из каталога прототипа в PowerShell выполните команды, указав пути к установленным инструментам.

```powershell
$jdk = 'C:\Program Files\Eclipse Adoptium\jdk-17.0.16.8-hotspot'
$kotlin = 'C:\Program Files\Android\Android Studio\plugins\Kotlin\kotlinc'
$gradle = Get-ChildItem "$env:USERPROFILE\.gradle\wrapper\dists\gradle-8.11.1-bin" -Filter gradle.bat -File -Recurse |
    Select-Object -First 1 -ExpandProperty FullName
./prepare-tls.ps1 -Jdk17 $jdk
$env:JAVA_HOME = $jdk
& $gradle --offline --no-daemon --gradle-user-home "$PWD/build/gradle-home" "-Dorg.gradle.java.home=$jdk" "-Pjdk17=$jdk" "-PkotlinHome=$kotlin" assemble verifyPrototype benchmarkPrototype
```

Сертификаты и ключи генерируются в `build/test-tls`. Пароль тестовых хранилищ `changeit` задан только для локальных фикстур. Системное хранилище Windows не используется для доверия к тестовому серверу.

Для ручного запуска используйте следующие команды в двух консолях. Сервер печатает назначенный порт и ждёт Enter для остановки.

```powershell
$java = Join-Path $jdk 'bin/java.exe'
$classpath = "build/classes/main;build/classes/test;$kotlin/lib/kotlin-stdlib.jar"
& $java -XX:-UsePerfData -cp $classpath app.mica.prototype.LoopbackServerKt build/test-tls
# Во второй консоли подставьте порт из строки Loopback port.
& $java -XX:-UsePerfData -cp $classpath app.mica.prototype.MainKt $port build/test-tls/trust.p12
```

## Тестовый формат и лимиты

Заголовок занимает 16 байт. Поля в порядке передачи: сигнатура MICA, версия, тип, операция, флаги, ID и длина полезной нагрузки. Многобайтовые значения используют big-endian. Строка передаётся в строгом UTF-8. Сжатие запрещено. 64 КиБ включают заголовок и строку.

Ожидающих запросов не больше 16, очередь событий вмещает 64 записи. После временного сбоя допускается до двух повторных соединений за срок жизни клиента. Ожидающие запросы завершаются ошибкой. Приложение само принимает решение о дальнейших действиях при неопределённом результате отправки.

`verifyPrototype` запускает автоматические проверки, `benchmarkPrototype` измеряет клиент и имитатор в одной JVM. Бенчмарк делает 640 прогревочных запросов и три серии по 3200 запросов с 16 запросами в группе и полезной нагрузкой 256 байт. Значения CPU относятся к процессу, задержка измеряется от вызова клиента до завершения запроса. Память измеряется JVM. Результаты на Android требуют отдельного измерения.
