package io.novafoundation.nova.feature_assets.presentation.common.analytics

import io.novafoundation.nova.analytics.AnalyticsEvent
import io.novafoundation.nova.analytics.AnalyticsService
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoMoreInteractions

class AssetsAnalyticsTest {

    private val analytics = mock(AnalyticsService::class.java)

    @Test
    fun `an unacknowledged send only emits a pending event without transaction data`() {
        val failure = EvmSubmissionException.Pending("hash")
        analytics.trackSendIssue(error = failure, asset = "ETH", network = "Ethereum", destinationNetwork = null)

        verify(analytics).track(AnalyticsEvent.SendPending)
        verifyNoMoreInteractions(analytics)
        assertEquals("send_pending", AnalyticsEvent.SendPending.name)
        assertTrue(AnalyticsEvent.SendPending.properties.isEmpty())
    }

    @Test
    fun `a definitive node rejection emits only a categorical reason`() {
        val failure = EvmSubmissionException.Rejected("hash", IllegalArgumentException("private RPC details"))
        analytics.trackSendIssue(error = failure, asset = "ETH", network = "Ethereum", destinationNetwork = null)

        val event = ArgumentCaptor.forClass(AnalyticsEvent::class.java)
        verify(analytics).track(event.capture() ?: AnalyticsEvent.SendPending)
        verifyNoMoreInteractions(analytics)
        assertEquals("send_failed", event.value.name)
        assertEquals(mapOf("asset" to "ETH", "network" to "Ethereum", "reason" to "rejected"), event.value.properties)
    }
}
