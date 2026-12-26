package io.novafoundation.nova.feature_swap_impl.domain

import io.novafoundation.nova.runtime.ext.Geneses
import io.novafoundation.nova.test_shared.whenever
import io.novafoundation.nova.feature_wallet_api.domain.model.withAmount
import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExecutionEstimate
import io.novafoundation.nova.feature_swap_api.domain.model.routeId
import io.novafoundation.nova.feature_swap_impl.domain.swap.RouteScope
import io.novafoundation.nova.feature_swap_impl.domain.swap.forRoutes
import io.novafoundation.nova.feature_swap_impl.domain.swap.forQuotedRoute

import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedPath

import io.novafoundation.nova.common.utils.Fraction
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote

import io.novafoundation.nova.feature_swap_api.domain.swap.SwapAmountInputConstraints
import io.novafoundation.nova.common.view.input.DecimalInputConstraints
import io.novafoundation.nova.feature_swap_impl.domain.swap.inputConstraintsForPair
import io.novafoundation.nova.feature_swap_api.domain.model.OnChainSwapEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapRestrictionKind
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapFlowSession
import io.novafoundation.nova.feature_swap_impl.domain.swap.RealSwapService.Companion.externalConnections
import kotlinx.coroutines.plus
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraphEdge
import io.novafoundation.nova.feature_swap_impl.domain.swap.outputCommission
import io.novafoundation.nova.feature_swap_impl.domain.swap.operationPrototypes
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.QuotedAmounts
import io.novafoundation.nova.common.utils.asPrecision
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperationPrototype
import io.novafoundation.nova.feature_swap_core_api.data.paths.PathFeeEstimator
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.PathRoughFeeEstimation
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedEdge
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.exchangerA.ExchangerAAssetExchange
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerASource
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAQuoteRepository
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAAmountConstraints
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAPayLimits
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAQuoteArgs
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAQuoteResult
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue.ExchangerASwapPair
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue.ExchangerACatalogue
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetWithAmount
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.feature_swap_impl.domain.swap.QuoteProviderException.DepositLimit
import android.util.Log
import io.novafoundation.nova.common.utils.graph.Graph
import io.novafoundation.nova.common.utils.graph.create
import io.novafoundation.nova.common.utils.graph.Path
import io.novafoundation.nova.common.utils.graph.WeightedEdge
import io.novafoundation.nova.common.utils.graph.EdgeVisitFilter
import io.novafoundation.nova.feature_swap_core.domain.paths.RealPathQuoterFactory
import io.novafoundation.nova.feature_swap_core_api.data.primitive.errors.SwapQuoteException
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.QuotableEdge
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.io.IOException
import java.math.BigInteger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertSame
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import io.novafoundation.nova.runtime.repository.ChainStateRepository
import kotlinx.coroutines.CancellationException
import io.novafoundation.nova.feature_swap_impl.domain.swap.estimatedDepositTime
import io.novafoundation.nova.feature_swap_impl.domain.swap.executionEstimate
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.Mockito.verify
import org.mockito.Mockito.times
import org.mockito.Mockito.mockStatic

class SwapQuoteErrorsTest {

    private val input = asset(0)

    private val output = asset(2)

    private val depositFees = mock(SwapDepositFeeEstimator::class.java)

    private val catalogue = mock(ExchangerACatalogue::class.java)

    private val quotes = mock(ExchangerAQuoteRepository::class.java)

    private val source = mock(ExchangerASource::class.java)

    private val constraints = ExchangerAAmountConstraints()

    private val exchange = ExchangerAAssetExchange(
        catalogue = catalogue,
        quotes = quotes,
        constraints = constraints,
        source = source,
        depositFees = depositFees
    )

    private val cache = TestComputationalCache()

    private val factory = RealPathQuoterFactory(cache)

    @Test
    fun `form limits follow the direct deposit pair and reset for an on-chain destination`() = runBlocking {
        val tao = asset(0)
        `when`(tao.chainId).thenReturn(Chain.Geneses.BITTENSOR)
        `when`(tao.precision).thenReturn(9.asPrecision())
        `when`(input.precision).thenReturn(12.asPrecision())

        val pair = ExchangerASwapPair(assetIn = input, assetOut = tao, remoteAssetInId = input.id, remoteAssetOutId = tao.id)
        `when`(catalogue.availablePairs()).thenReturn(listOf(pair))
        val connections = exchange.availableDirectSwapConnections()

        val prototype = mock(AtomicSwapOperationPrototype::class.java)
        val prefix = onChainEdge(output, input, prototype, rate = 1)
        val graph = Graph.create(listOf(prefix) + connections)
        val filter = EdgeVisitFilter<SwapGraphEdge> { _, _ -> true }
        val direct = exchange.inputConstraintsForPair(input, tao, graph, filter)
        assertEquals(DecimalInputConstraints.Bounded(8, 15), direct.pay)
        assertEquals(DecimalInputConstraints.Bounded(8, 15), direct.receive)

        `when`(output.precision).thenReturn(12.asPrecision())
        val routed = exchange.inputConstraintsForPair(output, tao, graph, filter)
        assertEquals(DecimalInputConstraints.FractionOnly(12), routed.pay)
        assertEquals(direct.receive, routed.receive)

        fun quote(edges: List<SwapGraphEdge>): SwapQuote {
            val path = QuotedPath(
                SwapDirection.SPECIFIED_IN,
                edges.map { QuotedEdge(BigInteger.TEN, BigInteger.ONE, it) },
                PathRoughFeeEstimation.zero(),
                netAmountOut = BigInteger.ONE,
                requestedAmount = BigInteger.TEN,
            )
            return SwapQuote(
                amountIn = ChainAssetWithAmount(input, BigInteger.TEN),
                amountOut = ChainAssetWithAmount(tao, BigInteger.ONE),
                priceImpact = Fraction.ZERO,
                quotedPath = path,
                executionEstimate = null,
                direction = path.direction,
                requestedAmount = BigInteger.TEN,
            )
        }

        assertEquals(direct, direct.forQuotedRoute(null))
        assertEquals(direct, direct.forQuotedRoute(quote(connections)))
        assertEquals(routed, direct.forQuotedRoute(quote(listOf(prefix) + connections)))

        assertEquals(SwapAmountInputConstraints(), direct.forQuotedRoute(quote(listOf(prefix))))
        assertEquals(SwapAmountInputConstraints(), routed.forQuotedRoute(quote(listOf(prefix))))
        assertEquals(SwapAmountInputConstraints(), exchange.inputConstraintsForPair(input, output, graph, filter))
        assertEquals(direct.receive, exchange.inputConstraintsForPair(null, tao, graph, filter).receive)
    }

    @Test
    fun `reverse direction limits follow the catalogue and do not leak into unrelated on-chain swaps`() = runBlocking {
        val tao = asset(0)
        whenever(tao.chainId).thenReturn(Chain.Geneses.BITTENSOR)
        whenever(tao.precision).thenReturn(9.asPrecision())
        whenever(input.precision).thenReturn(10.asPrecision())
        val pair = ExchangerASwapPair(assetIn = tao, assetOut = input, remoteAssetInId = tao.id, remoteAssetOutId = input.id)
        whenever(catalogue.availablePairs()).thenReturn(listOf(pair))
        val connections = exchange.availableDirectSwapConnections()

        val filter = EdgeVisitFilter<SwapGraphEdge> { _, _ -> true }
        val graph = Graph.create(connections)
        val reverse = exchange.inputConstraintsForPair(tao, input, graph, filter)

        assertEquals(DecimalInputConstraints.Bounded(maxFractionDigits = 8, maxIntegerDigits = 15), reverse.pay)
        assertEquals(reverse.pay, reverse.receive)
        assertEquals(SwapAmountInputConstraints(), exchange.inputConstraintsForPair(input, tao, graph, filter))
        assertEquals(SwapAmountInputConstraints(), exchange.inputConstraintsForPair(output, input, graph, filter))

        val prototype = mock(AtomicSwapOperationPrototype::class.java)
        val native = onChainEdge(tao, input, prototype, rate = 1)
        val parallel = Graph.create(connections + native)
        assertEquals(SwapAmountInputConstraints(), exchange.inputConstraintsForPair(tao, input, parallel, filter))

        val blockedNative = EdgeVisitFilter<SwapGraphEdge> { edge, _ -> edge != native }
        assertEquals(reverse, exchange.inputConstraintsForPair(tao, input, parallel, blockedNative))
    }

    @Test
    fun `network failure is preserved instead of reported as insufficient liquidity`() = runBlocking<Unit> {
        mockStatic(Log::class.java).use {
            val failure = IOException("offline")
            val quoter = factory.create(flowOf(Graph.create(listOf(edge { throw failure }))), this, null, null)
            assertSame(failure, runCatching { quoter.findBestPath(input, output, BigInteger.TEN, SwapDirection.SPECIFIED_IN) }.exceptionOrNull())
        }
    }

    @Test
    fun `a successful alternative route survives another pool failing`() = runBlocking<Unit> {
        mockStatic(Log::class.java).use {
            val quoter = factory.create(flowOf(Graph.create(listOf(edge { throw IOException() }, edge { BigInteger.valueOf(25) }))), this, null, null)
            assertEquals(1, quoter.findBestPath(input, output, BigInteger.TEN, SwapDirection.SPECIFIED_IN).candidates.size)
        }
    }

    @Test
    fun `review requotes the selected pool even when a different provider offers a better rate`() = runBlocking<Unit> {
        val prototype = mock(AtomicSwapOperationPrototype::class.java)
        val onChain = onChainEdge(input, output, prototype, rate = 2)
        val delegate = mock(SwapGraphEdge::class.java)
        var externalRequests = 0
        val external = object : SwapGraphEdge by delegate {
            override val from = input.fullId
            override val to = output.fullId
            override val exchangeType = SwapExchangeType.EXCHANGER_A

            override suspend fun quoteAmounts(amount: BigInteger, direction: SwapDirection, isIntermediate: Boolean): QuotedAmounts {
                externalRequests++
                val rate = 4.toBigInteger()
                val counterpart = when (direction) {
                    SwapDirection.SPECIFIED_IN -> amount * rate
                    SwapDirection.SPECIFIED_OUT -> amount / rate
                }
                return QuotedAmounts(amount, counterpart)
            }
        }
        val graph = flowOf(Graph.create(listOf(onChain, external)))
        val visit = EdgeVisitFilter<SwapGraphEdge> { _, _ -> true }
        val form = factory.create(graph, this, null, visit.forRoutes(RouteScope.All))
        val review = factory.create(graph, this, null, visit.forRoutes(RouteScope.Selected(listOf(onChain.routeId()))))

        mockStatic(Log::class.java).use {
            for (direction in SwapDirection.values()) {
                val amount = 100.toBigInteger()
                val best = form.findBestPath(input, output, amount, direction).bestPath
                assertSame(external, best.path.single().edge)
                val requestsBeforeReview = externalRequests

                val reviewed = review.findBestPath(input, output, amount, direction).bestPath
                assertSame(onChain, reviewed.path.single().edge)
                assertEquals(requestsBeforeReview, externalRequests)
            }
        }
    }

    @Test
    fun `a cheaper buy route cannot win by delivering less than requested`() = runBlocking<Unit> {
        fun route(amountIn: Long, amountOut: Long) = object : QuotableEdge by edge({ BigInteger.ONE }) {
            override suspend fun quoteAmounts(amount: BigInteger, direction: SwapDirection, isIntermediate: Boolean): QuotedAmounts {
                return QuotedAmounts(specified = amountOut.toBigInteger(), counterpart = amountIn.toBigInteger())
            }
        }
        val exact = route(amountIn = 100, amountOut = 50)
        val partial = route(amountIn = 90, amountOut = 49)
        val generous = route(amountIn = 101, amountOut = 60)

        mockStatic(Log::class.java).use {
            suspend fun best(vararg edges: QuotableEdge): QuotableEdge {
                val quoter = factory.create(flowOf(Graph.create(edges.toList())), this, null, null)
                return quoter.findBestPath(input, output, 50.toBigInteger(), SwapDirection.SPECIFIED_OUT).bestPath.path.single().edge
            }
            assertSame(exact, best(partial, exact))
            assertSame(generous, best(exact, generous))
            assertSame(partial, best(partial))
        }
    }

    @Test
    fun `no route is distinct from a route without liquidity`() = runBlocking<Unit> {
        mockStatic(Log::class.java).use {
            val noRoute = factory.create(flowOf(Graph.create(emptyList<QuotableEdge>())), this, null, null)
            assertSame(
                SwapQuoteException.NoRoute,
                runCatching { noRoute.findBestPath(input, output, BigInteger.TEN, SwapDirection.SPECIFIED_IN) }.exceptionOrNull()
            )
            val noLiquidity = factory.create(flowOf(Graph.create(listOf(edge { throw SwapQuoteException.NotEnoughLiquidity }))), this, null, null)
            assertSame(
                SwapQuoteException.NotEnoughLiquidity,
                runCatching { noLiquidity.findBestPath(input, output, BigInteger.TEN, SwapDirection.SPECIFIED_IN) }.exceptionOrNull()
            )
        }
    }

    @Test
    fun `a replacement pool with the same graph size supplies the next quote`() = runBlocking<Unit> {
        val first = edge { 20.toBigInteger() }
        val replacement = edge { 30.toBigInteger() }
        val graphs = MutableStateFlow(Graph.create(listOf(first)))
        val quoter = factory.create(graphs, this, null, null)

        mockStatic(Log::class.java).use {
            val initial = quoter.findBestPath(input, output, BigInteger.TEN, SwapDirection.SPECIFIED_IN).bestPath
            assertSame(first, initial.path.single().edge)
            assertEquals(20.toBigInteger(), initial.netAmountOut)

            graphs.value = Graph.create(listOf(replacement))
            val updated = quoter.findBestPath(input, output, BigInteger.TEN, SwapDirection.SPECIFIED_IN).bestPath
            assertSame(replacement, updated.path.single().edge)
            assertEquals(30.toBigInteger(), updated.netAmountOut)

            graphs.value = Graph.create(listOf(first))
            val restored = quoter.findBestPath(input, output, BigInteger.TEN, SwapDirection.SPECIFIED_IN).bestPath
            assertSame(first, restored.path.single().edge)
            assertEquals(20.toBigInteger(), restored.netAmountOut)
        }
    }

    @Test
    fun `account-specific visit filters never reuse another quoters paths`() = runBlocking<Unit> {
        mockStatic(Log::class.java).use {
            val graph = flowOf(Graph.create(listOf(edge { BigInteger.TEN })))
            factory.create(graph, this, null, null).findBestPath(input, output, BigInteger.ONE, SwapDirection.SPECIFIED_IN)
            val blocked = factory.create(graph, this, null, EdgeVisitFilter { _, _ -> false })
            assertSame(
                SwapQuoteException.NoRoute,
                runCatching { blocked.findBestPath(input, output, BigInteger.ONE, SwapDirection.SPECIFIED_IN) }.exceptionOrNull()
            )
        }
    }

    @Test
    fun `a provider refusal blocks all its pairs until the next directions load`() = runBlocking<Unit> {
        val pairs = listOf(
            ExchangerASwapPair(assetIn = input, assetOut = output, remoteAssetInId = input.id, remoteAssetOutId = output.id),
            ExchangerASwapPair(assetIn = asset(1), assetOut = output, remoteAssetInId = 1, remoteAssetOutId = output.id),
        )
        `when`(catalogue.availablePairs()).thenReturn(pairs)
        var blockedAtEntry = false
        `when`(source.requireRegionAccess()).thenAnswer {
            if (blockedAtEntry) throw SwapRegionUnavailableException()
            Unit
        }
        val formScope = this + SwapFlowSession("first")
        val pickerScope = this + SwapFlowSession("first")
        val open = cache.externalConnections(formScope).getOrCompute(exchange)
        assertEquals(listOf(SwapRestrictionKind.NONE, SwapRestrictionKind.NONE), open.map { it.restrictionKind.value })

        val refused = SwapRegionUnavailableException()
        `when`(quotes.quote(any())).thenAnswer { throw refused }
        assertSame(refused, runCatching { open.first().quote(BigInteger.ONE, SwapDirection.SPECIFIED_IN) }.exceptionOrNull())
        val cached = cache.externalConnections(pickerScope).getOrCompute(exchange)
        assertEquals(listOf(SwapRestrictionKind.REGION, SwapRestrictionKind.REGION), cached.map { it.restrictionKind.value })
        val secondFailure = runCatching { cached.last().quote(BigInteger.ONE, SwapDirection.SPECIFIED_IN) }.exceptionOrNull()
        assertTrue(secondFailure is SwapRegionUnavailableException)
        verify(quotes).quote(any())
        verify(source).requireRegionAccess()

        blockedAtEntry = true
        val denied = cache.externalConnections(this + SwapFlowSession("second")).getOrCompute(exchange)
        assertEquals(listOf(SwapRestrictionKind.REGION, SwapRestrictionKind.REGION), denied.map { it.restrictionKind.value })
        blockedAtEntry = false
        val reopened = cache.externalConnections(this + SwapFlowSession("third")).getOrCompute(exchange)
        assertEquals(listOf(SwapRestrictionKind.NONE, SwapRestrictionKind.NONE), reopened.map { it.restrictionKind.value })
        verify(source, times(3)).requireRegionAccess()
    }

    @Test
    fun `deposit limits on a receive quote are reported in the deposit asset`() = runBlocking<Unit> {
        val pair = ExchangerASwapPair(assetIn = input, assetOut = output, remoteAssetInId = input.id, remoteAssetOutId = output.id)
        `when`(catalogue.availablePairs()).thenReturn(listOf(pair))
        val edge = exchange.availableDirectSwapConnections().single()

        suspend fun quoteWithLimit(reason: ExchangerAQuoteResult.OutOfRange.Reason, maximum: BigInteger?): Throwable? {
            val args = ExchangerAQuoteArgs(pair = pair, amount = BigInteger.TEN, swapDirection = SwapDirection.SPECIFIED_OUT)
            val result = ExchangerAQuoteResult.OutOfRange(args, ExchangerAPayLimits(BigInteger.ONE, maximum), reason)
            `when`(quotes.quote(args)).thenReturn(result)
            return runCatching { edge.quote(args.amount, args.swapDirection) }.exceptionOrNull()
        }

        val minimum = quoteWithLimit(ExchangerAQuoteResult.OutOfRange.Reason.BELOW_MINIMUM, null) as DepositLimit.BelowMinimum
        assertSame(input, minimum.asset)
        assertEquals(BigInteger.ONE, minimum.minimum)

        for (maximum in listOf(BigInteger.TEN, null)) {
            val limit = quoteWithLimit(ExchangerAQuoteResult.OutOfRange.Reason.ABOVE_MAXIMUM, maximum) as DepositLimit.AboveMaximum
            assertSame(input, limit.asset)
            assertEquals(maximum, limit.maximum)
        }
    }

    @Test
    fun `terminal exchange quotes the intermediate deposit in both directions`() = runBlocking<Unit> {
        val bridge = asset(1)
        `when`(bridge.precision).thenReturn(10.asPrecision())
        val pair = ExchangerASwapPair(assetIn = bridge, assetOut = output, remoteAssetInId = bridge.id, remoteAssetOutId = output.id)
        `when`(catalogue.availablePairs()).thenReturn(listOf(pair))
        val terminal = exchange.availableDirectSwapConnections().single()
        val prefix = object : QuotableEdge {
            override val from = input.fullId
            override val to = bridge.fullId
            override fun weightForAppendingTo(path: Path<WeightedEdge<FullChainAssetId>>) = 100
            override suspend fun quote(amount: BigInteger, direction: SwapDirection) =
                if (direction == SwapDirection.SPECIFIED_IN) amount * 2.toBigInteger() else amount / 2.toBigInteger()
        }
        val charger = mock(AtomicSwapOperationPrototype::class.java)
        `when`(charger.serviceCommissionIncludedIn(1080.toBigInteger())).thenReturn(50.toBigInteger())
        `when`(charger.serviceCommissionToAddOnTop(1000.toBigInteger())).thenReturn(50.toBigInteger())
        val fees = object : PathFeeEstimator<QuotableEdge> {
            override suspend fun roughlyEstimateFee(path: Path<QuotedEdge<QuotableEdge>>, direction: SwapDirection) = PathRoughFeeEstimation.zero()
            override suspend fun outputCommission(path: Path<QuotableEdge>) =
                path.indexOf(prefix).takeIf { it >= 0 }?.let { IndexedValue(it, charger) }
        }
        val duration = 10.minutes..60.minutes
        val requests = mutableListOf<ExchangerAQuoteArgs>()
        `when`(quotes.quote(any())).thenAnswer { call ->
            val args = call.getArgument<ExchangerAQuoteArgs>(0)
            requests += args
            ExchangerAQuoteResult.Quote(
                args = args,
                limits = ExchangerAPayLimits(min = BigInteger.ONE, max = null),
                amountIn = bridge.withAmount(if (args.swapDirection == SwapDirection.SPECIFIED_IN) args.amount else 1000.toBigInteger()),
                amountOut = output.withAmount(21.toBigInteger()),
                depositFee = null,
                withdrawalFee = null,
                executionTime = duration,
                warning = "Network delay",
                simulation = ChangeNowSimulation.WARNING,
            )
        }
        mockStatic(Log::class.java).use {
            val graph = Graph.create(listOf(prefix, terminal))
            val quoter = factory.create(flowOf(graph), this, fees, null)
            val sell = quoter.findBestPath(input, output, 540.toBigInteger(), SwapDirection.SPECIFIED_IN).bestPath
            assertEquals(ChangeNowSimulation.DISABLED, sell.path.first().simulation)
            assertEquals(ChangeNowSimulation.WARNING, sell.path.last().simulation)
            assertEquals("Network delay", sell.path.last().providerWarning)
            assertEquals(duration, sell.path.last().executionTime)
            assertEquals(1000.toBigInteger(), sell.path.last().quotedAmount)
            assertEquals(21.toBigInteger(), sell.path.last().quote)
            val buy = quoter.findBestPath(input, output, 20.toBigInteger(), SwapDirection.SPECIFIED_OUT).bestPath
            assertEquals(ChangeNowSimulation.DISABLED, buy.path.first().simulation)
            assertEquals(ChangeNowSimulation.WARNING, buy.path.last().simulation)
            assertEquals("Network delay", buy.path.last().providerWarning)
            assertEquals(duration, buy.path.last().executionTime)
            assertEquals(21.toBigInteger(), buy.path.last().quotedAmount)
            assertEquals(525.toBigInteger(), buy.path.first().quote)
            quoter.findBestPath(bridge, output, 1030.toBigInteger(), SwapDirection.SPECIFIED_IN)
            assertEquals(listOf(1000, 20, 1030).map { it.toBigInteger() }, requests.map { it.amount })
        }
    }

    @Test
    fun `countdown adds a deposit block to grouped operations while the full estimate includes the provider range`() = runBlocking<Unit> {
        val duration = 10.minutes..60.minutes
        val delegate = mock(AtomicSwapOperationPrototype::class.java)
        val operation = object : AtomicSwapOperationPrototype by delegate {
            override suspend fun maximumExecutionTime() = 27.seconds
        }
        val bridge = asset(1)
        `when`(output.chainId).thenReturn("deposit")
        val first = onChainEdge(input, bridge, operation, rate = 1)
        val second = onChainEdge(bridge, output, operation, rate = 1, appendTo = operation)
        val prefix = listOf(first, second).map { QuotedEdge<SwapGraphEdge>(quotedAmount = BigInteger.ONE, quote = BigInteger.ONE, edge = it) }
        val external = mock(SwapGraphEdge::class.java)
        val depositAsset = output.fullId
        `when`(external.from).thenReturn(depositAsset)
        val terminal = QuotedEdge(quotedAmount = BigInteger.ONE, quote = BigInteger.ONE, edge = external, executionTime = duration)
        val chainStateRepository = mock(ChainStateRepository::class.java)
        `when`(chainStateRepository.expectedBlockTimeInMillis(depositAsset.chainId)).thenReturn(6000.toBigInteger())

        val direct = listOf(terminal).executionEstimate(chainStateRepository) as SwapExecutionEstimate.External
        assertEquals(duration, direct.totalTimeRange())
        val onChain = prefix.executionEstimate(chainStateRepository)
        assertEquals(30.seconds, onChain.remainingTimeWhenExecuting(stepIndex = 0))
        val mixed = (prefix + terminal).executionEstimate(chainStateRepository) as SwapExecutionEstimate.External
        assertEquals((10.minutes + 30.seconds)..(60.minutes + 30.seconds), mixed.totalTimeRange())
        assertEquals(36.seconds, mixed.remainingTimeWhenExecuting(stepIndex = 0))

        val unknown = QuotedEdge(quotedAmount = BigInteger.ONE, quote = BigInteger.ONE, edge = external)
        val withoutProviderTime = (prefix + unknown).executionEstimate(chainStateRepository) as SwapExecutionEstimate.External
        assertEquals(null, withoutProviderTime.totalTimeRange())
        assertEquals(36.seconds, withoutProviderTime.remainingTimeWhenExecuting(stepIndex = 0))

        val simulated = QuotedEdge(
            quotedAmount = BigInteger.ONE,
            quote = BigInteger.ONE,
            edge = external,
            executionTime = duration,
            simulation = ChangeNowSimulation.WARNING
        )
        val simulation = (prefix + simulated).executionEstimate(chainStateRepository)
        assertEquals(30.seconds, simulation.remainingTimeWhenExecuting(stepIndex = 0))
        verify(chainStateRepository, times(2)).expectedBlockTimeInMillis(depositAsset.chainId)
    }

    @Test
    fun `deposit time lookup is optional and propagates cancellation`() = runBlocking {
        val chainStateRepository = mock(ChainStateRepository::class.java)
        val cancelled = CancellationException()
        `when`(chainStateRepository.expectedBlockTimeInMillis("deposit"))
            .thenThrow(IllegalStateException("Runtime unavailable"))
            .thenThrow(cancelled)

        mockStatic(Log::class.java).use {
            assertEquals(null, chainStateRepository.estimatedDepositTime("deposit"))
            val result = runCatching { chainStateRepository.estimatedDepositTime("deposit") }
            assertSame(cancelled, result.exceptionOrNull())
        }
    }

    @Test
    fun `commission passes through a regular next edge in its own units once for the entire grouped operation`() = runBlocking<Unit> {
        val first = asset(3)
        val second = asset(4)
        val charger = mock(AtomicSwapOperationPrototype::class.java)
        val transfer = mock(AtomicSwapOperationPrototype::class.java)
        `when`(charger.chargesServiceFee).thenReturn(true)
        `when`(charger.serviceCommissionIncludedIn(any())).thenReturn(10.toBigInteger())
        `when`(charger.serviceCommissionToAddOnTop(any())).thenReturn(10.toBigInteger())

        val hopA = onChainEdge(input, first, charger, rate = 1)
        val hopB = onChainEdge(first, second, charger, rate = 1, appendTo = charger)
        val tail = onChainEdge(second, output, transfer, rate = 3)
        val path: Path<SwapGraphEdge> = listOf(hopA, hopB, tail)
        val fees = object : PathFeeEstimator<SwapGraphEdge> {
            override suspend fun outputCommission(path: Path<SwapGraphEdge>) = path.outputCommission()
            override suspend fun roughlyEstimateFee(path: Path<QuotedEdge<SwapGraphEdge>>, direction: SwapDirection) = PathRoughFeeEstimation.zero()
        }
        assertEquals(listOf(1, 2), path.operationPrototypes().map { it.index })
        assertEquals(1, path.outputCommission()?.index)

        mockStatic(Log::class.java).use {
            val quoter = factory.create(flowOf(Graph.create(path)), this, fees, null)
            val sell = quoter.findBestPath(input, output, 100.toBigInteger(), SwapDirection.SPECIFIED_IN).bestPath
            assertEquals(listOf(100, 100, 90).map { it.toBigInteger() }, sell.path.map { it.quotedAmount })
            assertEquals(270.toBigInteger(), sell.netAmountOut)

            val buy = quoter.findBestPath(input, output, 270.toBigInteger(), SwapDirection.SPECIFIED_OUT).bestPath
            assertEquals(listOf(100, 100, 270).map { it.toBigInteger() }, buy.path.map { it.quotedAmount })
            assertEquals(100.toBigInteger(), buy.path.first().quote)
            assertEquals(270.toBigInteger(), buy.netAmountOut)

            val directSell = quoter.findBestPath(input, first, 100.toBigInteger(), SwapDirection.SPECIFIED_IN).bestPath
            assertEquals(100.toBigInteger(), directSell.path.single().quote)
            assertEquals(90.toBigInteger(), directSell.netAmountOut)
            val directBuy = quoter.findBestPath(input, first, 90.toBigInteger(), SwapDirection.SPECIFIED_OUT).bestPath
            assertEquals(100.toBigInteger(), directBuy.path.single().quote)
            assertEquals(90.toBigInteger(), directBuy.netAmountOut)
        }

        // A future external operation in the middle must also break the on-chain batch.
        val external = mock(SwapGraphEdge::class.java)
        val split = listOf(hopA, external, hopB)
        assertEquals(listOf(0, 2), split.operationPrototypes().map { it.index })
        assertEquals(2, split.outputCommission()?.index)
    }

    private fun onChainEdge(
        from: Chain.Asset,
        to: Chain.Asset,
        operation: AtomicSwapOperationPrototype,
        rate: Int,
        appendTo: AtomicSwapOperationPrototype? = null
    ): OnChainSwapEdge {
        val delegate = mock(OnChainSwapEdge::class.java)
        return object : OnChainSwapEdge by delegate {
            override val from = from.fullId
            override val to = to.fullId
            override val exchangeType = SwapExchangeType.HYDRATION
            override suspend fun beginOperationPrototype() = operation
            override suspend fun appendToOperationPrototype(currentTransaction: AtomicSwapOperationPrototype) =
                operation.takeIf { currentTransaction === appendTo }
            override suspend fun quoteAmounts(amount: BigInteger, direction: SwapDirection, isIntermediate: Boolean): QuotedAmounts {
                val other = if (direction == SwapDirection.SPECIFIED_IN) amount * rate.toBigInteger() else amount / rate.toBigInteger()
                return QuotedAmounts(amount, other)
            }
        }
    }

    private fun edge(quote: suspend () -> BigInteger) = object : QuotableEdge {
        override val from = input.fullId
        override val to = output.fullId
        override fun weightForAppendingTo(path: Path<WeightedEdge<FullChainAssetId>>) = 100
        override suspend fun quote(amount: BigInteger, direction: SwapDirection) = quote()
    }

    private fun asset(id: Int) = mock(Chain.Asset::class.java).also {
        `when`(it.chainId).thenReturn("chain")
        `when`(it.id).thenReturn(id)
    }
}
