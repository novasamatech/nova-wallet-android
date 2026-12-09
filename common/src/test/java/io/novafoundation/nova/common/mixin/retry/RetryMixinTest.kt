package io.novafoundation.nova.common.mixin.retry

import android.util.Log
import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import io.novafoundation.nova.common.R
import io.novafoundation.nova.common.domain.ExtendedLoadingState
import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.common.utils.withSafeLoading
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.MockedStatic
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.`when`

@OptIn(ExperimentalCoroutinesApi::class)
class RetryMixinTest {

    private val resourceManager = mock(ResourceManager::class.java)

    private val retryMixinFactory = RealRetryMixinFactory(resourceManager)

    private lateinit var log: MockedStatic<Log>

    @Before
    fun setup() {
        ArchTaskExecutor.getInstance().setDelegate(object : TaskExecutor() {
            override fun executeOnDiskIO(runnable: Runnable) = runnable.run()
            override fun postToMainThread(runnable: Runnable) = runnable.run()
            override fun isMainThread() = true
        })
        log = mockStatic(Log::class.java)
        `when`(resourceManager.getString(R.string.common_error_general_title)).thenReturn("Error")
        `when`(resourceManager.getString(R.string.common_undefined_error_message)).thenReturn("Try again")
    }

    @After
    fun teardown() {
        log.close()
        ArchTaskExecutor.getInstance().setDelegate(null)
    }

    @Test
    fun `failed source construction can retry with a fresh loading state and captured cancellation action`() = runTest {
        var attempts = 0
        var cancelled = false
        val failure = IOException("unavailable")
        val mixin = retryMixinFactory.create(
            readContext = "test read",
            onCancel = { cancelled = true },
        )
        val states = mutableListOf<ExtendedLoadingState<Int>>()
        val source = mixin.observe(
            source = {
                attempts++
                if (attempts == 1) throw failure
                MutableStateFlow(7)
            },
            transform = { it.withSafeLoading() },
        )
        val screen = backgroundScope.launch { source.collect(states::add) }
        runCurrent()
        assertEquals(1, attempts)
        assertSame(failure, (states.last() as ExtendedLoadingState.Error).exception)
        val retry = requireNotNull(mixin.retryEvent.value).peekContent()
        assertEquals("Error", retry.title)
        assertEquals("Try again", retry.message)
        requireNotNull(retry.onCancel).invoke()
        assertTrue(cancelled)

        retry.onRetry()
        runCurrent()
        assertEquals(2, attempts)
        assertEquals(
            listOf(ExtendedLoadingState.Loading, ExtendedLoadingState.Error(failure), ExtendedLoadingState.Loading, ExtendedLoadingState.Loaded(7)),
            states,
        )
        screen.cancelAndJoin()
    }

    @Test
    fun `source failure with identity transform retries on the same subscription and reports once`() = runTest {
        var attempts = 0
        val failure = IOException("read failed")
        val mixin = retryMixinFactory.create(readContext = "test read")
        val values = mutableListOf<Int>()
        val source = mixin.observe(
            source = {
                flow {
                    attempts++
                    if (attempts == 1) throw failure
                    emit(7)
                }
            },
            transform = { it },
        )
        val screen = backgroundScope.launch { source.collect(values::add) }
        runCurrent()
        assertTrue(screen.isActive)
        assertEquals(1, attempts)
        log.verify { Log.w("RetryMixin", "Could not load test read", failure) }

        requireNotNull(mixin.retryEvent.value).peekContent().onRetry()
        runCurrent()
        assertEquals(2, attempts)
        assertEquals(listOf(7), values)
        log.verify { Log.w("RetryMixin", "Could not load test read", failure) }
        screen.cancelAndJoin()
    }

    @Test
    fun `transform construction and mapping failures both leave retry available`() = runTest {
        var transformations = 0
        val constructionFailure = IOException("transform construction failed")
        val mappingFailure = IOException("mapping failed")
        val mixin = retryMixinFactory.create(readContext = "test read")
        val values = mutableListOf<Int>()
        val source = mixin.observe(
            source = { MutableStateFlow(9) },
            transform = { attempt ->
                transformations++
                if (transformations == 1) throw constructionFailure
                attempt.map {
                    if (transformations == 2) throw mappingFailure
                    it
                }
            },
        )
        val screen = backgroundScope.launch { source.collect(values::add) }
        runCurrent()
        assertTrue(screen.isActive)
        log.verify { Log.w("RetryMixin", "Could not load test read", constructionFailure) }

        requireNotNull(mixin.retryEvent.value).peekContent().onRetry()
        runCurrent()
        assertTrue(screen.isActive)
        log.verify { Log.w("RetryMixin", "Could not load test read", mappingFailure) }

        requireNotNull(mixin.retryEvent.value).peekContent().onRetry()
        runCurrent()
        assertEquals(3, transformations)
        assertEquals(listOf(9), values)
        screen.cancelAndJoin()
    }

    @Test
    fun `resubscription starts exactly once and hidden retry does not replay an extra attempt`() = runTest {
        var attempts = 0
        val mixin = retryMixinFactory.create(readContext = "test read")
        val active = MutableStateFlow(0)
        val source = mixin.observe(
            source = {
                flow<Int> {
                    attempts++
                    active.value++
                    try {
                        emit(attempts)
                        awaitCancellation()
                    } finally {
                        active.value--
                    }
                }
            },
            transform = { it },
        )
        val first = backgroundScope.launch { source.collect() }
        runCurrent()
        assertEquals(1, attempts)
        assertEquals(1, active.value)
        mixin.reportError(IOException())
        val retry = requireNotNull(mixin.retryEvent.value).peekContent()
        first.cancelAndJoin()
        assertEquals(0, active.value)

        retry.onRetry()
        val second = backgroundScope.launch { source.collect() }
        runCurrent()
        assertEquals(2, attempts)
        assertEquals(1, active.value)
        second.cancelAndJoin()
        assertEquals(0, active.value)
    }

    @Test
    fun `rapid retries cancel the previous attempt without concurrent reads or blocking the caller`() = runTest {
        var attempts = 0
        var active = 0
        var maximumActive = 0
        val mixin = retryMixinFactory.create(readContext = "test read")
        val source = mixin.observe(
            source = {
                flow<Int> {
                    attempts++
                    active++
                    maximumActive = maxOf(maximumActive, active)
                    try {
                        awaitCancellation()
                    } finally {
                        active--
                    }
                }
            },
            transform = { it },
        )
        val screen = backgroundScope.launch { source.collect() }
        runCurrent()
        mixin.reportError(IOException())
        val retry = requireNotNull(mixin.retryEvent.value).peekContent()
        repeat(20) { retry.onRetry() }
        runCurrent()
        assertEquals(2, attempts)
        assertEquals(1, maximumActive)
        screen.cancelAndJoin()
        assertEquals(0, active)
    }

    @Test
    fun `upstream cancellation never offers a retry and absent data stays loaded`() = runTest {
        val factory = retryMixinFactory
        val mixin = factory.create(readContext = "test read")
        val states = mutableListOf<ExtendedLoadingState<String?>>()
        val absent = mixin.observe(
            source = { MutableStateFlow<String?>(null) },
            transform = { it.withSafeLoading() },
        )
        val screen = backgroundScope.launch { absent.collect(states::add) }
        runCurrent()
        assertEquals(ExtendedLoadingState.Loaded<String?>(null), states.last())
        assertNull(mixin.retryEvent.value)
        screen.cancelAndJoin()
        assertNull(mixin.retryEvent.value)

        val cancelled = factory.create(readContext = "test read")
        val source = cancelled.observe(
            source = { flow<Int> { throw CancellationException() } },
            transform = { it.withSafeLoading() },
        )
        backgroundScope.launch { source.collect() }
        runCurrent()
        assertNull(cancelled.retryEvent.value)
    }
}
