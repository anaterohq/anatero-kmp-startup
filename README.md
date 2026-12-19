# anatero-kmp-startup

[![Maven Central](https://img.shields.io/maven-central/v/com.anatero.kmp/startup?label=Maven%20Central)](https://central.sonatype.com/artifact/com.anatero.kmp/startup)
[![CI](https://github.com/anaterohq/anatero-kmp-startup/actions/workflows/ci.yml/badge.svg)](https://github.com/anaterohq/anatero-kmp-startup/actions/workflows/ci.yml)
[![Kotlin](https://img.shields.io/badge/dynamic/toml?url=https://raw.githubusercontent.com/anaterohq/anatero-gradle-plugins/main/gradle/libs.versions.toml&query=%24.versions.kotlin&label=Kotlin&logo=kotlin&color=7F52FF)](https://kotlinlang.org)
[![Platforms](https://img.shields.io/badge/platforms-android%2024%2B%20%7C%20iOS%20%7C%20JVM%20%7C%20wasm-lightgrey)](#install)
[![API reference](https://javadoc.io/badge2/com.anatero.kmp/startup/API%20reference.svg)](https://javadoc.io/doc/com.anatero.kmp/startup)
[![License](https://img.shields.io/badge/license-Apache%202.0-blue)](LICENSE)

Initializers run in order at startup, and the splash never waits forever.

Artifact: `com.anatero.kmp:startup`. Package: `com.anatero.kmp.startup`.

## Why it exists

Every app sets up things before its first screen: the signed-in user, analytics, payments, a crash reporter. The order matters (analytics wants the user first), the work must stay off the main thread, and one slow or broken SDK must not freeze the splash. Getting all three right takes a coordinator, timeouts, cancellation that really cancels, and a splash condition cheap enough to read every frame.

Without a shared one, each project, and each agent, writes that coordinator again, usually as a hand-written sequence with a `while (!loaded) delay()` loop that hangs forever the day an initializer fails. This library is that work done once.

It doesn't depend on any DI framework: the coordinator takes a plain list.

## Install

```kotlin
kotlin.sourceSets.commonMain.dependencies {
    implementation("com.anatero.kmp:startup:1.0.0")
}
```

Targets: `android · iosArm64 · iosSimulatorArm64 · jvm · wasmJs`. Depends on kotlinx-coroutines and `com.anatero.kmp:logger`.

## Use

Write an initializer. Let a failure throw, or return one: the coordinator reports both the same way. Never wrap a suspend call in `runCatching`, which also catches the cancellation that enforces the timeout. Override `isLoaded()` only when `initialize()` starts work that finishes later:

```kotlin
class SessionInitializer(private val session: SessionRepository) : Initializer {
    override val timeout = 5.seconds

    override suspend fun initialize(): Result<Unit> {
        session.restore() // a thrown exception is reported like a failure
        return Result.success(Unit)
    }
}
```

Start the coordinator once, on an app-wide scope, and hold the splash on `isLoading`:

```kotlin
val startup = StartupCoordinator(
    initializers = listOf(sessionInitializer, analyticsInitializer, paymentsInitializer),
    logger = logger,
)
appScope.launch { startup.start() }

splashScreen.setKeepOnScreenCondition { startup.isLoading.value }
```

In Compose, on platforms without a system splash:

```kotlin
val loading by startup.isLoading.collectAsState()
if (loading) Splash() else App()
```

### With a DI framework

The library knows no DI framework, and needs none: make the coordinator wherever the app makes its other app-wide objects, with the list written in order in that one place. Don't collect initializers from a framework's multibinding (Koin's `getAll<Initializer>()`, a Metro or Dagger `Set`) when order matters: none promises one.

How an app on Koin might wire it, for example: give each initializer a qualifier, then build the ordered list in the app module:

```kotlin
single<Initializer>(named("session")) { SessionInitializer(get()) }
single<Initializer>(named("analytics")) { AnalyticsInitializer(get()) }
single<Initializer>(named("payments")) { PaymentsInitializer(get()) }

single {
    StartupCoordinator(
        listOf(
            get<Initializer>(named("session")),
            get<Initializer>(named("analytics")),
            get<Initializer>(named("payments")),
        ),
        get<Logger>(),
    )
}
```

With Koin annotations, annotate each initializer with `@Single @Named("session")` and write the same `@Single` function for the coordinator in the app module. The app's start then launches `get<StartupCoordinator>().start()` on the app scope, and the splash reads `get<StartupCoordinator>().isLoading.value`.

## Contribute

```bash
./gradlew check
```

See [CONTRIBUTING.md](CONTRIBUTING.md).
