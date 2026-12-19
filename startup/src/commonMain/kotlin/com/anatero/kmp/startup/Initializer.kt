package com.anatero.kmp.startup

import kotlin.time.Duration

/**
 * One piece of work the app needs done before it shows its first screen, such as restoring the session or
 * setting up an SDK.
 *
 * A [StartupCoordinator] runs each initializer in turn, off the main thread, and never waits for one longer
 * than its [timeout]. An initializer that fails or hangs is reported and skipped, so the worst case is an app
 * that starts without it.
 */
public interface Initializer {

    /** The name used in logs. The class name by default. */
    public val name: String get() = this::class.simpleName ?: "Initializer"

    /**
     * How long the coordinator waits for [initialize] and [isLoaded] together before it moves on.
     * `null`, the default, uses the coordinator's own timeout.
     */
    public val timeout: Duration? get() = null

    /**
     * Does the work. Throw, or return a failure: the coordinator reports both the same way, and after either it
     * moves on without calling [isLoaded]. Never wrap a suspend call in `runCatching`: it also catches the
     * cancellation the coordinator uses to drop an initializer that runs past its [timeout].
     */
    public suspend fun initialize(): Result<Unit>

    /**
     * Whether the work is finished, for an initializer whose [initialize] only starts it. The coordinator
     * polls it after a successful [initialize] until it returns `true` or the [timeout] runs out.
     * `true` by default.
     */
    public suspend fun isLoaded(): Boolean = true
}
