package io.novafoundation.nova.feature_wallet_api.presentation.mixin.fee

import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_wallet_api.domain.model.OriginFee
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class EvmFeeParcelModelTest {

    private val accountId = ByteArray(20)

    private val submissionOrigin = SubmissionOrigin.singleOrigin(accountId)

    private val asset = mock(Chain.Asset::class.java).apply {
        `when`(chainId).thenReturn("test")
    }

    @Test
    fun `keeps a type 2 quote through navigation and displays expected fee while Max uses the reserve`() {
        val gasLimit = 21_000.toBigInteger()
        val pricing = GasPricing.Eip1559.fromBaseFee(106_500_000.toBigInteger(), 6_232.toBigInteger())
        val fee = EvmFee(gasLimit, pricing, submissionOrigin, asset)

        val parcel = fee.toParcel()
        val restored = parcel.toDomain() as EvmFee

        assertTrue(parcel is Eip1559FeeParcelModel)
        assertEquals(pricing, restored.gasPricing)
        assertEquals(gasLimit * pricing.maxFeePerGas, restored.maxAmountDeductionFor(asset))
        assertEquals(gasLimit * pricing.expectedFeePerGas, OriginFee(restored, deliveryFee = null).totalInSubmissionAsset.displayAmount)
    }

    @Test
    fun `keeps legacy quotes in the existing parcel format`() {
        val gasLimit = 21_000.toBigInteger()
        val pricing = GasPricing.Legacy(20_000_000_000.toBigInteger())
        val fee = EvmFee(gasLimit, pricing, submissionOrigin, asset)

        val parcel = fee.toParcel()
        val restored = parcel.toDomain() as EvmFee

        assertTrue(parcel is EvmFeeParcelModel)
        assertEquals(pricing, restored.gasPricing)
        assertEquals(restored.amount, restored.displayAmount)
    }
}
