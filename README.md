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

The Windows console build and loopback tests are available. The `DESKTOP` profile has opened a real MAX application session. The phone authorization request returned `client.unsupported-version`, so user login and chat listing remain unverified. Android integration is outside the current build. [Development history](PROJECT_STATUS.md)

## Third-party components

The Kolibri adaptation is based on revision `7ffa90e69204f6e07a38b0927ab62bf41b47bbe0`. The vendored source retains its [MIT](third-party/kolibri/LICENSE-MIT) and [Apache-2.0](third-party/kolibri/LICENSE-APACHE) license texts. Gradle module documentation identifies upstream JVM dependencies, and [Cargo.lock](third-party/kolibri/Cargo.lock) records Rust dependency versions. The public trust anchor and its source are documented in [PROJECT_STATUS.md](PROJECT_STATUS.md).
