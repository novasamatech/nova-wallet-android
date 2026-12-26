package io.novafoundation.nova.feature_gift_impl.presentation.confirm

import io.novafoundation.nova.common.resources.ResourceManager
import io.novafoundation.nova.feature_gift_impl.R
import io.novafoundation.nova.feature_gift_impl.presentation.GiftRouter
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.`when`

class GiftFundingPresentationTest {

    @Test
    fun `acknowledging a pending gift closes confirmation`() {
        val resources = mock(ResourceManager::class.java)
        val router = mock(GiftRouter::class.java)
        `when`(resources.getString(R.string.common_got_it)).thenReturn("OK")
        `when`(resources.getString(R.string.gift_transaction_pending_title)).thenReturn("Pending")
        `when`(resources.getString(R.string.gift_create_pending_message)).thenReturn("Wait")

        val dialog = pendingFundingDialog(resources, router)
        verifyNoInteractions(router)

        requireNotNull(dialog.okAction).action()
        verify(router).finishCreateGift()
        verifyNoMoreInteractions(router)
    }
}
