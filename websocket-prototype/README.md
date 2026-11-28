# Mica · WebSocket-прототип этапа 2.3

Независимый консольный прототип Kotlin для JDK 17. Клиент подключается только по WSS к числовому IPv4-адресу 127.0.0.1. Имитатор использует синтетические значения. WebSocket-рукопожатие, текстовые фрагменты, ping/pong и close обрабатываются на транспортном уровне. Прикладной журнал хранит только метаданные в пределах процесса.

## Сборка в PowerShell

Выполните из этого каталога. Используется проверенный локальный JAR Gson 2.11.0. Сборка сверяет его SHA-256 и не объявляет внешних репозиториев.

```powershell
$jdk = 'C:\Program Files\Eclipse Adoptium\jdk-17.0.16.8-hotspot'
$kotlin = 'C:\Program Files\Android\Android Studio\plugins\Kotlin\kotlinc'
$gradle = Get-ChildItem "$env:USERPROFILE/.gradle/wrapper/dists/gradle-8.11.1-bin" -Recurse -Filter gradle.bat |
    Select-Object -First 1 -ExpandProperty FullName
$gson = Get-ChildItem "$env:USERPROFILE/.gradle/caches/modules-2/files-2.1/com.google.code.gson/gson/2.11.0" -Recurse -Filter gson-2.11.0.jar |
    Select-Object -First 1 -ExpandProperty FullName
$env:JAVA_HOME = $jdk
./prepare-tls.ps1 -Jdk17 $jdk
& $gradle --offline --no-daemon --gradle-user-home "$PWD/build/gradle-home" "-Dorg.gradle.java.home=$jdk" "-Pjdk17=$jdk" "-PkotlinHome=$kotlin" "-PgsonJar=$gson" assemble verifyPrototype
```

Для ручной проверки после сборки в первой консоли запустите имитатор. Во второй запустите клиент с напечатанным портом. Нажмите Enter в консоли сервера после завершения клиента.

```powershell
$java = Join-Path $jdk 'bin/java.exe'
$cp = "build/classes/main;build/classes/test;$kotlin/lib/kotlin-stdlib.jar;$gson"
& $java -XX:-UsePerfData -cp $cp mica.ws.FixtureKt build/test-tls
# Во второй консоли задайте те же переменные и подставьте напечатанный порт.
& $java -XX:-UsePerfData -cp $cp mica.ws.MainKt $port build/test-tls/trust.p12
```

Тестовое доверие и закрытые ключи находятся в игнорируемом каталоге `build/test-tls`. Скрипт создаёт корректный IP SAN, недоверенный сертификат и отдельный доверенный сертификат с несовпадающим именем. Системное доверие не меняется.

## Границы протокола

Названия `ver`, `cmd`, `seq`, `opcode` и `payload` взяты из структуры сообщений [RuMax](https://github.com/junioraww/rumax/blob/97541291b292971cc98a18bf57d5c7d0e1032add/src/models/common.rs#L79-L98). На изученном коммите [Web-транспорт RuMax](https://github.com/junioraww/rumax/blob/97541291b292971cc98a18bf57d5c7d0e1032add/src/transport/web.rs#L34-L79) отправляет бинарные кадры и принимает бинарные кадры и текстовые ответы JSON. Двунаправленный текстовый JSON в этом прототипе — локальное тестовое решение.

Тестовая версия 1, команды, диапазон операций 900–908, правило события с `seq=0`, поля полезной нагрузки, состояния QR и восстановления определены для этого имитатора. QR представлен через callback отображения с синтетическим текстом. Имитатор выдаёт ожидание при первой проверке и подтверждение при второй. Восстановление моделируется в памяти, без хранения или передачи реального токена.

Строгий разбор Gson ограничен 64 КиБ UTF‑8 на сообщение, 12 уровнями вложенности от корня, 4096 кодовыми единицами UTF‑16 на строку, 128 значениями на массив и 128 полями на объект. Клиент допускает до 16 ожидающих запросов и 64 событий. После временной ошибки возможны до двух повторных соединений за срок жизни клиента. Незавершённые отправки завершаются ошибкой и не воспроизводятся. Проверки используют одиночные контрольные ping и ответы на ping сервера. Периодический heartbeat и контракт рабочего MAX в прототип не входят.
