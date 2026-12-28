package io.novafoundation.nova.feature_wallet_impl.data.network.blockchain.assets.history.evmNative

import io.novafoundation.nova.feature_wallet_impl.data.network.etherscan.model.EtherscanNormalTxResponse
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class GiftTransferHistoryTest {

    @Test
    fun `a confirmed transfer can precede a page of incoming transfers`() = runTest {
        val pages = mutableListOf<Int>()
        val spent = hasSuccessfulTransfer("sender") { page, size ->
            pages += page
            if (page == 1) List(size) { transfer(it, "other") } else listOf(transfer(size, "sender"))
        }

        assertTrue(spent)
        assertEquals(listOf(1, 2), pages)
    }

    @Test
    fun `failed spends and repeated pages do not confirm a payout`() = runTest {
        val spent = hasSuccessfulTransfer("sender") { _, size ->
            List(size) { transfer(it, "sender", status = BigInteger.ZERO) }
        }

        assertFalse(spent)
    }

    private fun transfer(id: Int, from: String, status: BigInteger = BigInteger.ONE): EtherscanNormalTxResponse {
        return EtherscanNormalTxResponse(
            timeStamp = 1L,
            hash = id.toString(),
            from = from,
            to = "recipient",
            value = BigInteger.TEN,
            input = "0x",
            functionName = "",
            txReceiptStatus = status,
            gasPrice = BigInteger.ONE,
            gasUsed = BigInteger.TEN
        )
    }
}
