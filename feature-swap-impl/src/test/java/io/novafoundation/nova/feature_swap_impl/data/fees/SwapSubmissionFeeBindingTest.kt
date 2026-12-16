package io.novafoundation.nova.feature_swap_impl.data.fees

import io.novafoundation.nova.common.utils.structOf
import io.novafoundation.nova.feature_xcm_api.converter.MultiLocationConverter
import io.novafoundation.nova.feature_xcm_api.converter.MultiLocationConverterFactory
import io.novafoundation.nova.feature_xcm_api.multiLocation.MultiLocation
import io.novafoundation.nova.feature_xcm_api.multiLocation.RelativeMultiLocation
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.whenever
import io.novasama.substrate_sdk_android.runtime.AccountId
import io.novasama.substrate_sdk_android.runtime.definitions.types.composite.DictEnum
import io.novasama.substrate_sdk_android.runtime.definitions.types.generics.GenericEvent
import io.novasama.substrate_sdk_android.runtime.metadata.module.Event
import io.novasama.substrate_sdk_android.runtime.metadata.module.Module
import java.math.BigInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

class SwapSubmissionFeeBindingTest {

    private val multiLocationConverterFactory = mock(MultiLocationConverterFactory::class.java)

    private val multiLocationConverter = mock(MultiLocationConverter::class.java)

    private val binding = SwapSubmissionFeeBinding(multiLocationConverterFactory = multiLocationConverterFactory)

    private val chain = mock(Chain::class.java)

    private val nativeAsset = mock(Chain.Asset::class.java)

    private val paymentAsset = mock(Chain.Asset::class.java)

    private val signer = ByteArray(32) { 1 }

    private val location = RelativeMultiLocation(parents = 0, interior = MultiLocation.Interior.Here)

    private val rawLocation = structOf("parents" to BigInteger.ZERO, "interior" to DictEnum.Entry(name = "Here", value = null))

    @Before
    fun setUp() = runTest {
        whenever(chain.id).thenReturn("chain")
        whenever(nativeAsset.chainId).thenReturn("chain")
        whenever(nativeAsset.id).thenReturn(0)
        whenever(paymentAsset.chainId).thenReturn("chain")
        whenever(paymentAsset.id).thenReturn(1)
        whenever(chain.assets).thenReturn(listOf(nativeAsset, paymentAsset))
        whenever(multiLocationConverterFactory.defaultSync(chain)).thenReturn(multiLocationConverter)
        whenever(multiLocationConverter.toChainAsset(location)).thenReturn(paymentAsset)
    }

    @Test
    fun `actual native fee already includes the tip`() = runTest {
        val payment = nativePayment(amount = BigInteger.TEN, tip = BigInteger.ONE)

        assertEquals(BigInteger.TEN, binding.paidAmount(chain = chain, asset = nativeAsset, signer = signer, events = listOf(payment)))
        verifyNoInteractions(multiLocationConverter)
    }

    @Test
    fun `explicit zero is a known payment but missing event is unknown`() = runTest {
        val payment = nativePayment(amount = BigInteger.ZERO)

        assertEquals(BigInteger.ZERO, binding.paidAmount(chain = chain, asset = nativeAsset, signer = signer, events = listOf(payment)))
        assertNull(binding.paidAmount(chain = chain, asset = nativeAsset, signer = signer, events = emptyList()))
    }

    @Test
    fun `different signer does not supply a fee`() = runTest {
        val payment = nativePayment(payer = ByteArray(32) { 2 })

        assertNull(binding.paidAmount(chain = chain, asset = nativeAsset, signer = signer, events = listOf(payment)))
        assertNull(binding.paidAmount(chain = chain, asset = paymentAsset, signer = signer, events = listOf(assetPayment(payer = ByteArray(32) { 2 }))))
    }

    @Test
    fun `negative or ambiguous fees are unknown`() = runTest {
        val payment = nativePayment()

        assertNull(binding.paidAmount(chain = chain, asset = nativeAsset, signer = signer, events = listOf(nativePayment(amount = -BigInteger.ONE))))
        assertNull(binding.paidAmount(chain = chain, asset = nativeAsset, signer = signer, events = listOf(payment, payment)))
        val assetPayment = assetPayment()
        assertNull(binding.paidAmount(chain = chain, asset = paymentAsset, signer = signer, events = listOf(assetPayment, assetPayment)))
    }

    @Test
    fun `fee currency and chain must match`() = runTest {
        assertNull(binding.paidAmount(chain = chain, asset = paymentAsset, signer = signer, events = listOf(nativePayment())))
        assertNull(binding.paidAmount(chain = chain, asset = nativeAsset, signer = signer, events = listOf(assetPayment())))
        whenever(paymentAsset.chainId).thenReturn("other-chain")
        assertNull(binding.paidAmount(chain = chain, asset = paymentAsset, signer = signer, events = listOf(assetPayment())))
    }

    @Test
    fun `asset event takes precedence over native conversion events without adding tip twice`() = runTest {
        val payments = listOf(nativePayment(), assetPayment(amount = BigInteger.valueOf(7), tip = BigInteger.ONE))

        assertEquals(BigInteger.valueOf(7), binding.paidAmount(chain = chain, asset = paymentAsset, signer = signer, events = payments))
        assertNull(binding.paidAmount(chain = chain, asset = nativeAsset, signer = signer, events = payments))
        verify(multiLocationConverterFactory, times(2)).defaultSync(chain)
    }

    @Test
    fun `unknown location stays unknown`() = runTest {
        whenever(multiLocationConverter.toChainAsset(location)).thenReturn(null)

        assertNull(binding.paidAmount(chain = chain, asset = paymentAsset, signer = signer, events = listOf(assetPayment())))
    }

    @Test
    fun `asset payment without asset id refers to native currency`() = runTest {
        val payment = assetPayment(assetId = null)

        assertEquals(BigInteger.TEN, binding.paidAmount(chain = chain, asset = nativeAsset, signer = signer, events = listOf(payment)))
        assertNull(binding.paidAmount(chain = chain, asset = paymentAsset, signer = signer, events = listOf(payment)))
        verifyNoInteractions(multiLocationConverter)
    }

    @Test
    fun `unrelated Hydration deposit does not prove a fee`() = runTest {
        val deposit = event(moduleName = "Currencies", name = "Deposited", arguments = listOf(BigInteger.ONE, signer, BigInteger.TEN))

        assertNull(binding.paidAmount(chain = chain, asset = paymentAsset, signer = signer, events = listOf(deposit)))
    }

    @Test
    fun `cancelling location resolution propagates cancellation`() = runTest {
        val cancellation = CancellationException("Leaving history")
        whenever(multiLocationConverter.toChainAsset(location)).thenThrow(cancellation)

        val failure = runCatching {
            binding.paidAmount(chain = chain, asset = paymentAsset, signer = signer, events = listOf(assetPayment()))
        }.exceptionOrNull()

        assertSame(cancellation, failure)
    }

    private fun nativePayment(
        payer: AccountId = signer,
        amount: BigInteger = BigInteger.TEN,
        tip: BigInteger = BigInteger.ZERO,
    ) = event(moduleName = "TransactionPayment", name = "TransactionFeePaid", arguments = listOf(payer, amount, tip))

    private fun assetPayment(
        payer: AccountId = signer,
        amount: BigInteger = BigInteger.TEN,
        tip: BigInteger = BigInteger.ZERO,
        assetId: Any? = rawLocation,
    ) = event(moduleName = "AssetTxPayment", name = "AssetTxFeePaid", arguments = listOf(payer, amount, tip, assetId))

    private fun event(moduleName: String, name: String, arguments: List<Any?>): GenericEvent.Instance {
        val module = mock(Module::class.java)
        whenever(module.name).thenReturn(moduleName)
        val metadataEvent = Event(name = name, index = 0 to 0, documentation = emptyList(), arguments = emptyList())
        return GenericEvent.Instance(module = module, event = metadataEvent, arguments = arguments)
    }
}
