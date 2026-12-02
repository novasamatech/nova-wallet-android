package io.novafoundation.nova.test_shared

import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlinx.coroutines.awaitCancellation
import org.mockito.ArgumentMatcher
import org.mockito.Mockito
import org.mockito.stubbing.OngoingStubbing

/**
 * Returns Mockito.eq() as nullable type to avoid java.lang.IllegalStateException when
 * null is returned.
 *
 * Generic T is nullable because implicitly bounded by Any?.
 */
fun <T> eq(obj: T): T = Mockito.eq<T>(obj)

/**
 * Returns Mockito.any() as nullable type to avoid java.lang.IllegalStateException when
 * null is returned.
 */
fun <T> any(): T = Mockito.any<T>()

/**
 * Returns Mockito.isA() as nullable type to avoid java.lang.IllegalStateException when
 * null is returned.
 */
fun <T> isA(classRef: Class<T>): T = Mockito.isA<T>(classRef)

fun <T> argThat(argumentMatcher: ArgumentMatcher<T>): T = Mockito.argThat<T>(argumentMatcher)

fun <T> whenever(methodCall: T): OngoingStubbing<T> =
    Mockito.`when`(methodCall)

fun <T> OngoingStubbing<T>.thenThrowUnsafe(exception: Exception) = thenAnswer {
    throw exception
}

/**
 * Makes a stubbed suspending function behave like a call that never returns:
 * it stays suspended until its caller is cancelled, for example by a timeout.
 */
fun <T> OngoingStubbing<T>.thenSuspendUntilCancelled(): OngoingStubbing<T> = thenSuspend { awaitCancellation() }

/**
 * Answers a stubbed suspending function with a suspending block, for example one that takes test time
 * before it returns: `thenSuspend { delay(1.seconds); answer }`.
 */
fun <T> OngoingStubbing<T>.thenSuspend(answer: suspend () -> T): OngoingStubbing<T> = thenAnswer { invocation ->
    // The continuation is the last raw argument; Mockito leaves it out of the regular argument list
    @Suppress("UNCHECKED_CAST")
    val caller = invocation.rawArguments.last() as Continuation<T>

    answer.startCoroutineUninterceptedOrReturn(caller)
}
