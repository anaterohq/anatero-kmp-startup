package com.anatero.kmp.startup

import com.anatero.kmp.logger.Logger
import com.anatero.kmp.logger.d
import com.anatero.kmp.logger.e
import com.anatero.kmp.logger.w
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs the app's [initializers] once, in list order, and tells the splash when they are done.
 *
 * Each initializer runs on [dispatcher], so slow work stays off the main thread. The coordinator waits for
 * one at most its [Initializer.timeout], or [timeout] when it has none, then moves on to the next, even when
 * the initializer ignores cancellation. Failures and timeouts are logged through the [Logger] it is given and never stop
 * startup.
 *
 * ```
 * val coordinator = StartupCoordinator(listOf(sessionInitializer, analyticsInitializer), logger)
 * appScope.launch { coordinator.start() }
 * splashScreen.setKeepOnScreenCondition { coordinator.isLoading.value }
 * ```
 */
public class StartupCoordinator(
    private val initializers: List<Initializer>,
    private val logger: Logger,
    private val timeout: Duration = DefaultTimeout,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {

    private val started = MutableStateFlow(false)

    /**
     * `true` until every initializer has finished, failed or timed out, then `false` for good.
     * Reading [StateFlow.value] is cheap and safe from any thread, so a splash screen can poll it every frame.
     */
    public val isLoading: StateFlow<Boolean>
        field = MutableStateFlow(true)

    /**
     * Runs the initializers in order and returns when the last one is done, then sets [isLoading] to `false`.
     * Only the first call does anything; later calls return at once. If the caller is cancelled, the running
     * initializer is cancelled too and [isLoading] still turns `false`.
     */
    public suspend fun start() {
        if (!started.compareAndSet(expect = false, update = true)) return
        val mark = TimeSource.Monotonic.markNow()
        try {
            initializers.forEach { run(it) }
            logger.d(TAG) { "Startup done in ${mark.elapsedNow()}" }
        } finally {
            isLoading.value = false
        }
    }

    private suspend fun run(initializer: Initializer) {
        val limit = initializer.timeout ?: timeout
        val mark = TimeSource.Monotonic.markNow()
        val work = CoroutineScope(dispatcher).async { attempt(initializer) }
        val outcome = try {
            withTimeoutOrNull(limit) { work.await() }
        } finally {
            if (!work.isCompleted) work.cancel()
        }
        when (outcome) {
            null -> logger.w(TAG, "${initializer.name} did not finish within $limit, starting without it")
            is Outcome.Failed -> logger.e(TAG, "${initializer.name} failed, starting without it", outcome.error)
            Outcome.Loaded -> logger.d(TAG) { "${initializer.name} loaded in ${mark.elapsedNow()}" }
        }
    }

    private suspend fun attempt(initializer: Initializer): Outcome {
        try {
            initializer.initialize().onFailure { return Outcome.Failed(it) }
            while (!initializer.isLoaded()) delay(PollInterval)
            return Outcome.Loaded
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            return Outcome.Failed(e)
        } catch (e: Throwable) {
            return Outcome.Failed(e)
        }
    }

    private sealed interface Outcome {
        data object Loaded : Outcome
        class Failed(val error: Throwable) : Outcome
    }

    /** Defaults shared by every coordinator. */
    public companion object {
        /** How long a coordinator waits for an initializer that sets no [Initializer.timeout]. */
        public val DefaultTimeout: Duration = 10.seconds

        private val PollInterval = 20.milliseconds
        private const val TAG = "Startup"
    }
}
