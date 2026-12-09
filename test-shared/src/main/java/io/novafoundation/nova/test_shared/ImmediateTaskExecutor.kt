package io.novafoundation.nova.test_shared

import androidx.arch.core.executor.TaskExecutor

/**
 * Runs LiveData work on the calling thread and reports it as the main thread, so `setValue` and `observeForever`
 * work in a JVM test. Install with `ArchTaskExecutor.getInstance().setDelegate(...)` and reset to null after.
 */
class ImmediateTaskExecutor : TaskExecutor() {

    override fun executeOnDiskIO(runnable: Runnable) = runnable.run()

    override fun postToMainThread(runnable: Runnable) = runnable.run()

    override fun isMainThread() = true
}
