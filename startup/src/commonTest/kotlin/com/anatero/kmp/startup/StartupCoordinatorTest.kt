package com.anatero.kmp.startup

import com.anatero.kmp.logger.LogLevel
import com.anatero.kmp.logger.LogSink
import com.anatero.kmp.logger.Logger
import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

@OptIn(ExperimentalCoroutinesApi::class)
class StartupCoordinatorTest {

    private data class Log(val level: LogLevel, val message: String, val throwable: Throwable?)

    private class Step(
        override val name: String,
        private val calls: MutableList<String>,
        override val timeout: Duration? = null,
        private val loadedAfter: Int = 0,
        private val work: suspend () -> Result<Unit> = { Result.success(Unit) },
    ) : Initializer {
        private var polls = 0

        override suspend fun initialize(): Result<Unit> {
            calls += "init $name"
            return work()
        }

        override suspend fun isLoaded(): Boolean {
            calls += "loaded? $name"
            return polls++ >= loadedAfter
        }
    }

    private fun TestScope.coordinator(vararg steps: Initializer, timeout: Duration = 1.seconds) =
        StartupCoordinator(steps.toList(), logger, timeout, StandardTestDispatcher(testScheduler))

    private val logs = mutableListOf<Log>()
    private val logger = Logger(sinks = listOf(LogSink { level, tag, message, throwable ->
        if (tag == "Startup") logs += Log(level, message, throwable)
    }))

    private suspend fun <T> recordingLogs(block: suspend (List<Log>) -> T): T = block(logs)

    @Test
    fun runsInitializersInListOrder() = runTest {
        val calls = mutableListOf<String>()
        coordinator(Step("first", calls), Step("second", calls), Step("third", calls)).start()

        assertEquals(
            listOf("init first", "loaded? first", "init second", "loaded? second", "init third", "loaded? third"),
            calls,
        )
    }

    @Test
    fun waitsUntilLoadedBeforeTheNextOne() = runTest {
        val calls = mutableListOf<String>()
        coordinator(Step("session", calls, loadedAfter = 2), Step("analytics", calls)).start()

        assertEquals(
            listOf(
                "init session", "loaded? session", "loaded? session", "loaded? session",
                "init analytics", "loaded? analytics",
            ),
            calls,
        )
    }

    @Test
    fun aHangingInitializerTimesOutAndStartupCarriesOn() = runTest {
        recordingLogs { logs ->
            val calls = mutableListOf<String>()
            val coordinator = coordinator(
                Step("stuck", calls) { awaitCancellation() },
                Step("next", calls),
                timeout = 3.seconds,
            )

            coordinator.start()

            assertEquals(3_000L, currentTime)
            assertEquals(listOf("init stuck", "init next", "loaded? next"), calls)
            assertFalse(coordinator.isLoading.value)
            val warning = logs.single { it.level == LogLevel.Warn }
            assertTrue("stuck" in warning.message)
        }
    }

    @Test
    fun anInitializerThatNeverLoadsTimesOut() = runTest {
        recordingLogs { logs ->
            val calls = mutableListOf<String>()
            coordinator(Step("never", calls, loadedAfter = Int.MAX_VALUE), Step("next", calls)).start()

            assertEquals(1_000L, currentTime)
            assertEquals(listOf("init next", "loaded? next"), calls.filterNot { it.endsWith("never") })
            assertTrue(logs.any { it.level == LogLevel.Warn && "never" in it.message })
        }
    }

    @Test
    fun anInitializerThatIgnoresCancellationDoesNotHoldStartup() = runTest {
        val calls = mutableListOf<String>()
        val coordinator = coordinator(
            Step("stubborn", calls) { withContext(NonCancellable) { delay(1.hours) }; Result.success(Unit) },
            Step("next", calls),
        )

        coordinator.start()

        assertEquals(1_000L, currentTime)
        assertEquals(listOf("init stubborn", "init next", "loaded? next"), calls)
        assertFalse(coordinator.isLoading.value)
    }

    @Test
    fun aFailureIsReportedAndSkipped() = runTest {
        recordingLogs { logs ->
            val calls = mutableListOf<String>()
            val error = IllegalStateException("no network")
            coordinator(Step("broken", calls) { Result.failure(error) }, Step("next", calls)).start()

            assertEquals(listOf("init broken", "init next", "loaded? next"), calls)
            val report = logs.single { it.level == LogLevel.Error }
            assertTrue("broken" in report.message)
            assertSame(error, report.throwable)
        }
    }

    @Test
    fun aThrownExceptionIsReportedAndSkipped() = runTest {
        recordingLogs { logs ->
            val calls = mutableListOf<String>()
            val error = RuntimeException("boom")
            coordinator(Step("throws", calls) { throw error }, Step("next", calls)).start()

            assertEquals(listOf("init throws", "init next", "loaded? next"), calls)
            assertSame(error, logs.single { it.level == LogLevel.Error }.throwable)
        }
    }

    @Test
    fun anInitializerOwnCancellationIsReportedAndSkipped() = runTest {
        recordingLogs { logs ->
            val calls = mutableListOf<String>()
            val coordinator = coordinator(
                Step("ownTimeout", calls) { withTimeout(100.milliseconds) { awaitCancellation() } },
                Step("next", calls),
            )

            val job = launch { coordinator.start() }
            testScheduler.advanceUntilIdle()

            assertFalse(job.isCancelled)
            assertEquals(listOf("init ownTimeout", "init next", "loaded? next"), calls)
            assertTrue("ownTimeout" in logs.single { it.level == LogLevel.Error }.message)
        }
    }

    @Test
    fun anInitializerTimeoutOverridesTheCoordinatorOne() = runTest {
        val calls = mutableListOf<String>()
        coordinator(
            Step("quick", calls, timeout = 200.milliseconds) { awaitCancellation() },
            timeout = 10.seconds,
        ).start()

        assertEquals(200L, currentTime)
    }

    @Test
    fun isLoadingTurnsFalseWhenEveryInitializerIsDone() = runTest {
        val calls = mutableListOf<String>()
        val coordinator = coordinator(Step("slow", calls) { delay(500); Result.success(Unit) })
        assertTrue(coordinator.isLoading.value)

        launch { coordinator.start() }
        runCurrent()
        assertTrue(coordinator.isLoading.value)

        testScheduler.advanceUntilIdle()
        assertFalse(coordinator.isLoading.value)
    }

    @Test
    fun isLoadingTurnsFalseWithNoInitializers() = runTest {
        val coordinator = coordinator()
        coordinator.start()
        assertFalse(coordinator.isLoading.value)
    }

    @Test
    fun initializersRunOnTheGivenDispatcher() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var used: CoroutineDispatcher? = null
        val probe = object : Initializer {
            override suspend fun initialize(): Result<Unit> {
                used = currentCoroutineContext()[ContinuationInterceptor] as CoroutineDispatcher
                return Result.success(Unit)
            }
        }

        StartupCoordinator(listOf(probe), Logger(), dispatcher = dispatcher).start()

        assertSame(dispatcher, used)
    }

    @Test
    fun startRunsOnlyOnce() = runTest {
        val calls = mutableListOf<String>()
        val coordinator = coordinator(Step("once", calls))

        coordinator.start()
        coordinator.start()

        assertEquals(listOf("init once", "loaded? once"), calls)
    }
}
