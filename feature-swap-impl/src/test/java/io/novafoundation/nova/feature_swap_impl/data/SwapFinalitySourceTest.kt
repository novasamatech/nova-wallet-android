package io.novafoundation.nova.feature_swap_impl.data

import io.novafoundation.nova.common.data.network.runtime.model.SignedBlock
import io.novafoundation.nova.runtime.network.rpc.RpcCalls
import io.novafoundation.nova.test_shared.whenever
import java.io.IOException
import java.math.BigInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class SwapFinalitySourceTest {

    private val rpcCalls = mock(RpcCalls::class.java)

    private val source = SwapFinalitySource(rpcCalls)

    @Test
    fun `in block receipt waits until its canonical block is finalized`() = runTest {
        whenever(rpcCalls.getBlockHeader("chain", "included")).thenReturn(header(10))
        whenever(rpcCalls.getFinalizedHead("chain")).thenReturn("finalized")
        whenever(rpcCalls.getBlockHeader("chain", "finalized")).thenReturn(header(9), header(10))
        whenever(rpcCalls.getBlockHash("chain", BigInteger.TEN)).thenReturn("included")
        val result = async { source.awaitFinalized("chain", "included") }
        runCurrent()
        assertFalse(result.isCompleted)
        advanceTimeBy(3_000)
        runCurrent()
        assertTrue(result.isCompleted)
        result.await()
    }

    @Test
    fun `reorganized inclusion cannot complete the prefix`() = runTest {
        whenever(rpcCalls.getBlockHeader("chain", "included")).thenReturn(header(10))
        whenever(rpcCalls.getFinalizedHead("chain")).thenReturn("finalized")
        whenever(rpcCalls.getBlockHeader("chain", "finalized")).thenReturn(header(11))
        whenever(rpcCalls.getBlockHash("chain", BigInteger.TEN)).thenReturn("replacement")
        val result = runCatching { source.awaitFinalized("chain", "included") }
        assertTrue(result.exceptionOrNull() is IOException)
    }

    private fun header(number: Int) = SignedBlock.Block.Header(numberRaw = "0x" + number.toString(16), parentHash = null)
}
