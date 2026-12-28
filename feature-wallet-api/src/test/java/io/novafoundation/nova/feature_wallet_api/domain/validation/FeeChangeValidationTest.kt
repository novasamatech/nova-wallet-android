package io.novafoundation.nova.feature_wallet_api.domain.validation

import io.novafoundation.nova.common.utils.asPrecision
import io.novafoundation.nova.common.validation.notValidOrNull
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import java.math.BigInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class FeeChangeValidationTest {

    private val origin = SubmissionOrigin.singleOrigin(ByteArray(20))
    private val asset = mock(Chain.Asset::class.java).apply {
        `when`(chainId).thenReturn("ethereum")
        `when`(precision).thenReturn(0.asPrecision())
    }

    @Test
    fun `spike warning compares estimates shown to the user`() = runBlocking {
        val warning = warning(quote(21, 11), quote(51, 26))
        assertFalse(warning.maximum)
        assertEquals(11.toBigDecimal(), warning.oldAmount)
        assertEquals(26.toBigDecimal(), warning.newAmount)
    }

    @Test
    fun `cap-only increase still warns and labels the figures as maximums`() = runBlocking {
        val warning = warning(quote(21, 11), quote(40, 12))
        assertTrue(warning.maximum)
        assertEquals(21.toBigDecimal(), warning.oldAmount)
        assertEquals(40.toBigDecimal(), warning.newAmount)
    }

    @Test
    fun `changing estimates at a fixed cap still updates the quote`() = runBlocking {
        val warning = warning(quote(51, 0), quote(51, 25))
        assertFalse(warning.maximum)
        assertEquals(0.toBigDecimal(), warning.oldAmount)
    }

    private fun quote(cap: Int, estimate: Int) = EvmFee(
        gasLimit = BigInteger.ONE,
        gasPricing = GasPricing.Eip1559(BigInteger.ZERO, cap.toBigInteger(), estimate.toBigInteger()),
        submissionOrigin = origin,
        asset = asset
    )

    private suspend fun warning(old: EvmFee, new: EvmFee): FeeIncrease {
        val validation = FeeChangeValidation<Unit, FeeChangeDetectedFailure.Payload<EvmFee>, EvmFee>(
            calculateFee = { new },
            currentFee = { old },
            chainAsset = { asset },
            error = { it }
        )
        return requireNotNull(validation.validate(Unit).notValidOrNull()?.reason?.warning)
    }
}
