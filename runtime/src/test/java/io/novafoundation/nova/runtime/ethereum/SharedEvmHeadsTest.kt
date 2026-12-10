package io.novafoundation.nova.runtime.ethereum

import io.reactivex.processors.PublishProcessor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.web3j.protocol.Web3j
import org.web3j.protocol.Web3jService
import org.web3j.protocol.websocket.events.NewHeadsNotification

@OptIn(ExperimentalCoroutinesApi::class)
class SharedEvmHeadsTest {

    @Test
    fun `balance and transaction consumers share one subscription until the last one leaves`() = runTest {
        val delegate = mock(Web3j::class.java)
        val socket = mock(Web3jService::class.java)
        val upstream = PublishProcessor.create<NewHeadsNotification>()
        `when`(delegate.newHeadsNotifications()).thenReturn(upstream)
        val api = RealWeb3Api(socket, delegate)
        val balanceHeads = mutableListOf<NewHeadsNotification>()
        val transferHeads = mutableListOf<NewHeadsNotification>()
        val balance = backgroundScope.launch { api.newHeadsFlow().collect { balanceHeads += it } }
        val transfer = backgroundScope.launch { api.newHeadsFlow().collect { transferHeads += it } }

        runCurrent()
        val first = NewHeadsNotification()
        upstream.onNext(first)
        runCurrent()
        assertEquals(listOf(first), balanceHeads)
        assertEquals(listOf(first), transferHeads)
        verify(delegate).newHeadsNotifications()

        balance.cancelAndJoin()
        assertTrue(upstream.hasSubscribers())
        transfer.cancelAndJoin()
        assertFalse(upstream.hasSubscribers())

        val next = backgroundScope.launch { api.newHeadsFlow().collect {} }
        runCurrent()
        verify(delegate, times(2)).newHeadsNotifications()
        next.cancelAndJoin()
        assertFalse(upstream.hasSubscribers())
    }
}
