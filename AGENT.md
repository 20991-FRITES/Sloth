# AGENT.md

Guidance for AI coding agents working in **Sloth** (`dev.frozenmilk.sinister:Sloth`), a hot code reload library and [Sinister](https://docs.dairy.foundation/Sinister/overview) runtime for FTC Android robot controllers.

## Repository Layout

This repository contains **two independent Gradle builds** (both on Gradle `9.1.0`, neither included in the other's `settings.gradle.kts`):

1. **Root — Android library (`dev.frozenmilk.sinister:Sloth`)**
   - `build.gradle.kts`: Uses Dairy plugins (`dev.frozenmilk.android-library`, `publish`, `doc`, `build-meta-data`), `compileOnly` FTC SDK artifacts, and `api("dev.frozenmilk:Sinister:2.3.0")`.
   - `src/main/kotlin/dev/frozenmilk/sinister/`: Runtime, classloaders, SDK shims/scanners, and Sinister configuration delegates.
2. **`Load/` — Gradle plugin (`dev.frozenmilk:Load`, plugin ID `dev.frozenmilk.sinister.sloth.load`)**
   - `Load/build.gradle.kts`: Kotlin JVM (`jvmToolchain(17)`, `-Xreturn-value-checker=full`, `JvmDefaultMode.NO_COMPATIBILITY`), AGP `8.13.2`.
   - `Load/src/main/kotlin/dev/frozenmilk/sinister/sloth/`: Build and ADB deployment tasks (`DexSloth`, `AssembleSloth`, `DeploySloth`, `RemoveRemoteSloth`, `AutoConnect`, `LoadSettings`, `Load`).

Publishing uses `dev.frozenmilk.publish` from `https://repo.dairy.foundation/releases`. `Load/` points `dairyPublishing.gitDir` to `file("..")`.

## Build & Verification Commands

Neither project currently has a `src/test` directory. Both enable Gradle build cache and configuration cache (`gradle.properties`).

```bash
# Root Android library
./gradlew assembleRelease        # compile & package AAR
./gradlew dokkaHtml              # generate Dokka docs (if modifying public KDoc)

# Load Gradle plugin
cd Load && ./gradlew build       # compile & verify plugin JAR
```

Do not assume a single root `./gradlew` invocation builds `Load/`. Always run `Load/` tasks from `Load/` (or with `-p Load`).

## Architecture & Inner Workings

### 1. Boot & Scanning Lifecycle (`SinisterImpl.kt`)
- Entry point: `SinisterImpl.onCreate(context)` (annotated with `@org.firstinspires.ftc.ftccommon.external.OnCreate`), guarded by `@Volatile run` and `synchronized(this)`.
- `selfBoot(DexFile(context.packageCodePath))`:
  1. Enumerates APK classes matching `FullSearch`. Any class inheriting `@Pinned` is pinned in `RootClassLoader`.
  2. Splits classes into `rootClasses` (pinned or outside `org.firstinspires.ftc.teamcode`) and `ignoredClasses` (non-pinned teamcode classes).
  3. Runs `ConfigurableScanner` first to wire up `Configuration<T>` delegates (`OnBotLogger`, `OnBotWarn`, `OnBotNotifier`, `OnBotLoadEventHandler`).
  4. Loads classes annotated with `@Preload` (initializing their companion/object `init` blocks).
  5. Collects all `Scanner` instances from preloaded classes and executes them in DAG topological order (`emitGraph { it.loadAdjacencyRule }`).
- Uses `RobotLog` directly inside `SinisterImpl` because `Logger` may not be configured yet during early boot.
- Keeps `AppAliveNotifier` pinged every 5s during boot/load/unload so the FTC watchdog does not kill the process.

### 2. Classloader Isolation (`loaders/`)
- `RootClassLoader`: Wraps the app classloader. Serves pinned classes first, and throws `ClassNotFoundException` for non-pinned `org.firstinspires.ftc.teamcode` classes and any exact class names registered from `assets/sloth_teamcode_classes.txt` (or hot-reloaded jars) so they are never accidentally resolved from the APK classloader.
- `SlothClassLoader`: `PathClassLoader` over a DEX jar with `RootClassLoader` as parent. Each hot reload creates a fresh `SlothClassLoader` whose `classSet` tracks the classes inside that jar.

### 3. Hot-Reload Pipeline
**Build & deploy side (`Load/` plugin):**
- `generateSlothClassList<Variant>` (`GenerateSlothClassList`): Scans `ScopedArtifacts.Scope.PROJECT` / `ScopedArtifact.CLASSES` directories (excluding jars) and writes `sloth_teamcode_classes.txt` as a generated Android asset so the runtime knows all `TeamCode` classes regardless of package.
- `dexSloth` (`Jar` task): Packages `dexBuilderDebug` outputs (excluding `*.jar`) into `build/libs/sloth_intermediate.jar`.
- `assembleSloth`: Runs R8 `D8` in `CompilationMode.RELEASE` with `OutputMode.DexIndexed` to produce `build/libs/to_load.jar`.
- `deploySloth`: Uses `AutoConnect` (`NEVER`, `MAINTAIN` [default], `ALWAYS`) to connect to `LoadSettings.address` (`192.168.43.1`), pushes `to_load.jar` via ADB to `/storage/emulated/0/FIRST/dairy/sloth/<System.nanoTime()>.jar`, and waits for the lock file to clear.
- `removeSlothRemote`: Cleans `/storage/emulated/0/FIRST/dairy/sloth/*`. Hooked via `dependsOn` onto `installDebug` and `installRelease` in `project.afterEvaluate`.

**Device runtime side (`SlothTeamCodeLoader.kt`, `OnBotLoadEventHandler.kt`):**
- On boot, `SlothTeamCodeLoader` compares the APK's MD5 hash against `dairy/sloth/hash` and compares jar `lastModified()` against `packageInfo.lastUpdateTime`. Stale jars are deleted.
- Watches `/storage/emulated/0/FIRST/dairy/sloth` via `RecursiveFileObserver` for newly created `.jar` files (and recreates the watcher on `IN_Q_OVERFLOW`).
- Calls `SinisterImpl.stageLoad(...)`, attaching `beforeRelease` to unload the prior `LoadEvent` and `afterCancel`/`afterUnload` to delete the jar file.
- `OnBotLoadEventHandler` replaces `RegisteredOpModes.DEFAULT_OP_MODE_METADATA` with a custom `DefaultOpMode` subclass (`OpMode`). Once the robot finishes starting, staged `LoadEvent`s are queued and released only while the default (idle) OpMode is running, preventing mid-OpMode code swaps.

### 4. SDK Shims & Scanners (`src/main/kotlin/dev/frozenmilk/sinister/sdk/`)
Sloth disables the FTC SDK's built-in class scanning and replaces it with Sinister `Scanner`s that support both loading and unloading:
- **`SDKClassFilterRemover`** (`@Preload`): Replaces `ClassManager.filters` with `FalseEmptySet` so the SDK stops running its own filters.
- **`opmodes/SinisterRegisteredOpModes`** (`@Preload`): Replaces `RegisteredOpModes`'s singleton `theInstance` via reflection and adds a `opModeSuppliers` map. Ignores `AnnotatedOpModeClassFilter` inside `registerAllOpModes`.
- **`opmodes/AnnotatedOpModeScanner`**: Scans `@TeleOp`, `@Autonomous`, `@Utility` (SDK 11.2.0+), handles `@Disabled`, conflicting annotations, and built-in package suffixes.
- **`opmodes/BlocksOpModeRegistrar`** & **`BlocksOpModeMonitor`** (`@Preload`): Watches `AppUtil.BLOCK_OPMODES_DIR` and re-registers enabled Blocks OpModes.
- **`BlocksClassScanner`**: Feeds `BlocksClassFilter.filterClass(cls)` and removes entries from its mirrored internal maps on unload. Guards `enumClassesByEnclosingClass` for SDK < 10.2.0.
- **`ConfigurationTypeScanner`**: Mirrors `ConfigurationTypeManager` internals, tracks `UserConfigurationType`s per `ClassLoader`, sends updates, and rebuilds `HardwareMap` inside `onCreateEventLoop`. Guards `DevicesProperties`/`ServoTypes` for SDK < 10.3.0.
- **`RobotConfigResScanner`**: Scans `R$xml` fields for `Robot` XML configs/templates and supplies them to `RobotConfigFileManager`.
- **`apphooks/`** (`OnCreate`, `OnCreateEventLoop`, `OnCreateMenu`, `OnDestroy`, `WebHandlerRegistrar`): Each replaces its corresponding `AnnotatedHooksClassFilter` set with `FalseSingletonSet` pointing to a private `CALLSITE`, then dispatches both Sinister functional-interface hooks and legacy SDK-annotated static methods in dependency-graph order.
- **`apphooks/SDKOpModeRegistrar`** & **`SinisterOpModeRegistrarScanner`**: Support legacy `@OpModeRegistrar` methods and Sinister's preferred `SinisterOpModeRegistrar` interface.

### 5. Sinister `util/` Implementations
- `OnBotLogger` / `OnBotLoggerImpl`: Bridges `Logger` to `RobotLog`.
- `OnBotWarn` / `OnBotWarnImpl`: Registers `WarnImpl` as a `GlobalWarningSource` (silent).
- `OnBotNotifier`: Displays `Notifier.notify` messages as toasts on `UILocation.BOTH`.
- `PreLoadEOCV` (`@Preload`): Calls `System.loadLibrary("EasyOpenCV")`.

## Conventions & Patterns

- **Reflection & internal SDK shims**: Prefer `MirroredCell` (from Sinister/Dairy utils) for mirrored SDK fields, and `FalseEmptySet` / `FalseSingletonSet` when preventing the SDK from mutating replaced collections.
- **SDK version compatibility**: Guard newer SDK annotations/fields with `try/catch` (`ClassNotFoundException`/`NoClassDefFoundError`/`Throwable`) and log a fallback message at verbose level (see `BlocksClassScanner.kt` and `ConfigurationTypeScanner.kt`).
- **Scanner ordering**: Declare `loadAdjacencyRule` and `unloadAdjacencyRule` explicitly on every `Scanner` (usually `Scanner.INDEPENDENT`, or `dependsOn(...)` as in `SinisterOpModeRegistrarScanner`). Track registered state per `ClassLoader` so `afterUnload(loader)` cleanly reverses `beforeScan`/`scan`.
- **Annotation markers**: Use `@Preload` for objects that must initialize at boot (watchers, shims, scanners), and `@Pinned` on hook interfaces/base classes that must stay on `RootClassLoader`.
- **Plugin compiler strictness**: In `Load/`, `-Xreturn-value-checker=full` is enabled — do not discard return values silently.

## Known Quirks & Gotchas

Be aware of these existing behaviors in the codebase before modifying related code:

- **OnBotJava / External Libraries**: `OnBotJavaLoader.kt` and `ExternalLibrariesLoader.kt` exist in-tree, but `README.md` documents them as incompatible/crashing in 0.3.2 when files are present on the hub.
- **Non-hot-reloadable changes**: Changing external libraries, classes outside `TeamCode`, or `@Pinned` annotations requires a full APK install (`installDebug`/`installRelease`), not `deploySloth`.
- **Metadata**: `SlothBuildMetaData` is generated by `dev.frozenmilk.build-meta-data` from `build.gradle.kts` (`meta { ... }`); do not hand-edit generated files under `build/`.
