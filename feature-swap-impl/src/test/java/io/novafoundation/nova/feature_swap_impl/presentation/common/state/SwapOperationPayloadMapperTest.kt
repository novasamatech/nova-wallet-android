package io.novafoundation.nova.feature_swap_impl.presentation.common.state

import io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue.ExchangerAGraphEdge
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapRouteEdgePayload
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue.ExchangerASwapPair
import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.common.utils.Fraction.Companion.fractions
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFee
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFeeBase
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperation
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraphEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFeeArgs
import io.novafoundation.nova.feature_swap_api.domain.model.routeId
import io.novafoundation.nova.feature_swap_api.domain.model.SubmissionFeeWithLabel
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationFeeDisplayData
import io.novafoundation.nova.feature_swap_api.domain.model.network
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExecutionEstimate
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapMaxAdditionalAmountDeduction
import io.novafoundation.nova.feature_swap_api.domain.model.fee.AtomicSwapOperationFee
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapService
import io.novafoundation.nova.feature_swap_api.presentation.model.SwapDustCheckFeePayload
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedPath
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedEdge
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.PathRoughFeeEstimation
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapDustCheckFee
import io.novafoundation.nova.feature_wallet_api.domain.model.withAmount
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.whenever
import java.math.BigInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoMoreInteractions
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class SwapOperationPayloadMapperTest {
    private val registry = mock(ChainRegistry::class.java)
    private val service = mock(SwapService::class.java)
    private val input = asset(0)
    private val output = asset(2)
    private lateinit var edge: SwapGraphEdge
    private val operation = mock(AtomicSwapOperation::class.java)
    private val unusedArgs = mock(SwapFeeArgs::class.java)
    private val mapper = SwapOperationPayloadMapper(registry, service)
    private var operationArgs: SwapFeeArgs? = null

    @Test
    fun `recreated screen preserves reviewed net amounts fees slippage and wallet without requoting`() = runBlocking {
        prepare()
        val bufferedFee = 101.toBigInteger()
        val state = state(SwapDustCheckFee.MaxFeeWithMargin(bufferedFee))
        val payload = mapper.toPayload(state, metaAccountId = 42, returnToTab = true)
        assertEquals(SwapDustCheckFeePayload.MaxFeeWithMargin(bufferedFee), payload.dustCheckFee)
        `when`(service.resolveRoute(listOf(edge.routeId()), this)).thenReturn(listOf(edge))
        `when`(service.constructOperations(any() ?: unusedArgs)).thenAnswer {
            operationArgs = it.getArgument(0)
            listOf(operation)
        }
        val restored = SwapOperationPayloadMapper(registry, service).fromPayload(payload, this)
        assertEquals(state.quote.planksIn, restored.quote.planksIn)
        assertEquals(listOf(12.seconds), restored.quote.executionEstimate?.atomicOperationsEstimates)
        assertEquals(3.seconds, restored.quote.executionEstimate?.additionalBuffer)
        assertEquals(state.quote.planksOut, restored.quote.planksOut)
        assertEquals(state.quote.planksOut, restored.quote.quotedPath.netAmountOut)
        assertEquals(state.slippage, restored.slippage)
        assertEquals(state.dustCheckFee, restored.dustCheckFee)
        assertEquals(BigInteger.valueOf(17), restored.fee.segments.single().fee.serviceCommission!!.amount)
        assertEquals(BigInteger.valueOf(1950), restored.fee.segments.single().netFlow.amountOutMin)
        assertEquals(BigInteger.valueOf(1983), restored.fee.segments.single().netFlow.amountOut)
        assertEquals(42L, operationArgs!!.metaAccountId)
        assertEquals(listOf(edge.routeId()), restored.fee.route)
        assertEquals(BigInteger.valueOf(2000), operationArgs!!.executionPath.single().quotedSwapEdge.quote)
        assertEquals(BigInteger.valueOf(20), restored.quote.quotedPath.roughFeeEstimation.inAssetOut)
        assertEquals(BigInteger.valueOf(10), restored.quote.quotedPath.roughFeeEstimation.inAssetIn)
        assertEquals(state.fee.initialSubmissionFee.submissionOrigin, restored.fee.initialSubmissionFee.submissionOrigin)
        assertEquals(state.fee.totalFeeAmount(input), restored.fee.totalFeeAmount(input))
        verify(service).resolveRoute(listOf(edge.routeId()), this)
        verify(service).constructOperations(operationArgs!!)
        verifyNoMoreInteractions(service)
    }

    @Test
    fun `restoring confirmation rejects changed catalogue IDs for the same wallet route`() = runBlocking {
        prepare(external = true)
        val external = edge as ExchangerAGraphEdge
        val payload = mapper.toPayload(state(), metaAccountId = 42, returnToTab = true)
        assertEquals(SwapRouteEdgePayload.Exchange.ExchangerA(payAssetId = 31, receiveAssetId = 47), payload.quote.route.single().exchange)
        whenever(service.resolveRoute(listOf(edge.routeId()), this)).thenReturn(listOf(edge))
        val changedPair = external.pair.copy(remoteAssetOutId = 48)
        whenever(external.pair).thenReturn(changedPair)

        assertTrue(runCatching { mapper.fromPayload(payload, this) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `external deposit restores reviewed legacy and type 2 gas for signing and display without a new quote`() = runBlocking {
        prepare(external = true)
        whenever(input.type).thenReturn(Chain.Asset.Type.EvmNative)
        whenever(service.resolveRoute(listOf(edge.routeId()), this)).thenReturn(listOf(edge))
        whenever(service.constructOperations(any() ?: unusedArgs)).thenReturn(listOf(operation))
        val quotes = listOf(
            GasPricing.Legacy(gasPrice = 10.toBigInteger()),
            GasPricing.Eip1559(maxPriorityFeePerGas = BigInteger.ONE, maxFeePerGas = 11.toBigInteger(), expectedFeePerGas = 6.toBigInteger()),
        )
        for (pricing in quotes) {
            val fee = EvmFee(
                gasLimit = 21_000.toBigInteger(),
                gasPricing = pricing,
                submissionOrigin = SubmissionOrigin.singleOrigin(ByteArray(20) { 7 }),
                asset = input,
            )
            val state = state(submission = SubmissionFeeWithLabel(fee))
            val payload = mapper.toPayload(state, metaAccountId = 42, returnToTab = true)
            val restored = mapper.fromPayload(payload, this).fee
            assertEquals(fee, restored.initialSubmissionFee.fee)
            assertEquals(fee.amount, restored.totalFeeAmount(input))
            assertEquals(fee.displayAmount, restored.initialSubmissionFee.displayAmount)
            assertEquals(fee, restored.firstSegmentFee.constructDisplayData().components.single().fees.single())

            val segment = payload.fee.segments.single()
            val invalidFees = listOf(segment.submissionFee.copy(amount = fee.amount + BigInteger.ONE), segment.submissionFee.copy(gas = null))
            for (invalidFee in invalidFees) {
                val changed = segment.copy(submissionFee = invalidFee)
                val invalid = payload.copy(fee = payload.fee.copy(segments = listOf(changed)))
                assertTrue(runCatching { mapper.fromPayload(invalid, this) }.exceptionOrNull() is IllegalArgumentException)
            }
        }
    }

    @Test
    fun `payload account identities are isolated from the form and restored operation`() = runBlocking {
        prepare()
        val state = state()
        val payload = mapper.toPayload(state, metaAccountId = 42, returnToTab = true)
        state.fee.initialSubmissionFee.submissionOrigin.executingAccount[0] = 9
        state.fee.initialSubmissionFee.submissionOrigin.signingAccount[0] = 9
        val savedFee = payload.fee.segments.single().submissionFee
        assertArrayEquals(byteArrayOf(1), savedFee.executingAccount)
        assertArrayEquals(byteArrayOf(2), savedFee.signingAccount)

        `when`(service.resolveRoute(listOf(edge.routeId()), this)).thenReturn(listOf(edge))
        `when`(service.constructOperations(any() ?: unusedArgs)).thenReturn(listOf(operation))
        val restored = mapper.fromPayload(payload, this)
        assertEquals(SwapDustCheckFee.QuoteFee, restored.dustCheckFee)
        restored.fee.initialSubmissionFee.submissionOrigin.executingAccount[0] = 8
        restored.fee.initialSubmissionFee.submissionOrigin.signingAccount[0] = 8
        assertArrayEquals(byteArrayOf(1), savedFee.executingAccount)
        assertArrayEquals(byteArrayOf(2), savedFee.signingAccount)
    }

    @Test
    fun `review keeps the full provider range separate from the remaining transaction countdown`() = runBlocking {
        prepare(external = true)
        `when`(service.resolveRoute(listOf(edge.routeId()), this)).thenReturn(listOf(edge))
        `when`(service.constructOperations(any() ?: unusedArgs)).thenReturn(listOf(operation))
        val terminalTime = 1.minutes..15.minutes

        suspend fun restore(operationTimes: List<Duration>, buffer: Duration): SwapQuote {
            val state = state(
                executionEstimate = SwapExecutionEstimate.External(
                    atomicOperationsEstimates = operationTimes,
                    additionalBuffer = buffer,
                    depositTime = if (operationTimes.isEmpty()) null else 6.seconds,
                    providerTime = terminalTime
                ),
                terminalTime = terminalTime
            )
            return mapper.fromPayload(mapper.toPayload(state, 42, true), this).quote
        }

        val direct = restore(emptyList(), Duration.ZERO)
        assertEquals(terminalTime, direct.quotedPath.path.last().executionTime)
        assertEquals(terminalTime, (direct.executionEstimate as SwapExecutionEstimate.External).totalTimeRange())

        val withPrefix = restore(listOf(5.seconds, 7.seconds), 3.seconds)
        assertEquals(terminalTime, withPrefix.quotedPath.path.last().executionTime)
        val estimate = withPrefix.executionEstimate as SwapExecutionEstimate.External
        assertEquals(75.seconds..915.seconds, estimate.totalTimeRange())
        assertEquals(21.seconds, estimate.remainingTimeWhenExecuting(stepIndex = 0))
        assertEquals(16.seconds, estimate.remainingTimeWhenExecuting(stepIndex = 1))
    }

    @Test
    fun `restoring a quote without a duration keeps the estimate absent`() = runBlocking {
        prepare()
        val original = state()
        val withoutTime = SwapState(original.quote.copy(executionEstimate = null), original.fee, original.slippage)
        val payload = mapper.toPayload(withoutTime, 42, true)
        `when`(service.resolveRoute(listOf(edge.routeId()), this)).thenReturn(listOf(edge))
        `when`(service.constructOperations(any() ?: unusedArgs)).thenReturn(listOf(operation))

        assertNull(mapper.fromPayload(payload, this).quote.executionEstimate)
    }

    @Test
    fun `restoring a floating receive quote preserves the amount entered for the next request`() = runBlocking {
        prepare(external = true)
        val state = state()
        val requested = 100_000_000.toBigInteger()
        val estimated = 99_999_997.toBigInteger()
        val direction = SwapDirection.SPECIFIED_OUT
        val quote = state.quote.copy(
            direction = direction,
            requestedAmount = requested,
            amountOut = output.withAmount(estimated),
            quotedPath = QuotedPath(
                direction = direction,
                path = listOf(
                    QuotedEdge(
                        quotedAmount = estimated,
                        quote = state.quote.planksIn,
                        edge = edge,
                        simulation = ChangeNowSimulation.WARNING,
                        providerWarning = "Slow network",
                    )
                ),
                roughFeeEstimation = PathRoughFeeEstimation.zero(),
                netAmountOut = estimated,
                requestedAmount = requested,
            ),
        )
        val payload = mapper.toPayload(SwapState(quote = quote, fee = state.fee, slippage = state.slippage), 42, returnToTab = true)
        `when`(service.resolveRoute(listOf(edge.routeId()), this)).thenReturn(listOf(edge))
        `when`(service.constructOperations(any() ?: unusedArgs)).thenReturn(listOf(operation))

        val restored = mapper.fromPayload(payload, this).quote
        assertEquals(ChangeNowSimulation.WARNING, payload.quote.simulation)
        assertEquals(ChangeNowSimulation.WARNING, restored.simulation)
        assertEquals("Slow network", restored.quotedPath.path.single().providerWarning)
        assertEquals(requested, restored.requestedAmount)
        assertEquals(estimated, restored.planksOut)
    }

    @Test
    fun `changed operation boundaries cannot silently replace reviewed route`() = runBlocking {
        prepare()
        val payload = mapper.toPayload(state(), 42, true)
        `when`(service.resolveRoute(listOf(edge.routeId()), this)).thenReturn(listOf(edge))
        `when`(service.constructOperations(any() ?: unusedArgs)).thenReturn(emptyList())
        assertTrue(runCatching { mapper.fromPayload(payload, this) }.exceptionOrNull() is IllegalArgumentException)
    }

    private fun prepare(external: Boolean = false) {
        edge = if (external) {
            val pair = ExchangerASwapPair(assetIn = input, assetOut = output, remoteAssetInId = 31, remoteAssetOutId = 47)
            mock(ExchangerAGraphEdge::class.java).also {
                whenever(it.pair).thenReturn(pair)
                whenever(it.exchangeType).thenReturn(SwapExchangeType.EXCHANGER_A)
            }
        } else {
            mock(SwapGraphEdge::class.java).also { whenever(it.exchangeType).thenReturn(SwapExchangeType.ASSET_CONVERSION) }
        }
        val chain = mock(Chain::class.java)
        `when`(chain.assetsById).thenReturn(mapOf(0 to input, 2 to output))
        `when`(registry.chainsById).thenReturn(MutableStateFlow(mapOf("chain" to chain)))
        val inputId = input.fullId
        val outputId = output.fullId
        `when`(edge.from).thenReturn(inputId)
        `when`(edge.to).thenReturn(outputId)
        `when`(operation.assetIn).thenReturn(inputId)
        `when`(operation.assetOut).thenReturn(outputId)
    }

    private fun state(
        dustCheckFee: SwapDustCheckFee = SwapDustCheckFee.QuoteFee,
        executionEstimate: SwapExecutionEstimate = SwapExecutionEstimate.OnChain(atomicOperationsEstimates = listOf(12.seconds), additionalBuffer = 3.seconds),
        terminalTime: ClosedRange<Duration>? = null,
        submission: SubmissionFeeWithLabel = SubmissionFeeWithLabel(
            SubstrateFee(amount = BigInteger.valueOf(3), submissionOrigin = SubmissionOrigin(byteArrayOf(1), byteArrayOf(2)), asset = input)
        ),
    ): SwapState {
        val fee = object : AtomicSwapOperationFee {
            override val submissionFee = submission
            override val serviceCommission = SubstrateFeeBase(BigInteger.valueOf(17), output)
            override val postSubmissionFees = AtomicSwapOperationFee.PostSubmissionFees()
            override fun constructDisplayData() = AtomicOperationFeeDisplayData(
                listOf(AtomicOperationFeeDisplayData.SwapFeeComponentDisplay.network(submission))
            )
        }
        val quote = SwapQuote(
            input.withAmount(BigInteger.valueOf(1000)),
            output.withAmount(BigInteger.valueOf(1983)),
            0.01.fractions,
            QuotedPath(
                SwapDirection.SPECIFIED_IN,
                listOf(QuotedEdge(BigInteger.valueOf(1000), BigInteger.valueOf(2000), edge, terminalTime)),
                PathRoughFeeEstimation(BigInteger.valueOf(20), BigInteger.valueOf(10)),
                netAmountOut = BigInteger.valueOf(1983),
                requestedAmount = BigInteger.valueOf(1000),
            ),
            executionEstimate,
            SwapDirection.SPECIFIED_IN,
            requestedAmount = BigInteger.valueOf(1000),
        )
        return SwapState(
            quote,
            SwapFee(
                listOf(
                    SwapFee.SwapSegment(
                        fee,
                        operation,
                        SwapFee.SwapSegment.SegmentNetFlow(BigInteger.valueOf(1000), BigInteger.valueOf(1983), BigInteger.valueOf(1950))
                    )
                ),
                SubstrateFeeBase(BigInteger.ZERO, input),
                SwapMaxAdditionalAmountDeduction(BigInteger.valueOf(100)),
                route = listOf(edge.routeId())
            ),
            0.005.fractions,
            dustCheckFee
        )
    }

    private fun asset(id: Int) = mock(Chain.Asset::class.java).also {
        `when`(it.chainId).thenReturn("chain")
        `when`(it.id).thenReturn(id)
    }
}
