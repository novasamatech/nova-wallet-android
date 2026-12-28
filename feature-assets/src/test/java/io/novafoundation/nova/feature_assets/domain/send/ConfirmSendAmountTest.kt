package io.novafoundation.nova.feature_assets.domain.send

import io.novafoundation.nova.common.utils.asPrecision
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_assets.domain.send.model.TransferFee
import io.novafoundation.nova.feature_wallet_api.domain.model.OriginFee
import io.novafoundation.nova.runtime.ext.ChainIds
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.math.BigDecimal

class ConfirmSendAmountTest {

    private val asset = mock(Chain.Asset::class.java).apply {
        `when`(type).thenReturn(Chain.Asset.Type.EvmNative)
        `when`(chainId).thenReturn(ChainIds.BASE)
        `when`(precision).thenReturn(18.asPrecision())
    }

    private val execution = EvmFee(
        gasLimit = 21_000.toBigInteger(),
        gasPricing = GasPricing.Legacy(20_000_000_000.toBigInteger()),
        submissionOrigin = SubmissionOrigin.singleOrigin(ByteArray(20)),
        asset = asset,
        additionalFee = 25_008_000_000.toBigInteger(),
        additionalFeeReserve = 40_000_000_000.toBigInteger()
    )

    private val fee = TransferFee(originFee = OriginFee(submissionFee = execution, deliveryFee = null), crossChainFee = null)

    @Test
    fun `confirmation subtracts the full reserve once and never increases the requested amount`() {
        val max = fee.amountForConfirmation(BigDecimal.ONE, BigDecimal.ONE, asset, nativeMax = true)
        assertEquals(0, max.compareTo(BigDecimal("0.99957996")))
        assertEquals(max, fee.amountForConfirmation(max, BigDecimal.TEN, asset, nativeMax = true))
        assertEquals(BigDecimal.ZERO, fee.amountForConfirmation(max, BigDecimal.ZERO, asset, nativeMax = true))
    }

    @Test
    fun `manual amount and token Max do not pay gas from their principal`() {
        assertEquals(BigDecimal.ONE, fee.amountForConfirmation(BigDecimal.ONE, BigDecimal.ONE, asset, nativeMax = false))
        `when`(asset.type).thenReturn(Chain.Asset.Type.EvmErc20("0x01"))
        assertEquals(BigDecimal.ONE, fee.amountForConfirmation(BigDecimal.ONE, BigDecimal.ONE, asset, nativeMax = true))
    }
}
