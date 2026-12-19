# Проверка логики интерфейса без APK

Из корня проекта в Bash на Linux, macOS или в WSL:

```bash
./android/test-ui-core.sh                            # Все включённые группы
./android/test-ui-core.sh --list                     # Названия групп
./android/test-ui-core.sh --check                    # Проверка Java, JAR и исходников без запуска
./android/test-ui-core.sh PollDraft PendingPollVote    # Только модели опросов
```

Для прогона нужен JDK 17 или новее (`java` в PATH или `JAVA_HOME`). Android SDK, Gradle, эмулятор и пользовательский аккаунт не нужны. Скрипт компилирует указанные Kotlin-файлы во временный каталог, запускает JUnit и возвращает ненулевой код при сбое компиляции или тестов. Он не подключается к сети и не меняет проект.

**Зависимости.** Скрипт читает готовые JAR из стандартных кешей Maven (`~/.m2/repository`) и Gradle (`${GRADLE_USER_HOME:-~/.gradle}/caches/modules-2/files-2.1`). Если чего-то нет, он перечисляет все недостающие артефакты и останавливается. Можно вместо кешей указать абсолютный путь к подготовленной папке с JAR:

```bash
MIMP_JVM_LIBS=/absolute/path/to/jars ./android/test-ui-core.sh --check
```

В такой папке нужны следующие файлы (без подкаталогов):

- `kotlin-compiler-embeddable-2.1.21.jar`, `kotlin-stdlib-2.1.21.jar`, `kotlin-script-runtime-2.1.21.jar`, `kotlin-daemon-embeddable-2.1.21.jar`;
- `kotlin-reflect-1.6.10.jar`, `kotlinx-coroutines-core-jvm-1.8.0.jar`, `trove4j-1.0.20200330.jar`, `annotations-13.0.jar`;
- `junit-4.13.2.jar`, `hamcrest-core-1.3.jar`.

Это **не полный набор тестов Mimp**. Проверяется только перечисленная в `--list` логика на JVM: например, порядок закрепов, выбор вложений, состояние опроса или перемотки. Реальные жесты, TalkBack, Compose, системный выбор файлов и воспроизведение звука нужно проверять отдельно на Android.
