package io.novafoundation.nova.feature_swap_impl.domain.swap

import org.mockito.Mockito.verifyNoInteractions
import io.novafoundation.nova.common.utils.graph.Graph
import io.novafoundation.nova.common.utils.graph.create
import kotlinx.coroutines.flow.flowOf
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.common.utils.asPrecision
import io.novafoundation.nova.feature_wallet_api.domain.model.Token
import io.novafoundation.nova.feature_wallet_api.domain.model.CoinRateChange
import io.novafoundation.nova.feature_wallet_api.domain.model.withAmount
import io.novafoundation.nova.feature_currency_api.domain.model.Currency
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperationPrototype
import io.novafoundation.nova.feature_swap_api.domain.model.SwapRestrictionKind
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.QuotedAmounts
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAQuoteArgs
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAQuoteResult
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAPayLimits
import io.novafoundation.nova.runtime.ext.Geneses
import java.math.BigDecimal
import kotlin.time.Duration
import io.novafoundation.nova.core_db.model.SwapLocal
import io.novafoundation.nova.core_db.model.SwapStepLocal
import io.novafoundation.nova.core_db.model.SwapExchangeTypeLocal
import io.novafoundation.nova.core_db.model.SwapStepExecutionLocal
import io.novafoundation.nova.core_db.model.SwapRouteEdgeLocal
import io.novafoundation.nova.core_db.model.AssetAndChainId
import io.novafoundation.nova.core_db.model.SwapWithDetails
import io.novafoundation.nova.feature_swap_impl.data.SwapSource
import io.novafoundation.nova.feature_swap_impl.data.repository.SwapExecutionRepository
import io.novafoundation.nova.feature_swap_impl.data.repository.SwapTransactionHistoryMapper
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapExecutionJournalFactory
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.signer.CallExecutionType
import io.novafoundation.nova.feature_account_api.data.signer.SubmissionHierarchy
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExecutionCorrection
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import java.io.IOException
import kotlinx.coroutines.flow.toList
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_impl.domain.TestComputationalCache
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.AssetExchange
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.ParentQuoterArgs
import android.util.Log
import org.mockito.Mockito.mockStatic
import io.novafoundation.nova.common.utils.Fraction
import io.novafoundation.nova.common.validation.ValidationStatus
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicService
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.fee.FeePaymentCurrency
import io.novafoundation.nova.feature_account_api.data.fee.FeePaymentProviderRegistry
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFee
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFeeBase
import io.novafoundation.nova.feature_account_api.data.signer.NovaSigner
import io.novafoundation.nova.feature_account_api.data.signer.SignerProvider
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicOperationDisplayData
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperation
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExecutionObserver
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee.SwapSegment.SegmentNetFlow
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperationArgs
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperationSubmissionArgs
import io.novafoundation.nova.feature_swap_api.domain.model.FeeWithLabel
import io.novafoundation.nova.feature_swap_api.domain.model.OnChainSwapEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SegmentExecuteArgs
import io.novafoundation.nova.feature_swap_api.domain.model.SubmissionFeeWithLabel
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFeeArgs
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraphEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_api.domain.model.SwapMaxAdditionalAmountDeduction
import io.novafoundation.nova.feature_swap_api.domain.model.SwapProgress
import io.novafoundation.nova.feature_swap_api.domain.model.estimatedAmountIn
import io.novafoundation.nova.feature_swap_api.domain.model.fee.AtomicSwapOperationFee
import io.novafoundation.nova.feature_swap_api.domain.model.fee.SubmissionOnlyAtomicSwapOperationFee
import io.novafoundation.nova.feature_swap_api.domain.model.routeId
import io.novafoundation.nova.feature_swap_core.domain.paths.RealPathQuoterFactory
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedEdge
import io.novafoundation.nova.feature_swap_core_api.data.primitive.errors.SwapQuoteException
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.assetConversion.AssetConversionExchangeFactory
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.crossChain.CrossChainTransferAssetExchangeFactory
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.exchangerA.ExchangerAAssetExchange
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.hydraDx.HydraDxExchangeFactory
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAQuoteRepository
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerASource
import io.novafoundation.nova.feature_swap_impl.domain.SwapDepositFeeEstimator
import io.novafoundation.nova.feature_swap_impl.domain.SwapInputReserve
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAAmountConstraints
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue.ExchangerASwapPair
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue.ExchangerACatalogue
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationFailure
import io.novafoundation.nova.feature_swap_impl.domain.validation.validations.SwapCanPayExtraFeesValidation
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TokenRepository
import io.novafoundation.nova.feature_wallet_api.domain.model.Asset
import io.novafoundation.nova.feature_wallet_api.domain.validation.context.AssetsValidationContext
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.repository.ChainStateRepository
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.whenever
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock

class ExternalRouteFeeTest {

    private val assetConversionFactory = mock(AssetConversionExchangeFactory::class.java)

    private val hydraDxExchangeFactory = mock(HydraDxExchangeFactory::class.java)

    private val crossChainTransferFactory = mock(CrossChainTransferAssetExchangeFactory::class.java)

    private val computationalCache = TestComputationalCache()

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val quoterFactory = RealPathQuoterFactory(computationalCache)

    private val extrinsicServiceFactory = mock(ExtrinsicService.Factory::class.java)

    private val defaultFeePaymentProviderRegistry = mock(FeePaymentProviderRegistry::class.java)

    private val assetSourceRegistry = mock(AssetSourceRegistry::class.java)

    private val swapInputReserve = mock(SwapInputReserve::class.java)

    private val depositFeeEstimator = mock(SwapDepositFeeEstimator::class.java)

    private val catalogue = mock(ExchangerACatalogue::class.java)

    private val quotes = mock(ExchangerAQuoteRepository::class.java)

    private val source = mock(ExchangerASource::class.java)

    private val constraints = ExchangerAAmountConstraints()

    private val externalExchange = ExchangerAAssetExchange(catalogue, quotes, constraints, source, depositFeeEstimator)

    private val accountRepository = mock(AccountRepository::class.java)

    private val tokenRepository = mock(TokenRepository::class.java)

    private val chainStateRepository = mock(ChainStateRepository::class.java)

    private val signer = mock(NovaSigner::class.java)

    private val signerProvider = mock(SignerProvider::class.java)

    private val service = RealSwapService(
        assetConversionFactory = assetConversionFactory,
        hydraDxExchangeFactory = hydraDxExchangeFactory,
        externalExchange = externalExchange,
        crossChainTransferFactory = crossChainTransferFactory,
        computationalCache = computationalCache,
        chainRegistry = chainRegistry,
        quoterFactory = quoterFactory,
        extrinsicServiceFactory = extrinsicServiceFactory,
        defaultFeePaymentProviderRegistry = defaultFeePaymentProviderRegistry,
        assetSourceRegistry = assetSourceRegistry,
        swapInputReserve = swapInputReserve,
        accountRepository = accountRepository,
        tokenRepository = tokenRepository,
        chainStateRepository = chainStateRepository,
        signerProvider = signerProvider,
        debug = false
    )

    private val origin = SubmissionOrigin.singleOrigin(byteArrayOf(7))
    private val dot = asset("hub", 0)
    private val hydraDot = asset("hydration", 2)
    private val hydraUsdt = asset("hydration", 3)
    private val usdt = asset("hub", 1)
    private val tao = asset("bittensor", 0)
    private val eth = asset("ethereum", 0)

    private lateinit var swapHost: AssetExchange.SwapHost

    @Before
    fun setUp() = runBlocking<Unit> {
        whenever(signerProvider.rootSignerFor(any())).thenReturn(signer)
        whenever(signer.callExecutionType()).thenReturn(CallExecutionType.IMMEDIATE)
    }

    @Test
    fun `receive selection permits adding a chain account before confirming the pair`() = runBlocking {
        verifyAddingAccount(selectingPay = false)
    }

    @Test
    fun `pay selection permits adding an Ethereum address before confirming the pair`() = runBlocking {
        verifyAddingAccount(selectingPay = true)
    }

    @Test
    fun `a delayed signer is never offered an external exchange`() = runBlocking {
        whenever(signer.callExecutionType()).thenReturn(CallExecutionType.DELAYED)
        prepareSelection()
        depositEdge(from = dot, to = eth)
        addEthereumAddress(chainSpecific = false)

        mockStatic(Log::class.java).use {
            val options = service.selectionAvailability(dot.fullId, selectingPay = false, metaAccountId = 7, computationScope = this).first()
            assertFalse(eth.fullId in options.compatible)
        }
    }

    private suspend fun CoroutineScope.verifyAddingAccount(selectingPay: Boolean) {
        prepareSelection()
        if (selectingPay) depositEdge(from = eth, to = dot) else depositEdge(from = dot, to = eth)

        mockStatic(Log::class.java).use {
            val options = service.selectionAvailability(dot.fullId, selectingPay, 7, this).first()
            assertTrue(eth.fullId in options.compatible)
            assertFalse(service.isSelectionCompatible(eth.fullId, dot.fullId, selectingPay, 7, this))

            addEthereumAddress(chainSpecific = !selectingPay)
            assertTrue(service.isSelectionCompatible(eth.fullId, dot.fullId, selectingPay, 7, this))
        }
    }

    @Test
    fun `stalled Hydration does not block Asset Hub selection route restoration or an on-chain quote`() = runBlocking {
        val hub = mock(Chain::class.java)
        val hydration = mock(Chain::class.java)
        whenever(hub.id).thenReturn("hub")
        whenever(hub.swap).thenReturn(listOf(Chain.Swap.ASSET_CONVERSION))
        whenever(hub.assetsById).thenReturn(mapOf(0 to dot, 1 to usdt))
        whenever(hydration.id).thenReturn("hydration")
        whenever(hydration.swap).thenReturn(listOf(Chain.Swap.HYDRA_DX))
        whenever(chainRegistry.currentChains).thenReturn(MutableStateFlow(listOf(hub, hydration)))
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(mapOf("hub" to hub, "hydration" to hydration)))

        val wallet = mock(MetaAccount::class.java)
        whenever(wallet.id).thenReturn(7L)
        whenever(wallet.hasAccountIn(hub)).thenReturn(true)
        whenever(accountRepository.getMetaAccount(7)).thenReturn(wallet)

        val hubExchange = mock(AssetExchange::class.java)
        val transfers = mock(AssetExchange::class.java)
        val stalledExchange = object : AssetExchange by transfers {
            override suspend fun availableDirectSwapConnections(): List<SwapGraphEdge> = awaitCancellation()
        }
        val hubEdge = nativeAlternative()
        whenever(hubExchange.availableDirectSwapConnections()).thenReturn(listOf(hubEdge))
        whenever(transfers.availableDirectSwapConnections()).thenReturn(emptyList())
        whenever(catalogue.availablePairs()).thenReturn(emptyList())
        whenever(hydraDxExchangeFactory.create(any(), any())).thenReturn(stalledExchange)
        whenever(assetConversionFactory.create(any(), any())).thenReturn(hubExchange)
        whenever(crossChainTransferFactory.create(any())).thenAnswer {
            swapHost = it.getArgument(0)
            transfers
        }

        mockStatic(Log::class.java).use {
            withTimeout(5_000) {
                val picker = service.selectionAvailability(dot.fullId, selectingPay = false, metaAccountId = 7, computationScope = this).first()
                assertEquals(setOf(usdt.fullId), picker.compatible)
                assertTrue(service.isSelectionCompatible(usdt.fullId, dot.fullId, selectingPay = false, metaAccountId = 7, scope = this))
                assertFalse(service.isSelectionCompatible(usdt.fullId, hydraDot.fullId, selectingPay = false, metaAccountId = 7, scope = this))
                assertFalse(service.isSelectionCompatible(dot.fullId, hydraUsdt.fullId, selectingPay = true, metaAccountId = 7, scope = this))
                assertEquals(listOf(hubEdge), service.resolveRoute(listOf(hubEdge.routeId()), this))
                val args = ParentQuoterArgs(
                    chainAssetIn = dot,
                    chainAssetOut = usdt,
                    amount = 200.toBigInteger(),
                    swapDirection = SwapDirection.SPECIFIED_IN,
                    metaAccountId = 7
                )
                assertEquals(99.toBigInteger(), swapHost.quote(args))
            }
        }
    }

    @Test
    fun `quoter retries a cached unavailable route after adding the missing address`() = runBlocking {
        val edge = nativeAlternative()
        val destination = eth.fullId
        whenever(edge.to).thenReturn(destination)
        prepareSelection(onChain = listOf(edge))
        depositEdge(from = dot, to = eth)
        val args = ParentQuoterArgs(
            chainAssetIn = dot,
            chainAssetOut = eth,
            amount = 200.toBigInteger(),
            swapDirection = SwapDirection.SPECIFIED_IN,
            metaAccountId = 7,
        )

        mockStatic(Log::class.java).use {
            service.selectionAvailability(dot.fullId, selectingPay = false, metaAccountId = 7, computationScope = this).first()
            assertEquals(SwapQuoteException.NoRoute, runCatching { swapHost.quote(args) }.exceptionOrNull())
            addEthereumAddress(chainSpecific = false)
            assertEquals(99.toBigInteger(), swapHost.quote(args))
        }
    }

    private suspend fun addEthereumAddress(chainSpecific: Boolean) {
        val updated = mock(MetaAccount::class.java)
        whenever(updated.id).thenReturn(7L)
        whenever(updated.hasAccountIn(any())).thenReturn(true)
        val address = ByteArray(20) { 1 }
        if (chainSpecific) {
            val account = MetaAccount.ChainAccount(metaId = 7, chainId = "ethereum", publicKey = null, accountId = address, cryptoType = null)
            whenever(updated.chainAccounts).thenReturn(mapOf("ethereum" to account))
        } else {
            whenever(updated.ethereumAddress).thenReturn(address)
        }
        whenever(accountRepository.getMetaAccount(7)).thenReturn(updated)
    }

    @Test
    fun `receive selection cannot use an absent address as an intermediate step`() = runBlocking {
        val first = mock(OnChainSwapEdge::class.java)
        val origin = dot.fullId
        val intermediate = eth.fullId
        whenever(first.from).thenReturn(origin)
        whenever(first.to).thenReturn(intermediate)
        whenever(first.restrictionKind).thenReturn(MutableStateFlow(SwapRestrictionKind.NONE))
        prepareSelection(onChain = listOf(first))
        depositEdge(from = eth, to = tao)

        val options = mockStatic(Log::class.java).use {
            service.selectionAvailability(origin, selectingPay = false, metaAccountId = 7, computationScope = this).first()
        }
        assertTrue(tao.fullId in options.available)
        assertTrue(intermediate in options.compatible)
        assertFalse(tao.fullId in options.compatible)
    }

    private suspend fun prepareSelection(onChain: List<SwapGraphEdge> = emptyList()) {
        val hub = mock(Chain::class.java)
        val ethereum = mock(Chain::class.java)
        val bittensor = mock(Chain::class.java)
        whenever(hub.assetsById).thenReturn(mapOf(0 to dot))
        whenever(ethereum.assetsById).thenReturn(mapOf(0 to eth))
        whenever(bittensor.assetsById).thenReturn(mapOf(0 to tao))
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(mapOf("hub" to hub, "ethereum" to ethereum, "bittensor" to bittensor)))
        whenever(chainRegistry.currentChains).thenReturn(MutableStateFlow(emptyList()))
        val exchange = mock(AssetExchange::class.java)
        whenever(exchange.availableDirectSwapConnections()).thenReturn(onChain)
        whenever(crossChainTransferFactory.create(any())).thenAnswer {
            swapHost = it.getArgument(0)
            exchange
        }

        val wallet = mock(MetaAccount::class.java)
        whenever(wallet.id).thenReturn(7L)
        whenever(wallet.hasAccountIn(hub)).thenReturn(true)
        whenever(wallet.hasAccountIn(bittensor)).thenReturn(true)
        whenever(wallet.supportsAddingChainAccount(ethereum)).thenReturn(true)
        whenever(accountRepository.getMetaAccount(7)).thenReturn(wallet)
    }

    @Test
    fun `deposit submit and execute return failure until order execution is implemented`() = runBlocking {
        val limit = SwapLimit.SpecifiedIn(Balance.TEN, Balance.ONE, Balance.ONE)
        val operation = depositEdge(dot).beginOperation(AtomicSwapOperationArgs(limit, FeePaymentCurrency.Native, 7))
        val args = AtomicSwapOperationSubmissionArgs(limit, isServiceCommissionOperation = false)

        assertTrue(operation.submit(args).exceptionOrNull() is UnsupportedOperationException)
        assertTrue(operation.execute(args).exceptionOrNull() is UnsupportedOperationException)
    }

    @Test
    fun `direct route details restore the quoted provider and token amounts`() = runBlocking {
        val route = listOf(depositEdge(dot).routeId())
        val crossChainExchange = mock(AssetExchange::class.java)
        `when`(crossChainExchange.availableDirectSwapConnections()).thenReturn(emptyList())
        `when`(chainRegistry.currentChains).thenReturn(MutableStateFlow(emptyList()))
        `when`(crossChainTransferFactory.create(any())).thenReturn(crossChainExchange)
        val restored = mockStatic(Log::class.java).use { service.resolveRoute(route, this).single() }
        assertEquals(route.single(), restored.routeId())

        val limit = SwapLimit.SpecifiedIn(Balance.TEN, Balance.ONE, Balance.ONE)
        val operation = restored.beginOperation(AtomicSwapOperationArgs(limit, FeePaymentCurrency.Native, 7))
        val display = operation.constructDisplayData(SegmentNetFlow(Balance.TEN, Balance.ONE, Balance.ONE)) as AtomicOperationDisplayData.Exchange
        assertEquals("ChangeNOW", display.providerName)
        assertEquals(dot.fullId, display.from.chainAssetId)
        assertEquals(Balance.TEN, display.from.amount)
        assertEquals(tao.fullId, display.to.chainAssetId)
        assertEquals(Balance.ONE, display.to.amount)
    }

    @Test
    fun `TAO to DOT uses the Bittensor deposit fee and no further step`() = runBlocking {
        val terminal = depositEdge(from = tao, to = dot)
        val amount = 123.toBigInteger()
        val step = SegmentExecuteArgs(QuotedEdge(quotedAmount = amount, quote = Balance.TEN, edge = terminal))
        val args = SwapFeeArgs(
            assetIn = tao,
            slippage = Fraction.ZERO,
            executionPath = listOf(step),
            direction = SwapDirection.SPECIFIED_IN,
            firstSegmentFees = FeePaymentCurrency.Native,
            metaAccountId = 7
        )
        val fee = SubstrateFee(amount = Balance.ONE, submissionOrigin = origin, asset = tao)
        val deposit = SubmissionOnlyAtomicSwapOperationFee(fee)
        val reserve = SwapMaxAdditionalAmountDeduction(Balance.ZERO)
        whenever(depositFeeEstimator.estimateFee(any(), any())).thenAnswer {
            assertEquals(tao, it.arguments[0])
            val operation = it.getArgument<AtomicSwapOperationArgs>(1)
            assertEquals(amount, operation.estimatedSwapLimit.estimatedAmountIn)
            assertEquals(7L, operation.metaAccountId)
            deposit
        }
        whenever(swapInputReserve.requiredFor(any(), any())).thenReturn(reserve)

        val result = service.estimateFee(args)

        assertTrue(terminal.isTerminal)
        assertEquals(tao.fullId, result.route.single().from)
        assertEquals(dot.fullId, result.route.single().to)
        assertEquals(Balance.ONE, result.totalFeeAmount(tao))
        assertEquals(Balance.ZERO, result.totalFeeAmount(dot))
    }

    @Test
    fun `an unpaid ERC20 deposit estimates the actual recipient and validates ETH against the full gas cap`() = runBlocking {
        val native = asset("ethereum", 0)
        val token = asset("ethereum", 1)
        val recipient = "0x" + "ab".repeat(20)
        val edge = depositEdge(token)
        val amount = 123.toBigInteger()
        val step = SegmentExecuteArgs(QuotedEdge(quotedAmount = amount, quote = Balance.TEN, edge = edge))
        val args = SwapFeeArgs(
            assetIn = token,
            slippage = Fraction.ZERO,
            executionPath = listOf(step),
            direction = SwapDirection.SPECIFIED_IN,
            firstSegmentFees = FeePaymentCurrency.Native,
            metaAccountId = 7,
            depositAddress = recipient,
        )
        val gas = EvmFee(
            gasLimit = 50_000.toBigInteger(),
            gasPricing = GasPricing.Eip1559(maxPriorityFeePerGas = Balance.ONE, maxFeePerGas = 9.toBigInteger(), expectedFeePerGas = 5.toBigInteger()),
            submissionOrigin = SubmissionOrigin.singleOrigin(ByteArray(20) { 7 }),
            asset = native,
        )
        val estimated = SubmissionOnlyAtomicSwapOperationFee(gas)
        whenever(depositFeeEstimator.estimateFee(any(), any())).thenAnswer {
            val operation = it.getArgument<AtomicSwapOperationArgs>(1)
            assertEquals(recipient, operation.depositAddress)
            assertEquals(7L, operation.metaAccountId)
            assertEquals(amount, operation.estimatedSwapLimit.estimatedAmountIn)
            estimated
        }
        whenever(swapInputReserve.requiredFor(any(), any())).thenReturn(SwapMaxAdditionalAmountDeduction(Balance.ZERO))
        val fee = service.estimateFee(args)
        assertEquals(Balance.ZERO, fee.totalFeeAmount(token))
        assertEquals(gas.amount, fee.totalFeeAmount(native))

        val assets = mock(AssetsValidationContext::class.java)
        val balance = mock(Asset::class.java)
        val payload = mock(SwapPayload::class.java)
        val validation = SwapCanPayExtraFeesValidation(assets)
        whenever(payload.fee).thenReturn(fee)
        whenever(payload.amountIn).thenReturn(token.withAmount(amount))
        whenever(assets.getAsset(native)).thenReturn(balance)
        whenever(balance.transferableInPlanks).thenReturn(Balance.ZERO, gas.amount - Balance.ONE, gas.amount, gas.amount + Balance.ONE)
        repeat(2) {
            val status = validation.validate(payload) as ValidationStatus.NotValid
            val failure = status.reason as SwapValidationFailure.InsufficientBalance.CannotPayFee
            assertEquals(native, failure.feeAsset)
            assertEquals(gas.amount, failure.fee)
        }
        assertTrue(validation.validate(payload) is ValidationStatus.Valid)
        assertTrue(validation.validate(payload) is ValidationStatus.Valid)
    }

    @Test
    fun `single ChangeNOW path needs no extra network fee request for ranking`() = runBlocking {
        val terminal = depositEdge(from = tao, to = dot)
        val graph = Graph.create(listOf(terminal))
        val feeEstimator = service.SwapPathFeeEstimator(includeServiceCommission = true, metaAccountId = 7L)
        val quoter = quoterFactory.create(flowOf(graph), this, feeEstimator)
        whenever(quotes.quote(any())).thenAnswer { externalQuote(it.getArgument(0)) }

        val result = mockStatic(Log::class.java).use {
            quoter.findBestPath(tao, dot, 200.toBigInteger(), SwapDirection.SPECIFIED_IN)
        }

        assertEquals(terminal, result.bestPath.path.single().edge)
        verifyNoInteractions(depositFeeEstimator)
    }

    @Test
    fun `deposit fee changes the best path for both pay and receive quotes`() = runBlocking {
        val hub = mock(Chain::class.java)
        whenever(dot.symbol).thenReturn(TokenSymbol("DOT"))
        whenever(usdt.symbol).thenReturn(TokenSymbol("USDT"))
        whenever(dot.precision).thenReturn(2.asPrecision())
        whenever(usdt.precision).thenReturn(2.asPrecision())
        whenever(hub.assets).thenReturn(listOf(dot, usdt))
        whenever(hub.assetsById).thenReturn(mapOf(0 to dot, 1 to usdt))
        whenever(chainRegistry.chainsById).thenReturn(MutableStateFlow(mapOf("hub" to hub)))
        whenever(chainRegistry.getChain("hub")).thenReturn(hub)
        whenever(chainRegistry.getChain(Chain.Geneses.POLKADOT_ASSET_HUB)).thenReturn(hub)

        val currency = mock(Currency::class.java)
        val rate = CoinRateChange(recentRateChange = BigDecimal.ZERO, rate = BigDecimal.ONE)
        val tokenIn = Token(currency = currency, coinRate = rate, configuration = dot)
        val tokenOut = Token(currency = currency, coinRate = rate, configuration = usdt)
        val tokens = mapOf(dot.fullId to tokenIn, usdt.fullId to tokenOut)
        whenever(tokenRepository.getTokens(any())).thenReturn(tokens)

        val native = nativeAlternative()
        val terminal = depositEdge(from = dot, to = usdt)
        val graph = Graph.create(listOf(native, terminal))
        val feeEstimator = service.SwapPathFeeEstimator(includeServiceCommission = true, metaAccountId = 7L)
        val quoter = quoterFactory.create(flowOf(graph), this, feeEstimator)
        whenever(quotes.quote(any())).thenAnswer { externalQuote(it.getArgument(0)) }

        // The native quote loses one unit on price and one on fees. ChangeNOW wins only below two units of deposit fees.
        var depositCost = 3
        val estimatedAmounts = mutableListOf<Balance>()
        whenever(depositFeeEstimator.estimateFee(any(), any())).thenAnswer {
            val operation = it.getArgument<AtomicSwapOperationArgs>(1)
            assertEquals(7L, operation.metaAccountId)
            estimatedAmounts += operation.estimatedSwapLimit.estimatedAmountIn
            val fee = SubstrateFee(amount = depositCost.toBigInteger(), submissionOrigin = origin, asset = dot)
            SubmissionOnlyAtomicSwapOperationFee(fee)
        }

        mockStatic(Log::class.java).use {
            for (direction in SwapDirection.values()) {
                val amount = 200.toBigInteger()
                depositCost = 3
                val onChain = quoter.findBestPath(dot, usdt, amount, direction)
                assertEquals(2, onChain.candidates.size)
                assertEquals(native, onChain.bestPath.path.single().edge)

                depositCost = 1
                val external = quoter.findBestPath(dot, usdt, amount, direction)
                assertEquals(terminal, external.bestPath.path.single().edge)
                val expectedPay = if (direction == SwapDirection.SPECIFIED_IN) amount else 100.toBigInteger()
                assertEquals(listOf(expectedPay, expectedPay), estimatedAmounts)
                estimatedAmounts.clear()
            }
        }
    }

    @Test
    fun `direct deposit uses quoted pay on sell and on buy and charges only the paying wallet in that asset`() = runBlocking {
        prepareChains()
        val terminal = depositEdge(dot)
        for (direction in SwapDirection.values()) {
            val sell = direction == SwapDirection.SPECIFIED_IN
            val amount = 123.toBigInteger()
            val step = SegmentExecuteArgs(QuotedEdge(if (sell) amount else Balance.TEN, if (sell) Balance.TEN else amount, terminal))
            val args = SwapFeeArgs(dot, Fraction.ZERO, listOf(step), direction, FeePaymentCurrency.Native, 7)
            val reserve = SwapMaxAdditionalAmountDeduction(5.toBigInteger())
            `when`(depositFeeEstimator.minimumBalance(dot)).thenReturn(reserve)
            `when`(swapInputReserve.requiredFor(any(), any())).thenAnswer { reserve }
            for (actualFee in listOf(
                SubstrateFee(Balance.TEN, origin, dot),
                SubstrateFee(Balance.TEN, origin, usdt),
                SubstrateFee(Balance.TEN, SubmissionOrigin(byteArrayOf(7), byteArrayOf(8)), dot)
            )) {
                val deposit = SubmissionOnlyAtomicSwapOperationFee(actualFee)
                doAnswer {
                    assertEquals(dot, it.arguments[0])
                    val operationArgs = it.getArgument<AtomicSwapOperationArgs>(1)
                    assertEquals(7L, operationArgs.metaAccountId)
                    assertEquals(FeePaymentCurrency.Native, operationArgs.feePaymentCurrency)
                    assertEquals(amount, operationArgs.estimatedSwapLimit.estimatedAmountIn)
                    deposit
                }.`when`(depositFeeEstimator).estimateFee(any(), any())
                val result = service.estimateFee(args)
                assertEquals(actualFee.maxAmountDeductionFor(dot), result.totalFeeAmount(dot))
                assertEquals(5.toBigInteger(), result.additionalMaxAmountDeduction.fromCountedTowardsEd)
                assertEquals(listOf(terminal.routeId()), result.route)
            }
        }
    }

    @Test
    fun `Asset Hub XCM Hydration swap return XCM and external deposit are priced backwards in DOT`() = runBlocking {
        prepareChains()
        val outbound = onChainStep(dot, hydraDot, submission = 2)
        val swap = onChainStep(hydraDot, hydraUsdt, submission = 3, inputPerOutput = 2)
        val inbound = onChainStep(hydraUsdt, usdt, submission = 5, delivery = 7, fromHolding = 11)
        val terminal = SegmentExecuteArgs(QuotedEdge(61.toBigInteger(), Balance.TEN, depositEdge(usdt)))
        val path = listOf(outbound, swap, inbound, terminal)
        val args = SwapFeeArgs(dot, Fraction.ZERO, path, SwapDirection.SPECIFIED_IN, FeePaymentCurrency.Native, 7)
        val deposit = SubmissionOnlyAtomicSwapOperationFee(SubstrateFee(13.toBigInteger(), origin, usdt))
        `when`(depositFeeEstimator.estimateFee(any(), any())).thenAnswer {
            assertEquals(usdt, it.arguments[0])
            val operationArgs = it.getArgument<AtomicSwapOperationArgs>(1)
            assertEquals(61.toBigInteger(), operationArgs.estimatedSwapLimit.estimatedAmountIn)
            deposit
        }
        val reserve = SwapMaxAdditionalAmountDeduction(9.toBigInteger())
        `when`(swapInputReserve.requiredFor(any(), any())).thenAnswer {
            assertEquals(dot, it.arguments[0])
            reserve
        }

        val result = service.estimateFee(args)

        // 2 + 3 + 2 * (5 + 7 + 11 + 13) DOT, including the last XCM and exact deposit once each.
        assertEquals(77.toBigInteger(), result.totalFeeAmount(dot))
        assertEquals(reserve, result.additionalMaxAmountDeduction)
        assertEquals(path.map { it.quotedSwapEdge.edge.routeId() }, result.route)
        assertEquals(deposit.submissionFee, result.allBasicFees().last())
        val observer = mock(SwapExecutionObserver::class.java)
        assertTrue(service.submitFirstSwapStep(result, observer).isFailure)
        val failure = service.swap(result, observer).single() as SwapProgress.Failure
        assertEquals(3, failure.attemptedStep.index)
    }

    @Test
    fun `failed signed hash persistence prevents broadcast and preserves the prepared swap`() = runBlocking {
        verifyPersistenceFailure(hashWriteFails = true)
    }

    @Test
    fun `error after broadcast preserves signed unknown attempt and prevents another submission`() = runBlocking {
        verifyPersistenceFailure(hashWriteFails = false)
    }

    private suspend fun verifyPersistenceFailure(hashWriteFails: Boolean) {
        val swapSource = mock(SwapSource::class.java)
        val historyMapper = mock(SwapTransactionHistoryMapper::class.java)
        val executionRepository = SwapExecutionRepository(swapSource = swapSource, transactionHistoryMapper = historyMapper)
        val finalitySource = mock(io.novafoundation.nova.feature_swap_impl.data.SwapFinalitySource::class.java)
        val journalFactory = SwapExecutionJournalFactory(executionRepository = executionRepository, finalitySource = finalitySource)
        val hierarchy = mock(SubmissionHierarchy::class.java)
        val savedSwap = SwapLocal(
            metaId = 7,
            id = "swap",
            amountIn = "10",
            estimatedAmountOut = "10",
            createdAt = 1,
            requestedAmount = "10",
            specifiedIn = true,
            slippage = 0.01,
            confirmedFees = emptyList(),
        )
        val route = listOf(
            SwapRouteEdgeLocal(
                exchangeType = SwapExchangeTypeLocal.HYDRATION,
                assetIn = AssetAndChainId(chainId = "hub", assetId = 0),
                assetOut = AssetAndChainId(chainId = "hub", assetId = 1),
                poolId = null,
            )
        )
        var savedStep = SwapStepLocal(swapId = "swap", id = "0", position = 0, type = SwapStepLocal.Type.ON_CHAIN, route = route)
        whenever(swapSource.findSwap("swap")).thenAnswer { SwapWithDetails(swap = savedSwap, steps = listOf(savedStep), orderLinks = emptyList()) }
        whenever(swapSource.findStepBySession(any(), any())).thenAnswer {
            savedStep.takeIf { step -> step.execution?.sessionId == it.getArgument<String>(1) }
        }
        doAnswer {
            check(savedStep == it.getArgument<SwapStepLocal>(0))
            savedStep = it.getArgument(1)
            null
        }.`when`(swapSource).updateExecution(any(), any())
        doAnswer {
            if (hashWriteFails) throw IOException("Storage unavailable")
            check(savedStep == it.getArgument<SwapStepLocal>(0))
            savedStep = it.getArgument(1)
            null
        }.`when`(swapSource).saveSubmission(any(), any(), any())
        whenever(historyMapper.pendingOperations(org.mockito.ArgumentMatchers.anyLong(), any(), any(), any())).thenReturn(emptyList())
        val baseOperation = mock(AtomicSwapOperation::class.java)
        val display = AtomicOperationDisplayData.Transfer(dot.fullId, usdt.fullId, Balance.TEN)
        val limit = SwapLimit.SpecifiedIn(Balance.TEN, Balance.TEN, Balance.ONE)
        val assetIn = dot.fullId
        val assetOut = usdt.fullId
        whenever(baseOperation.assetIn).thenReturn(assetIn)
        whenever(baseOperation.assetOut).thenReturn(assetOut)
        whenever(baseOperation.estimatedSwapLimit).thenReturn(limit)
        whenever(baseOperation.constructDisplayData(any())).thenReturn(display)
        var broadcasts = 0
        val operation = object : AtomicSwapOperation by baseOperation {
            override suspend fun execute(args: AtomicSwapOperationSubmissionArgs): Result<SwapExecutionCorrection> {
                val submission = ExtrinsicSubmission.Substrate(
                    hash = "signed-hash",
                    submissionOrigin = origin,
                    callExecutionType = CallExecutionType.IMMEDIATE,
                    submissionHierarchy = hierarchy,
                )
                args.submissionCallbacks!!.onBeforeBroadcast(submission)
                broadcasts++
                return Result.failure(IOException("Outcome unavailable"))
            }
        }
        val segmentFee = SubmissionOnlyAtomicSwapOperationFee(SubstrateFee(Balance.ONE, origin, dot))
        val segment = SwapFee.SwapSegment(segmentFee, operation, SegmentNetFlow(Balance.TEN, Balance.TEN, Balance.ONE))
        val fee = SwapFee(listOf(segment), SubstrateFeeBase(Balance.ZERO, dot), SwapMaxAdditionalAmountDeduction(Balance.ZERO), emptyList())
        val progress = mockStatic(Log::class.java).use { service.swap(fee, journalFactory.create("swap", 7)).toList() }
        assertTrue(progress.last() is SwapProgress.Failure)
        assertEquals(if (hashWriteFails) 0 else 1, broadcasts)
        val expectedState = if (hashWriteFails) SwapStepExecutionLocal.State.NOT_SUBMITTED else SwapStepExecutionLocal.State.SUBMISSION_UNKNOWN
        assertEquals(expectedState, savedStep.execution?.state)
        assertEquals(if (hashWriteFails) null else "signed-hash", savedStep.execution?.signedHash)
        if (!hashWriteFails) {
            assertTrue(runCatching { executionRepository.start("swap", 7, 0, segment, limit) }.isFailure)
        }
    }

    private suspend fun nativeAlternative(): OnChainSwapEdge {
        val prototype = mock(AtomicSwapOperationPrototype::class.java)
        whenever(prototype.fromChain).thenReturn("hub")
        whenever(prototype.roughlyEstimateNativeFee(any())).thenReturn(BigDecimal("0.01"))
        whenever(prototype.maximumExecutionTime()).thenReturn(Duration.ZERO)
        val edge = mock(OnChainSwapEdge::class.java)
        val from = dot.fullId
        val to = usdt.fullId
        whenever(edge.from).thenReturn(from)
        whenever(edge.to).thenReturn(to)
        whenever(edge.exchangeType).thenReturn(SwapExchangeType.ASSET_CONVERSION)
        whenever(edge.restrictionKind).thenReturn(MutableStateFlow(SwapRestrictionKind.NONE))
        whenever(edge.beginOperationPrototype()).thenReturn(prototype)
        for (direction in SwapDirection.values()) {
            val amount = 200.toBigInteger()
            val counterpart = if (direction == SwapDirection.SPECIFIED_IN) 99 else 101
            val amounts = QuotedAmounts(specified = amount, counterpart = counterpart.toBigInteger())
            whenever(edge.quoteAmounts(amount, direction, isIntermediate = false)).thenReturn(amounts)
        }
        return edge
    }

    private fun externalQuote(args: ExchangerAQuoteArgs): ExchangerAQuoteResult.Quote {
        val sell = args.swapDirection == SwapDirection.SPECIFIED_IN
        val counterpart = 100.toBigInteger()
        return ExchangerAQuoteResult.Quote(
            args = args,
            limits = ExchangerAPayLimits(min = Balance.ONE, max = null),
            amountIn = args.pair.assetIn.withAmount(if (sell) args.amount else counterpart),
            amountOut = args.pair.assetOut.withAmount(if (sell) counterpart else args.amount),
            depositFee = null,
            withdrawalFee = null,
            executionTime = null,
            warning = null
        )
    }

    private suspend fun prepareChains() {
        val hub = mock(Chain::class.java)
        val hydration = mock(Chain::class.java)
        `when`(hub.assetsById).thenReturn(mapOf(0 to dot, 1 to usdt))
        `when`(hydration.assetsById).thenReturn(mapOf(2 to hydraDot, 3 to hydraUsdt))
        `when`(chainRegistry.chainsById).thenReturn(MutableStateFlow(mapOf("hub" to hub, "hydration" to hydration)))
    }

    private fun asset(chainId: String, id: Int) = mock(Chain.Asset::class.java).also {
        `when`(it.chainId).thenReturn(chainId)
        `when`(it.id).thenReturn(id)
    }

    private suspend fun depositEdge(from: Chain.Asset, to: Chain.Asset = tao): SwapGraphEdge {
        val pair = ExchangerASwapPair(assetIn = from, assetOut = to, remoteAssetInId = from.id, remoteAssetOutId = to.id)
        `when`(catalogue.availablePairs()).thenReturn(listOf(pair))
        return externalExchange.availableDirectSwapConnections().single()
    }

    private suspend fun onChainStep(
        from: Chain.Asset,
        to: Chain.Asset,
        submission: Int,
        delivery: Int = 0,
        fromHolding: Int = 0,
        inputPerOutput: Int = 1,
    ): SegmentExecuteArgs {
        val edge = mock(OnChainSwapEdge::class.java)
        val operation = mock(AtomicSwapOperation::class.java)
        val fee = mock(AtomicSwapOperationFee::class.java)
        val submissionFee = SubmissionFeeWithLabel(SubstrateFee(submission.toBigInteger(), origin, from))
        val post = AtomicSwapOperationFee.PostSubmissionFees(
            paidByAccount = listOf(SubmissionFeeWithLabel(SubstrateFee(delivery.toBigInteger(), origin, from))),
            paidFromAmount = listOf(FeeWithLabel(SubstrateFeeBase(fromHolding.toBigInteger(), from), "Execution"))
        )
        val fromId = from.fullId
        val toId = to.fullId
        `when`(edge.from).thenReturn(fromId)
        `when`(edge.to).thenReturn(toId)
        `when`(edge.exchangeType).thenReturn(SwapExchangeType.HYDRATION)
        `when`(edge.beginOperation(any())).thenReturn(operation)
        `when`(operation.assetIn).thenReturn(fromId)
        `when`(operation.estimatedSwapLimit).thenReturn(SwapLimit.SpecifiedIn(Balance.TEN, Balance.TEN, Balance.TEN))
        `when`(operation.requiredAmountInToGetAmountOut(any())).thenAnswer { it.getArgument<Balance>(0) * inputPerOutput.toBigInteger() }
        `when`(operation.estimateFee(false)).thenReturn(fee)
        `when`(fee.submissionFee).thenReturn(submissionFee)
        `when`(fee.postSubmissionFees).thenReturn(post)
        return SegmentExecuteArgs(QuotedEdge(Balance.TEN, Balance.TEN, edge))
    }
}
