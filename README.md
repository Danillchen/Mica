# Mica

Lightweight independent MAX messenger client.

Mica is an experimental Kotlin/JVM console client. It uses a bounded MessagePack codec and an optional Rust/JNI transport adapted from Kolibri. The current development and test environment is Windows x64 with JDK 17.

## Project layout

| Module | Purpose |
| --- | --- |
| [protocol-core](protocol-core/) | Validated packet codec, request correlation and bounded event queues |
| [network-core](network-core/) | Session management, JDK TLS and WebSocket adapters, Kolibri JNI adapter, local QR display and authorization diagnostics |
| [third-party/kolibri](third-party/kolibri/) | Adapted Rust transport, original reference sources and upstream license notices |
| [local-prototype](local-prototype/) and [websocket-prototype](websocket-prototype/) | Earlier loopback prototypes and TLS fixtures |
| [diagnostics](diagnostics/) | Standalone local diagnostic entry points |

The desktop release metadata provider reads public package indexes on demand and records observations separately from the client version used in session requests.

## Build and run locally

Use JDK 17, Gradle 8.11.1 and Kotlin 2.3.10. Download the following JARs from Maven Central before running the offline build.

- [MessagePack Core 0.9.12](https://repo.maven.apache.org/maven2/org/msgpack/msgpack-core/0.9.12/) goes in `protocol-core/build/deps/msgpack-core-0.9.12.jar`.
- [ZXing Core 3.5.4](https://repo.maven.apache.org/maven2/com/google/zxing/core/3.5.4/) goes in `network-core/build/deps/zxing-core-3.5.4.jar`.
- [Gson 2.11.0](https://repo.maven.apache.org/maven2/com/google/code/gson/gson/2.11.0/) is supplied to Gradle by absolute path.

From the repository root, set PowerShell variables `$jdk`, `$gradle`, `$kotlin`, and `$gson` to the JDK directory, Gradle launcher, Kotlin compiler directory, and Gson JAR respectively.

```powershell
$env:JAVA_HOME = $jdk
./websocket-prototype/prepare-tls.ps1 -Jdk17 $jdk
& $gradle -p network-core --offline --no-daemon "-Pjdk17=$jdk" "-PkotlinHome=$kotlin" "-PgsonJar=$gson" assemble check
& $gradle -p network-core --offline --no-daemon "-Pjdk17=$jdk" "-PkotlinHome=$kotlin" "-PgsonJar=$gson" demoNetwork
```

`demoNetwork` runs a local TLS fixture. It uses synthetic authorization data and can display a test QR code on a graphical desktop.

To compile the native Windows transport, use stable Rust/Cargo for `x86_64-pc-windows-msvc`, the MSVC C++ Build Tools and Windows SDK.

```powershell
cargo test --locked --manifest-path third-party/kolibri/Cargo.toml
cargo build --locked --release --manifest-path third-party/kolibri/Cargo.toml
```

The native library is under the Cargo release output directory. See the [network module documentation](network-core/README.md) and [Kolibri integration notes](third-party/kolibri/README.md) for classpaths and local JNI tests.

## Development status

The Windows console supports phone sign-in with two-factor authentication, persistent LOGIN, token replacement, chat selection, one bounded additional chat page, history, text sending, live messages, and read-state handling. Reconnect creates a fresh connection and restores the saved session. The console asks for confirmation for each message and never replays it on reconnect. The project owner verified the main flows on MAX. The checkpoint audit uses synthetic data. [Development history](PROJECT_STATUS.md)

### Persistent session

The interactive Kolibri command is `mica.network.MainKt --mobile --kolibri --confirm-launch`. Use the classpath in the network README and set `-Djava.library.path` to the directory containing the release DLL. Keep the same installation profile between runs.

After successful phone sign-in, Mica saves the token and issues LOGIN (opcode 19). Later runs attempt LOGIN with the saved token first. If MAX returns a different nonblank token, Mica replaces the file. A rejected restoration retains the existing token and ends the run. Renewal happens during LOGIN, with no background refresh.

The token is stored as plaintext in `%USERPROFILE%\.mica\session.token` as a temporary console-stage design. Treat it as a credential. The next session milestone is protected credential storage and explicit session reset.

### Chat console and limitations

The interactive Kolibri command uses the saved session when available. Select a chat by number to display up to 20 recent messages. Enter text and confirm with YES to send. Enter /read to request a read mark, or press Enter to go back. Live messages and sender names are displayed in the local terminal. File transfer is pending.

The initial unread count may be unknown. The outgoing read request has only been checked locally. After a disconnect, press Enter to unblock the console. Reconnect makes at most three attempts with delays of 2, 5, and 10 seconds. If a send is unconfirmed, inspect history before deciding whether to send it again. MAX permission for direct access by an independent client remains unconfirmed.

## Third-party components

The Kolibri adaptation is based on revision `7ffa90e69204f6e07a38b0927ab62bf41b47bbe0`. The vendored source retains its [MIT](third-party/kolibri/LICENSE-MIT) and [Apache-2.0](third-party/kolibri/LICENSE-APACHE) license texts. Gradle module documentation identifies upstream JVM dependencies, and [Cargo.lock](third-party/kolibri/Cargo.lock) records Rust dependency versions. The public trust anchor and its source are documented in [PROJECT_STATUS.md](PROJECT_STATUS.md).

## Android preview

Stages 50–51 add a separate, offline Compose application. See [Android build and architecture](android/README.md) for local tooling, emulator checks and current limitations.

### Android prototype checkpoint

The Android app reuses Kolibri/JNI and the shared authorization and LOGIN code. It keeps credentials in an Android Keystore-backed store and loads the initial chat list after restoring a session. The project owner verified the complete session lifecycle in an experimental run. The published Android profile uses ANDROID. SMS delivery and end-to-end sign-in with that profile remain unresolved. See the Android build guide and offline checks. [Android guide](android/README.md)

### Android chat list checkpoint

The Android list loads an additional page when a pagination marker is available and resolves missing dialog names. It shows last-message previews, timestamps, unread counts when available, avatars with local caches, and persistent local pins with drag reordering and a context menu. The new-message handler updates known chats and filters duplicate or stale events. Live verification of list updates and unread counts is pending.
