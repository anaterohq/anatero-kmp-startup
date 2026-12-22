# anatero-kmp-startup

An Anatero KMP library. Read the README first. The rules every Anatero library follows:

- One repo, one version, released from a tag `v<version>` (the `release` workflow publishes to https://maven.anatero.com, signed; a person starts Maven Central by hand).
- Group `com.anatero.kmp` for a library without Compose, `com.anatero.cmp` with it. The package follows the artifact.
- Every library builds for android, iosArm64, iosSimulatorArm64, jvm and wasmJs, through the `com.anatero.library`
  (or `com.anatero.compose`) and `com.anatero.library-publish` plugins from anatero-gradle-plugins.
- Apache-2.0. A new dependency must be Apache-2.0, MIT or BSD (OFL for fonts), and anything copied in keeps its
  notice in `NOTICE`.

- Public API needs `explicitApi()` modifiers and KDoc. No other comments.
- Context parameters are for scopes and other ambient UI context (such as a LookaheadScope, SharedTransitionScope or AnimatedVisibilityScope), never for injected dependencies: those stay constructor parameters. A property that exposes a read-only view of a mutable value uses an explicit backing field.
- The public API is recorded in `api/`. After changing it on purpose, run `./gradlew updateKotlinAbi` and commit `api/`; `check` fails on any change that is not recorded.
- Test: `./gradlew check`.
