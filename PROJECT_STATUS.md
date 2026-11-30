# Mica — состояние проекта

Обновлено 30 ноября 2026 года. Разделы предыдущих этапов сохранены как история.

Контрольная точка: `9dce1ed` — `Complete Mica Mobile authorization adapter stage 2.9`. Предыдущая: `096ac2e` — Web-адаптер. Артефакты сборки и тестовые ключи исключены из Git.

## Подтверждённые результаты

| Этап | Результат |
|---|---|
| DNS | Для TCP-соединения получен адрес |
| TCP | Установлено |
| TLS | Рукопожатие не завершилось. Категория `TLS`. Конкретное исключение существующая сборка не выводит |
| Прикладная сессия | Запрос не отправлялся |
| Номер, запрос кода, код и дополнительный пароль | До этих шагов клиент не дошёл |
| Пользовательский токен | Не получен |
| Закрытие | Локальное соединение закрыто, процесс завершился с кодом 1. Серверная пользовательская сессия не создавалась |

Выполнена одна подтверждённая попытка `--mobile --confirm-launch` с существующей сборкой в отдельной интерактивной консоли. Повторов, смены профиля и синхронизации не было. Секреты не вводились.

## Точка продолжения

Необходимость App-ID, дополнительных данных проверки клиента и сжатия не установлена. Строка CLI «Stopped at application session: TLS» неточно называет этап. Флаги `TCP=true; TLS=false` и категория `TLS` указывают на сбой до прикладного обмена. Для следующей согласованной проверки нужно различить причину TLS-ошибки безопасной диагностикой, сохраняя проверку сертификата и имени узла. Новый реальный запуск не согласован.

Результат предыдущего Web-испытания: TLS установлен, переход на WebSocket отклонён, прикладной обмен не начался. Результаты локальных проверок мобильного адаптера сохранены в отчёте этапа № 2.9. Полный набор тестов при первом мобильном испытании повторно не запускался.

## Этап 2.11 — подготовка нативного транспорта

Контрольная точка 2.9 сохранена. В third-party/kolibri находятся исходники 7ffa90e69204f6e07a38b0927ab62bf41b47bbe0, лицензии, изменения и Rust-тесты. Добавлены минимальный JNI и KolibriTransport. Kotlin-адаптер отдельно скомпилирован для JVM 17. Нативная сборка, загрузка DLL, интеграционные проверки и измерения ожидают согласования инструментов. Android отложен.

Одна диагностика существующего MobileTls на Temurin 17.0.16+8, без авторизации. Прямой TCP установлен. Сервер выбрал TLS 1.3 и предъявил *.oneme.ru (SAN совпадает), выданный Russian Trusted Sub CA, с промежуточным сертификатом от Russian Trusted Root CA. JSSE отклонил цепочку: CERTIFICATE_UNKNOWN, ValidatorException, SunCertPathBuilderException. В cacerts JDK проверенный корень не найден. Это установленная причина воспроизведённого отказа; прежняя сборка не сохранила вложенную ошибку. Корень с ресурса Госуслуг независимо проверен, SHA-256 DER D26D2D0231B7C39F92CC738512BA54103519E4405D68B5BD703E9788CA8ECF31 совпадает с ревизией Kolibri. Доверие не расширялось.

Для первого Windows-билда требуется согласовать rustup, Rust/Cargo x64 MSVC, MSVC v143 и Windows SDK с заголовками и import libraries. JDK 17, Android SDK, NDK, CMake и Ninja уже имеются. Кэши и target предложено разместить на D:. Следующая проверка полностью локальная. Пользовательская авторизация не запускалась.


## Этап 2.11 — сборка Windows и проверка интеграции

Установлены rustup 1.29.3, Rust/Cargo 1.100.1 x64 MSVC, VS Build Tools 2022 17.14.37906.3, MSVC 14.44.35207 и SDK 10.0.26100.0. Инструменты, Cargo и сборки размещены в <local-build-directory>, SDK — в стандартной Windows Kits. JDK/Android не переустанавливались.

Один TLS-пробник MobileTls завершился tcp=true tls=true, без прикладных запросов. Корень повторно скачан с https://gu-st.ru/content/lending/russian_trusted_root_ca_pem.crt, отпечаток совпал с зафиксированным выше, срок действия с 01.03.2022 до 27.02.2032 UTC. Только конфигурации фиксированного узла используют этот якорь. Хранилища ОС и JDK не изменялись.

Cargo.lock фиксирует 71 пакет реестра. Проверка версий через OSV на 30.11.2026 не вернула известных записей. Сборка и тесты выполнены офлайн после получения зависимостей. Релизная DLL — <cargo-target>/release/mica_kolibri.dll, 2 585 088 байт, SHA-256 87FEA6CC4EE231423C4D218800E620F14A133635626B236FCED9EFC3D2235BD2. Экспортирует только create/connect/send/receive/close. В активном коде проверен единственный путь открытия TCP через системный DNS, вывода тел пакетов в журнал нет. Захват трафика не проводился.

Успешно выполнены Gradle assemble/check, 4000 синтетических входов Kotlin, три нативных теста (границы, повреждение, ограничения и обратимость LZ4/Zstd), 1000 циклов создания/закрытия релизной DLL из JVM со старыми дескрипторами. Для сравнения применена отдельная DLL с тестовой точкой входа, доступной только для loopback. Для каждого транспорта — три TLS-соединения с локальным сервером, по 100 прогревочных и 1000 измеренных запросов/ответов с одинаковым кадром 11 байт. Все ответы совпали. Закрытие прервало ожидающее чтение и освободило соединение. Сервер работал в той же JVM. Медиана на 1000 обменов — Kotlin 129,87 мс, Kolibri 117,37 мс; пик рабочего набора всего процесса — 130 818 048 и 114 696 192 байта. Короткий локальный тест не характеризует длительную работу с MAX. Общий network-core JAR — 132 848 байт, для нативного режима дополнительно нужна DLL.

Объём файлов по измеренным каталогам с исключением повторных жёстких ссылок (байты): VS 1 754 940 266, rustup 626 135 156, Cargo bin 12 839 424, реестр Cargo 99 952 247, установщики 17 313 496, основная сборка 199 011 193, проверочная сборка 193 516 423. В SDK измерены versioned bin/include/lib — 1 418 036 026 байт. Общесистемные служебные каталоги установщика отдельно не атрибутированы.

Телефонный сценарий доступен с явным выбором --mobile --kolibri --confirm-launch и путём к релизной DLL. Прикладная сессия и корреляция остаются в Network/Exchange. Живое подключение Rust к MAX и серверное принятие профиля Mica не проверялись. Реальная авторизация и синхронизация не выполнялись.

## Этап 2.12 — одна реальная попытка через релизную Kolibri

Из контрольной точки 382e0d7 в отдельной интерактивной консоли запущен существующий клиент с --mobile --kolibri --confirm-launch. SHA-256 DLL совпал с контрольным значением этапа 2.11. Сборка не повторялась.

DLL загрузилась и клиент перешёл к открытию сессии. Итог CLI — «Stopped at application session: TRANSPORT», затем «Local connection closed.», код выхода 1. Прикладная сессия не открылась. Сборка объединяет ошибки нативного подключения и ряд ошибок последующего обмена в TRANSPORT. Она не выводит отдельные признаки TCP/TLS для Kolibri, исходный тип нативной ошибки или подтверждённую категорию серверного ответа. Определить, был ли доставлен запрос открытия сессии, невозможно.

Приглашения для номера, кода и пароля не появились. Запрос кода и проверка факторов не выполнялись, пользовательский токен не получен. Принятие профиля Mica и возможность входа без App-ID остаются непроверенными. Выполнено локальное закрытие, процесс завершён; серверная сессия не подтверждена. Повторов и синхронизации не было.

## Этап 2.13 — сравнительная диагностика sessionInit

По одной попытке к api2.oneme.ru:443 с одним и тем же MaxMobileContract (профиль Mica, идентификаторы отдельной сессии). В диагностическом entry point отсутствует вызов телефонной авторизации. Kotlin установил TCP/TLS, получил и сопоставил ответ на sessionInit, результат APPLICATION_REJECTED. Kolibri загрузил DLL, создал сессию, разрешил DNS, установил TCP, проверил сертификат и имя, завершил TLS, записал запрос. Получен полный заголовок и несжатое тело; MessagePack прошёл проверку. Ответ сопоставлен и классифицирован как APPLICATION_REJECTED. Затем при чтении следующего заголовка зафиксирован UnexpectedEof. Более конкретный мотив серверного отказа не установлен.

В предыдущем CLI network.failure имел приоритет над исключением открытия сессии. EOF после получения ответа мог скрывать прикладной отказ за TRANSPORT. Конкретное исключение исторического запуска восстановить невозможно. Исправлен приоритет CLI и уже полученного ответа относительно ошибки отправки. В JNI добавлен ограниченный снимок этапов и безопасных причин; содержимое сообщений и произвольные строки исключений в него не входят. Открытием управляет Network, корреляцией Exchange, Rust обрабатывает один wire-заголовок и отдаёт канонический кадр. Отправка, сборка начатого кадра и прикладной запрос ограничены 10 секундами; ожидание вызывающего потока 11 секунд. Тайм-аутов в испытаниях не наблюдалось. Политика доверия и профиль сохранены.

Успешно прошли 4 теста Rust, Gradle assemble/verifyMobile, включая отказ с немедленным закрытием, и три серии loopback TLS/JNI по 1000 измеренных обменов. Актуальная DLL — <cargo-target>/release/mica_kolibri.dll. Телефон не запрашивался, повторов не было. До подтверждения допустимых параметров sessionInit пользовательский вход остаётся заблокирован на прикладном уровне.

## Этап 2.14 — значение APPLICATION_REJECTED

Сверены KometTeam/kolibri 7ffa90e (session/manager.rs, transport/client.rs и dispatcher.rs, protocol/codec.rs) и junioraww/rumax 97541291b292971cc98a18bf57d5c7d0e1032add (src/lib.rs, models/common.rs, transport/mobile.rs). У MAX за этот этап ничего не запрашивалось.

Оба эталона отправляют запрос версии 10, cmd=0, opcode=6 с 10-байтовым заголовком big-endian (версия, команда, seq:u16, opcode:u16, флаг сжатия и 24-битная длина). Мобильное тело — карта MessagePack: deviceId и mt_instanceid — строки, clientSessionId — целое число, userAgent — вложенная карта. RuMax пишет исходящие несжатые кадры, Kolibri поддерживает исходящий LZ4. Признаков подтверждённой ошибки формирования кадра Mica нет.

RuMax принимает коррелированный ответ без ключа error; Kolibri проверяет команду OK, обрабатывает ERROR и извлекает строковый error. Дополнительные поля успешного ответа, например callsSeed, читаются при наличии. В Mica ранее категория APPLICATION_REJECTED объединяла cmd=2, cmd=3 и cmd=1 с любым присутствующим ключом error, в том числе MessagePack nil. Исторический cmd и форма error не записаны. Ни синтаксическая ошибка запроса, ни отказ в допуске независимого клиента из этих наблюдений не следуют.

Отличия запроса: RuMax в мобильном профиле может генерировать deviceId как 32 hex-символа; Mica использует строку UUID. Значение clientSessionId у RuMax в этом запросе равно 1, у Mica генерируется локально; тип совпадает. userAgent Mica содержит только deviceName. Эталоны передают также тип устройства, версии приложения и ОС, локаль, часовой пояс, экран, номер сборки и другие поля. Обязательность на стороне MAX не подтверждена. Достоверно можно передавать свою версию и номер сборки после их определения, а сведения об устройстве — только в пределах согласованных требований конфиденциальности. Не определено поддерживаемое значение типа независимого клиента. Запрос и профиль оставлены прежними.

Обработчик теперь сохраняет категорию NOT_FOUND, SERVER_ERROR или ERROR_IN_SUCCESS, отдельно помечает неоднозначный пустой признак ошибки как FORMAT и останавливается. Произвольный error, message и тело ответа не выводятся. Для распознанных литералов предусмотрен закрытый перечень. APP_ID_REQUIRED проверен только синтетическим тестом. В исследованных конструкторах sessionInit поля App-ID нет. Приоритетное продолжение — уточнить у MAX поддерживаемую схему sessionInit и условия допуска для независимого профиля. Исторические записи этапа 2.13 отражают классификацию тогдашней сборки.

## Этап 2.15 — диагностика с прежним профилем

Этап 2.14 сохранён в локальном коммите 56a4542. Выполнен один sessionInit через Kolibri. DLL и нативная сессия готовы. DNS, TCP, проверка сертификата, TLS и отправка запроса успешны. Получен ответ с корректным заголовком и несжатым MessagePack. При чтении следующего заголовка зафиксирован UnexpectedEof. Клиент сопоставил ответ с sessionInit и вывел APPLICATION_REJECTED, Session reply: SERVER_ERROR. Это соответствует команде 3. Ни один код из закрытого перечня не распознан. По диагностике нельзя различить отсутствующие поля, ошибку формата, несовместимость версии или ограничение допуска.

Профиль и сетевое ядро оставлены прежними. Неполнота userAgent не подтверждена. Версия и номер сборки для расширенного профиля не назначены. При дальнейшей разработке их следует брать из собственных метаданных сборки Mica. Верхнеуровневая структура и типы совпадают с эталонами по сверке этапа 2.14, обязательность дополнительных полей не установлена. В Kolibri arch и buildNumber условны, дополнительные поля RuMax также частично условны. Проверки сериализации и классификации этапа 2.14 прошли; текущий запуск дополнительно подтвердил декодирование и сопоставление реального ответа. Повторов и телефонной авторизации не было.

## Этап 2.16 — локальный виртуальный профиль

DeviceProfile создаёт два случайных UUID установки, сохраняет их в ~/.mica/device-profile.properties и перечитывает при следующем запуске. Для ручного редактирования закройте клиент и измените screen (1280x720 по умолчанию), language (ru) или timezone (UTC). Эти параметры проверяются при загрузке. Метаданные приложения Mica 0.2.16, сборка 216, отделены от версии протокола 10. Реальные аппаратные характеристики не собираются. Локально используется путь user.home для файла, а для sessionInit генерируется случайный целочисленный идентификатор сессии.

MobileTls и Kolibri через общий MaxMobileContract отправляют deviceId, mt_instanceid, clientSessionId и userAgent с deviceName=Mica. Web отправляет deviceId и userAgent с deviceName=Mica и deviceType=WEB. Поля экрана, языка, часового пояса, версии приложения и сборки хранятся локально или определены в коде. Их отправка ждёт подтверждения допустимой схемы независимого клиента.

Диагностика выдаёт категорию, известный безопасный код и форму ответа для любых значений error. Неизвестные коды отмечаются по форме без выдачи произвольного значения. Полные ответы не сохраняются. Проверка assemble, verifyMobile и verifyFirstLogin прошла. Проверены повторное чтение профиля, редактирование, сериализация, набор полей и диагностика. Живое подключение не запускалось. Сборка готова для отдельного диагностического испытания.

## Этап 2.17 — профиль в sessionInit

MobileTls и Kolibri сериализуют deviceId и mt_instanceid из двух UUID установки, clientSessionId из случайного целого числа текущей сессии и вложенный userAgent. Web сериализует deviceId из того же профиля и userAgent. В обоих режимах userAgent содержит deviceName=Mica, appVersion=0.2.16, buildNumber=216 (целое число) из метаданных приложения, а также locale, timezone и screen из локального редактируемого профиля. Web дополнительно передаёт deviceType=WEB в рамках существующего Web-контракта. В мобильном режиме тип клиента не заявляется. osVersion, arch, pushDeviceType, deviceLocale, показатели DPI и сведения подлинности не отправляются. Поля профиля экрана виртуальные. Поддержка сервером формата размеров без DPI и нового набора полей ещё не проверена.

Для следующего согласованного запуска используйте существующий classpath JVM, -Djava.library.path=<cargo-target>/release и главный класс mica.network.MobileSessionProbeKt с аргументами kolibri --confirm-launch --show-session-error в интерактивной консоли. Пробник выполняет только sessionInit. Дополнительный вывод читает строковый error или error.code, принимает короткий символический код из буквенных сегментов и даёт локальное описание по категории. Произвольные сообщения сервера, числовые значения, URL и исходный ответ скрыты. Фильтр формы не определяет смысл произвольного серверного идентификатора. Обычный журнал не содержит этого дополнительного значения.

Локальные проверки охватывают точный состав userAgent, сериализацию MessagePack и фильтрацию синтетических ошибок. Реального подключения на этапе не было.

## Этап 2.18 — испытание расширенного профиля

Выполнен один запуск mica.network.MobileSessionProbeKt kolibri --confirm-launch --show-session-error из сборки d050514 с существующим профилем. DLL и нативная сессия готовы. DNS, TCP, проверка сертификата, TLS и отправка sessionInit успешны. Ответ прочитан как несжатый MessagePack. Прикладная сессия не открылась. Результат APPLICATION_REJECTED, категория SERVER_ERROR, тело MAP, поле error типа TEXT, поле message присутствовало. Безопасный символический код из терминала — proto.payload.

Код указывает на категорию полезной нагрузки запроса, но конкретное поле и условие проверки неизвестны. Ответ не содержит распознанного требования App-ID. Пробник завершился штатно с кодом 0 после обработки отказа. Повторов, телефонной авторизации и записи полного ответа не было.

## Этап 2.19 — расширение мобильного профиля и результат

MobileTls и Kolibri отправляют deviceId, mt_instanceid (локальные UUID), clientSessionId (целое число на сессию) и userAgent. Поля userAgent: deviceName=Mica, appVersion=0.2.16, buildNumber=216 (целое), locale, deviceLocale, timezone, screen из локального профиля, osVersion и arch из технических свойств JVM. Для старых файлов deviceLocale наследует language. Мобильный deviceType отсутствует, поскольку допустимое значение для независимого JVM-клиента не подтверждено. pushDeviceType отсутствует, поскольку Mica не использует push-провайдер. Аппаратные идентификаторы не считывались. Транспорт и мобильный формат кадра сохранены.

Офлайн assemble и verifyMobile прошли, включая проверку карты и типов после сериализации. Один диагностический запуск через Kolibri установил TCP/TLS, проверил сертификат, отправил sessionInit и декодировал ответ. Сессия не открылась: APPLICATION_REJECTED, SERVER_ERROR, код proto.payload. Конкретное поле или условие проверки не раскрыто. Телефонная авторизация и повторные попытки не выполнялись.

## Этап 2.20 — локальная сверка sessionInit

Из сохранённой ревизии Kolibri 7ffa90e локально выполнены исходные build_handshake_payload, encode_value и encode_with_cmd. Синтетический эталон и Mica используют одинаковые UUID, seq=1, clientSessionId=513 и одинаковые значения всех общих полей. Производственный путь Mica формирует карту в Kotlin, затем существующий Rust-кодировщик применяет исходящее сжатие. Сравнение декодированных карт закреплено в verifyMobile.

Заголовки, hex: Kolibri 0a0000010006020000f1; Mica до JNI 0a00000100060000010c; Mica после исходящего Rust-кодировщика 0a0000010006020000d4. Первые шесть байт совпадают. В обоих сетевых кадрах флаг 2. Длины сжатого тела 241 и 212 байт соответственно, несжатого 299 и 268 байт. Отличаются порядок ключей и наличие deviceType/pushDeviceType. Значения и типы остальных полей в синтетическом сравнении совпали, включая строковые UUID, целые clientSessionId и buildNumber и вложенную карту userAgent.

В примере upstream deviceId и mt_instanceid являются произвольными строками, генерация UUID не навязывается сериализатором. Эталонный пример использует экран с двумя DPI, Android-значения ОС и ABI, тип клиента и push-провайдер. Рабочая Mica отправляет размеры без DPI, собственные метаданные и сведения JVM, два неподтверждённых поля опущены. headerUserAgent и isPwa у Kolibri условны и отсутствовали в обоих образцах. Обязательность полей сервером и причина proto.payload остаются неизвестными.

Подтверждённых дефектов двоичной сериализации нет. Кодировщик приложения оставлен прежним, прямое использование оригинальной функции потребовало бы переноса формирования карты и параметров профиля за JNI. Чтение системных свойств вынесено из DeviceProfile в JvmRuntime, который можно подставить в тестах. assemble, verifyMobile и verifyFirstLogin прошли. Подключений к MAX не было.

## Этап 2.21 — полный профиль для локальной сериализации

Редактируемый network-core/device-profile.loopback.properties содержит 14 полей для проверки, включая deviceType=TEST и pushDeviceType=TEST. Оба значения синтетические. Тест сопоставляет локальный запрос с полной картой оригинального Kolibri из этапа 2.20 и проверяет ту же карту после передачи существующему loopback TLS-серверу. Загрузчик рабочего профиля отклоняет файл со scope=loopback.

DeviceProfile формирует идентификатор прикладной сессии. При обычном запуске он случайный, в локальном образце задан числом 513. Рабочий файл по-прежнему хранит UUID установки и настройки. В него можно вручную добавить osVersion и arch, если известны допустимые значения. Код не читает os.name, os.version и os.arch. Свойство user.home используется только для поиска файла. Метаданные рабочего режима остаются собственными метаданными Mica.

Допустимые значения мобильных deviceType и pushDeviceType для независимого профиля неизвестны. У рабочей сборки отсутствует push-провайдер. Допустимость формата screen без DPI и вручную заданных osVersion и arch на MAX также не подтверждена. Рабочий режим не подставляет тестовые значения. Подключений к MAX на этом этапе не было.

Офлайн assemble, verifyMobile и verifyFirstLogin прошли.

## Этап 2.22 — локальная проверка Android-профиля

В device-profile.loopback.properties задан полный профиль ANDROID / Google Pixel 8 / Android 14 / arm64-v8a / xxhdpi 420dpi 1080x2400 / GCM / ru / ru / UTC / Mica 0.2.16 / 216. Добавлена проверка формата экрана с DPI. Синтетические идентификаторы принадлежат только тестовому файлу. UUID установки и генерация идентификатора сессии рабочего клиента сохранены. Эталон MessagePack пересчитан оригинальным сериализатором Kolibri.

Эти значения проверяются локально. Рабочий загрузчик по-прежнему отклоняет scope=loopback: текущий Windows-клиент не предоставляет заявленные Android/GCM-возможности. Допустимые параметры независимого профиля для MAX остаются неизвестными. Реальное подключение на этом этапе не выполнялось. Прикладная сессия, вход без App-ID, пользовательский токен и получение списка чатов не проверены.

Офлайн assemble и verifyMobile прошли. Локальный TLS-сервер подтвердил совпадение всех 14 полей с эталоном Kolibri.

## Этап 2.23 — диагностика ответа sessionInit

Терминальный режим показывает команду, opcode, отфильтрованный символический код, результат и количество дополнительных полей. Для message отображается локальное каноническое описание распознанных общих причин, например invalid payload, unsupported version или access denied. Неизвестный текст скрывается, значения дополнительных полей не выводятся. Обычный журнал не получает подробности терминального режима.

Профиль Pixel 8 / Android / GCM сохранён для loopback. Реальное подключение с имитацией этих заявленных возможностей из Windows после прежних отказов не выполнялось. Новых данных о TCP/TLS, коде и тексте ответа MAX нет. Поддерживаемый рабочим сервером независимый профиль Mica и готовность телефонной авторизации остаются неподтверждёнными.

Проверки assemble и verifyMobile прошли.

## Этап 2.23 — отдельное испытание действующего рабочего профиля

Из сборки b5b07ed выполнено одно подключение через Kolibri с действующим профилем Mica. DNS, TCP, проверка сертификата, TLS и отправка sessionInit прошли. Несжатый ответ MessagePack получен и обработан. Команда 3, opcode 6, категория SERVER_ERROR, код proto.payload, два дополнительных поля. Прикладная сессия не открылась.

Поле message присутствовало, но текущий фильтр вывел redacted. Это значит, что значение не совпало с одной из безопасных фраз диагностики. Содержимое поля и значения дополнительных полей не записывались. Определить по этому результату конкретное отсутствующее поле, неправильное значение, несовместимость версии или ограничение доступа невозможно. Повторов и телефонной авторизации не было. Профиль и код не изменялись.

## Диагностика sessionInit — конкретное поле

Сборка и verifyMobile прошли. Терминальная диагностика выводит исходный message после эвристического скрытия чувствительных значений и экранирования управляющих символов. Для дополнительных полей выводятся имя и тип, а для диагностических скаляров — очищенное значение. Полные ответы в файлы не записываются.

Одно подключение через Kolibri с существующим рабочим профилем. TCP, TLS и проверка сертификата прошли; ответ на sessionInit прочитан. Команда 3, opcode 6, SERVER_ERROR / proto.payload. Точный message: Field requirement failed: deviceType. Дополнительные поля localizedMessage и title имели тип Text, их кириллица не сохранилась в снимке консоли. Рабочий мобильный профиль не включает deviceType; ответ указывает на условие для этого поля, но не сообщает допустимое значение для независимого клиента. Сессия не открылась. Повторов и авторизации не было. Профиль и транспорт не менялись.

## Профиль DESKTOP — MAX открыл прикладную сессию

Рабочий мобильный профиль добавляет буквальное deviceType=DESKTOP. Постоянные UUID установки, случайный clientSessionId и остальные поля профиля сохранены. Диагностический пробник пишет расширенные строки в UTF-8. Для запуска под Windows консоль и средство чтения настроены на UTF-8. assemble и verifyMobile прошли. В успешном ответе ветка диагностики localizedMessage/title не исполнялась, поэтому эти поля на живом соединении не проверены.

Выполнен один диагностический запуск через существующую DLL Kolibri. DNS, TCP, проверка сертификата, TLS, отправка sessionInit и декодирование несжатого MessagePack успешны. Получен APPLICATION.OPEN, кода ошибки нет. Пробник закрыл соединение. Телефонная авторизация, токен и список чатов не проверялись.

Для отдельного согласованного ручного входа использовать существующую точку mica.network.MainKt с параметрами --mobile --kolibri --confirm-launch и JVM-параметром -Djava.library.path=<cargo-target>/release. Номер, код и дополнительный пароль вводятся в локальном терминале. Успешный sessionInit подтверждает открытие прикладной сессии без App-ID в данном запросе, но ещё не подтверждает авторизацию без App-ID.

## Этап 2.24 — одна попытка телефонной авторизации

Из сборки fa70d1b запущен интерактивный режим --mobile --kolibri --confirm-launch с ранее проверенным DESKTOP. TCP/TLS и sessionInit успешны. После приглашения ввести номер клиент сообщил Authorization result: DENIED. Приглашение ввести код или дополнительный пароль не появилось. Итог относится к запросу начала телефонной авторизации. Получение кода и пользовательского токена не подтверждено.

Существующая сборка сводит ответ телефонного запроса к DENIED и не передаёт исходные код, message, localizedMessage или title. Расширенная диагностика sessionInit на этот ответ не распространяется. Специальный допуск или проверка подлинности не подтверждены. Клиент закрыл локальное соединение и завершился с кодом 1. Повторных попыток не было. Профиль и транспорт не менялись. Данные ввода не записывались.

## Этап 2.25 — диагностика телефонного входа

Номер передаётся процессу локально через MICA_LOCAL_PHONE и показывается в интерактивной консоли. Запрос отправляется только после YES. Код подтверждения вводится видимой строкой, постоянный пароль остаётся скрытым. Телефонные ошибки выводятся в UTF-8 с командой, opcode, очищенными кодом и диагностическими полями. Из вывода удаляются известные значения текущего запроса и распознанные форматы секретов. Полные ответы не сохраняются. Номер в отслеживаемых файлах отсутствует.

Сборка и verifyMobile прошли. В единственной реальной попытке через DESKTOP/Kolibri TCP, TLS и sessionInit успешны. Клиент дошёл до подтверждения номера. Подтверждение и ответ на запрос кода не наблюдались. Консольный запуск завершён по лимиту 180 секунд с кодом 124; соединение освобождено при завершении процесса. Серверный отказ, получение кода и получение токена не зафиксированы. Повторного запуска не было.

Повтор этапа 2.25 по отдельному подтверждению. TCP/TLS и прикладная сессия открылись. После подтверждения номера MAX отклонил запрос начала авторизации: cmd=3, opcode=17, code=client.unsupported-version. message: Unsupported client version. localizedMessage и title: «Приложение устарело, пожалуйста, обновитесь». Причина, заявленная сервером, — неподдерживаемая версия клиента. Допустимая версия независимого Mica не сообщена. Код подтверждения не запрашивался у пользователя, токен не получен. Локальное соединение закрыто, код выхода 1. Дальнейших попыток не было.

## Этап 2.26 — совместимость версии клиента

MaxClientCompatibility отделяет версию бинарного кадра 10 и объявляемую пару appVersion/buildNumber от внутренних метаданных Mica. Пара на проводе сохранена 0.2.16/216: с ней DESKTOP открывает прикладную сессию, а начало телефонной авторизации отклоняется как client.unsupported-version.

В Kolibri 7ffa90e пара 26.20.2/6758 задаётся профилем примеров, а версия бинарного кадра отдельно равна 10. В RuMax 9754129 версия кадра также 10, а 26.42.0/6936 — одна из пар профиля, используемая в том числе как резервная. Примеры телефонного входа этих реализаций используют дополнительные данные проверки клиента, не реализованные в Mica. Совпадение структуры кадра, MessagePack и номера операции 17 не подтверждает эквивалентность сценария авторизации этим версиям.

Поддерживаемая MAX пара для независимого DESKTOP-профиля Mica не установлена. Требуется подтверждение принимаемых значений и условий телефонного входа для независимого клиента. Номер предыдущего испытания в репозиторий не добавлялся. Новых подключений и перебора версий не было.

Офлайн assemble, verifyMobile и verifyFirstLogin прошли.

## Этап 2.27 — MaxVersionProvider

Рабочий мобильный сценарий проверяет метаданные непосредственно перед телефонной авторизацией и повторно при client.unsupported-version. Провайдер читает только HTTPS-индексы официального DEB stable/main amd64, затем при недоступности — RPM EL9 x86_64. Данные телефона, UUID и токены к источникам не передаются. Фонового обновления, смены версии профиля и повторной отправки запроса нет.

Локальный ~/.mica/max-desktop-release.properties сохраняет платформу DESKTOP, обнаруженную версию, источник и время последней успешной проверки. Номер сборки в проверенных индексах не выделен, а подтверждённой версии телефонной совместимости Mica пока нет. Эти поля не подставляются. RuStore зафиксирован как отдельный источник для будущей Android-сборки, в DESKTOP-проверке не используется.

При проверке публичный DEB-индекс содержал max 26.42.0, 26.41.1 и 26.41.0. Это версии официальных релизов, а не доказательство совместимости Mica. Реального запроса авторизации и загрузки пакетов на текущем этапе не было.

Офлайн assemble и verifyMobile прошли, включая DEB, резервный RPM и независимый кэш.

## Этап 2.28 — проверка метаданных релиза

MaxVersionProvider прочитал официальный DEB stable/main индекс и обновил локальный кэш. Последний обнаруженный релиз MAX Desktop — 26.42.0. Номер сборки независимо не установлен. Метаданные подтверждают релиз официального пакета. Версия, принимаемая при телефонной авторизации независимого Mica, остаётся неподтверждённой.

После отказа client.unsupported-version замена объявляемой версии на версию официального клиента без подтверждённой совместимости означала бы попытку пройти серверный контроль версии через подмену значения. Поля Mica остались 0.2.16 и 216. В этом этапе sessionInit не отправлялся, запрос кода не выполнялся, нового ответа сервера авторизации нет.

## Этап 2.29 — выбор параметров совместимости

Пара ClientVersion отделена от внутренней версии Mica и сведений о публичном релизе. Перед телефонной авторизацией проверяется DEB, при недоступности — RPM, затем читается ограниченный локальный кэш. Сведения из кэша помечаются как ранее полученные; они не подтверждают совместимость. Один заранее сформированный DeviceProfile передаётся в Kotlin TLS или Kolibri JNI. При ошибке версии метаданные проверяются повторно, без повторной отправки запроса.

Поддерживаемая пара DESKTOP для телефонной авторизации не установлена; до её подтверждения этот режим завершает работу до соединения с MAX. Диагностический MobileSessionProbe сохраняет прежний профиль для проверки sessionInit. Добавлены локальные проверки чтения кэша, его независимости от параметров авторизации и сериализации синтетической пары. Полная сборка на Windows и интеграционные тесты ещё не выполнены. Реальных запросов авторизации не проводилось.

## Checkpoint 42 — persistent user session

The project owner reports successful live MAX trials for TCP/TLS, sessionInit, phone authorization, two-factor authentication, persistence across restarts, LOGIN (opcode 19), decoding the LOGIN reply, and replacement of the saved token with the renewed token. Tested profile: DESKTOP, appVersion 26.42.0, buildNumber 216. The compatibility cache still distinguishes release observations from explicitly confirmed configuration. No real-account trial was repeated during this checkpoint audit.

SessionStore loads the saved token after sessionInit and submits LOGIN. First sign-in saves the received token before LOGIN. A nonblank replacement from a successful LOGIN is stored using atomic replacement where supported. A refused restoration retains the saved token and closes the connection. Plaintext storage under the current user's .mica directory is temporary. There is no background refresh, OS-backed credential store, or explicit session reset. The current success check accepts a nonempty opcode-19 OK map without an error field, even if there is no replacement token. No end-to-end live reproducibility check was run as part of publication.

Native receive allows 16 MiB wire frames and up to 32 MiB decompressed payload, with bounded LZ4 and Zstd handling. Normalized JNI replies use a full u32 length. Kotlin accepts decimalized integer map keys on that path and rejects collisions after normalization. Standard outbound frames stay within 64 KiB. See the module documentation for exact container limits.

Next milestones: protected credential storage and explicit reset, then separate work on chat listing. Chat listing, history and sending messages are not implemented.

Checkpoint audit passed: Gradle assemble and check, including the isolated LOGIN/replacement test, 14 protocol groups and 4,000 synthetic inputs. Cargo passed four Rust tests. The loopback JNI DLL completed three series of 1,000 measured binary round trips and 1,000 native session lifecycle checks. Logs emitted opcode, command, sequence and outcome metadata. No live user session was loaded or modified during the audit.

## Stage 49 — audited chat and reconnect checkpoint

Stages 43–48 added chat listing, one additional page, full names, Saved Messages detection, message history, explicitly confirmed text send, live events, chat switching, group sender names, read handling and PING/reconnect. The owner reported the main flows working on MAX. Stage 49 tested with loopback and synthetic account data only.

Audit fixes: publish connection failure and state together; guarantee wire cleanup when exchange shutdown throws; skip cancelled Kolibri queued frames and wipe discarded buffers; cancel timed-out send waits; share numeric ID parsing and the LOGIN-to-console path; retain bounded incoming activity while chat history loads and suppress duplicates against the loaded history. Reconnect performs saved LOGIN on a new connection and never carries an outgoing message forward. Existing session-store tests were restored and all stage 43–48 checks are wired into verifyMobile.

Initial unread counters are still unknown where the response has no count. Sending a read mark is locally tested, with live confirmation pending. The console token is currently plaintext, console input may need Enter after an interruption, and file transfer is pending. Direct MAX access permission for independent clients is unconfirmed. No Android functionality or new product features were added in this audit.

Local checks passed: Gradle assemble/check for the active network and protocol modules (14 codec groups, 4,000 synthetic inputs), verifyPrototype for both earlier Kotlin prototypes, four tests in the adapted Rust crate, Windows release and loopback DLL builds, three series of 1,000 TLS/JNI round trips, and 1,000 native lifecycle checks. The unchanged upstream Rust reference crate was attempted offline but its dependency base64 was not cached. No account token was read or changed, and no request was made to MAX during testing.

## Stages 50–51 — Android scaffold

The separate android Gradle project builds a Russian Compose chat preview based on the supplied black-and-gold reference. It shares protocol-core and the JNI class with the console client. The APK includes arm64-v8a and x86_64. The repository exposes state through StateFlow, and the screen reflects demo startup and the actual offline state. The Android Keystore backend was exercised with synthetic data only. Live Android account transport and synchronization are pending.

Gradle debug and instrumentation APK builds passed. Two JVM cases and the synthetic JNI/Keystore instrumented scenario passed on Android 16 emulator-5554. The installed app reported JNI_SMOKE_OK with no AndroidRuntime crash in the checked process. APK 16 KiB zip alignment passed. Both native ABIs were independently rebuilt through the provided script. Console assemble/check passed. No MAX requests, token access or GitHub publication occurred.

## Stage 52 — Android authorization and session lifecycle

Android shares Network/Exchange, the Kolibri adapter, PhoneAuthorization, LOGIN and ChatList parsing with the console. Android owns its installation UUIDs and encrypted session store. The foreground Activity drives the connection and cancels pending interaction when it stops; socket and storage operations run on IO. No saved credential opens the phone form. An authorized and restored session is required before showing the real chat list. Android history and sending are pending. No real MAX session was used in automation.

Stage 52 verification: Android debug APK, JVM tests and emulator instrumentation passed. The synthetic flow covered phone, SMS, 2FA, LOGIN token replacement, reopening with session restoration, and local reset. Three authentication screens were captured before input. Console assemble/check passed. The Android profile has not been tested with a live MAX account.

## Android network diagnostics

Added MICA_NET for safe native connect stages, sessionInit and connection state, frame headers, phone/SMS/2FA phases and LOGIN result. Android and console use the same wire codec and authorization sequence. Their advertised profiles differ (ANDROID 0.2.16/216 versus DESKTOP 26.42.0/216). No profile change or live MAX retest was made.

Android unit and emulator tests passed. The instrumented scenario checked successful synthetic authorization and restored LOGIN, an explicit version refusal, a malformed protocol frame and a TCP failure. No synthetic phone number, SMS code, password, tokens or message markers appeared in MICA_NET. The APK was installed on emulator-5554 with adb install -r. Console assemble/check passed.

## Stage 52.4 — Android prototype checkpoint

The owner reported a successful live experiment using Kolibri: SMS delivery, 2FA, token storage, initial chat list, incoming server events, heartbeat and restoration after closing the app. This experiment used a DESKTOP profile. With ANDROID, the start-auth request had returned a temporary token without observable SMS delivery. The cause is open.

This checkpoint publishes the ANDROID profile and retains the existing version provider, profile version selection and build number. The Android prototype reuses the console protocol and authorization implementation, with Keystore-backed storage and foreground connection ownership. The offline test fixtures do not use a real account.

Publication checks passed offline for the ANDROID configuration: debug and instrumentation APK builds, five Android JVM tests, and the full network-core and protocol-core Gradle checks. The instrumentation runner was built for this checkpoint, with its earlier emulator run recorded above.

## Stage 53 — Android chat list

- 53.1: fetch one additional chat page when a marker is available, merge chat rows, and resolve missing dialog names.
- 53.2: parse and display last-message previews, timestamps and available unread counts.
- 53.3: load avatars over HTTPS from the allowed host, with memory and bounded app-private disk caches.
- 53.4: save local pins and their order, with drag reordering and a context menu.
- 53.5.1: handle new-message events for known chats, deduplicate them and update preview, time and ordering. Increment unread only when an incoming sender can be established. If the initial unread count is unknown, show the observed count as a lower bound. Live verification of list updates and counters is deferred.

The publication retains the ANDROID profile. Version selection, build number, local authorization and existing session data are outside this change. Offline debug APK assembly and nine Android unit tests passed, including four new-message event tests.
The existing network-core and protocol-core Gradle checks also passed offline.
