package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue.ExchangerASwapPair
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.catalogue.ExchangerAGraphEdge
import io.novafoundation.nova.test_shared.whenever
import io.novafoundation.nova.core_db.model.SwapRouteEdgeLocal
import io.novafoundation.nova.core_db.model.SwapStepLocal
import io.novafoundation.nova.core_db.model.SwapExchangerAOrderLinkLocal
import io.novafoundation.nova.core_db.model.SwapExchangeTypeLocal
import io.novafoundation.nova.core_db.model.AssetAndChainId
import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.common.data.storage.DebugSettings
import io.novafoundation.nova.test_shared.eq
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExchangeType
import io.novafoundation.nova.feature_swap_impl.domain.history.SwapStepReference
import io.novafoundation.nova.feature_swap_impl.data.SwapSource
import android.util.Log
import io.novafoundation.nova.common.base.errors.SigningCancelledException
import io.novafoundation.nova.common.utils.Fraction
import io.novafoundation.nova.common.utils.Fraction.Companion.percents
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.common.utils.asPrecision
import io.novafoundation.nova.core_db.dao.ExchangerAOrderDao
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderStatusLocal
import io.novafoundation.nova.core_db.model.ExchangerAOrderStatusLocal.State
import io.novafoundation.nova.core_db.model.ExchangerAOrderWithStatus
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.BlockReason
import io.novafoundation.nova.core_db.model.ExchangerAOrderLocal.Submission
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFee
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.model.LightMetaAccount
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraphEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapRegionUnavailableException
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.PathRoughFeeEstimation
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedEdge
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedPath
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.data.SwapTermsPreferences
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerACreatedOrderRemote
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAIncompleteOrder
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAOrderKeyCipher
import io.novafoundation.nova.infrastructure.crypto.AesEncryptionKey
import io.novafoundation.nova.infrastructure.crypto.AesGcmCipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAOrderRepository
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAOrderStatusRemote
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerAOrderRequest
import io.novafoundation.nova.feature_swap_impl.data.exchanger.ExchangerASource
import io.novafoundation.nova.feature_swap_impl.domain.exchanger.ExchangerAAmountConstraints
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.ShowReceivedAssetUseCase
import io.novafoundation.nova.feature_wallet_api.domain.model.Asset
import io.novafoundation.nova.feature_wallet_api.domain.model.ChainAssetWithAmount
import io.novafoundation.nova.feature_wallet_api.domain.validation.context.AssetsValidationContext
import io.novasama.substrate_sdk_android.wsrpc.exception.RpcException
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.any
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.mockito.MockedStatic
import org.mockito.Mockito.doAnswer
import io.novafoundation.nova.core_db.dao.SwapDao
import io.novafoundation.nova.core_db.dao.OperationDao
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.`when`
import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import java.util.Date

class ExternalSwapOrderInteractorTest {

    private lateinit var androidLog: MockedStatic<Log>

    private val chainRegistry = mock(ChainRegistry::class.java)
    private val accountRepository = mock(AccountRepository::class.java)
    private val wallet = mock(MetaAccount::class.java)
    private val payChain = mock(Chain::class.java)
    private val receiveChain = mock(Chain::class.java)
    private val pay = asset("hub", 2)
    private val receive = asset("bittensor", 0)
    private val refundId = ByteArray(32) { 1 }
    private val payoutId = ByteArray(32) { 2 }
    private val depositId = ByteArray(32) { 3 }
    private val orderDao = InMemoryOrders()
    private val amountConstraints = ExchangerAAmountConstraints()
    private val source = mock(ExchangerASource::class.java)
    private val termsPreferences = mock(SwapTermsPreferences::class.java)
    private val showReceivedAssetUseCase = mock(ShowReceivedAssetUseCase::class.java)

    private val swapDao = mock(SwapDao::class.java)

    private val operationDao = mock(OperationDao::class.java)

    private val swapSource = SwapSource(swapDao, operationDao, orderDao)

    private val orderSessions = SwapOrderSessions()

    private val encryptionKey = object : AesEncryptionKey {
        private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

        override fun getOrCreate(): SecretKey = key

        override fun existing(): SecretKey = key
    }

    private val cipher = AesGcmCipher(encryptionKey)

    private val orderKeyCipher = ExchangerAOrderKeyCipher(cipher)

    private val orderRepository = ExchangerAOrderRepository(
        source = source,
        orderKeyCipher = orderKeyCipher,
        orderDao = orderDao,
        amountConstraints = amountConstraints,
        showReceivedAssetUseCase = showReceivedAssetUseCase,
        swapSource = swapSource,
        orderSessions = orderSessions
    )
    private val assetsValidationContextFactory = mock(AssetsValidationContext.Factory::class.java)
    private val assetsValidationContext = mock(AssetsValidationContext::class.java)
    private val receiveBalance = mock(Asset::class.java)
    private val depositSender = mock(ExternalSwapDepositSender::class.java)
    private val debugSettings = mock(DebugSettings::class.java)

    private val orderAnalytics = mock(ExternalSwapOrderAnalytics::class.java)

    private val subject = ExternalSwapOrderInteractor(
        accountRepository = accountRepository,
        chainRegistry = chainRegistry,
        orderRepository = orderRepository,
        depositSender = depositSender,
        assetsValidationContextFactory = assetsValidationContextFactory,
        termsPreferences = termsPreferences,
        orderSessions = orderSessions,
        debugSettings = debugSettings,
        orderAnalytics = orderAnalytics,
    )
    private val feeAsset = asset("hub", 0)
    private val submissionFee = SubstrateFee(17.toBigInteger(), SubmissionOrigin.singleOrigin(refundId), feeAsset)
    private var status: ExchangerAOrderStatusRemote? = null
    private var statusRequests = 0
    private var checksAfterSigning = 0
    private var checkingAfterSigning = false
    private var whileSigning: () -> Unit = {}
    private val signedAmounts = mutableListOf<BigInteger>()
    private val signingRequests get() = signedAmounts.size
    private var broadcast: suspend (suspend (String) -> Unit) -> String = { beforeBroadcast ->
        beforeBroadcast(TX_HASH)
        TX_HASH
    }
    private val requests = mutableListOf<ExchangerAOrderRequest>()

    @Test
    fun `simulator polls without a deposit after reopening and never marks funds as received`() = runTest {
        setup { response(it, deposit = it.refundAddress, orderId = SIMULATED_ORDER_ID) }
        val scenario = ChangeNowSimulation.COMPLETED
        whenever(debugSettings.changeNowSimulation()).thenReturn(scenario)
        val quote = quote(simulation = scenario)
        val key = OrderAttemptKey(metaAccountId = WALLET, attemptId = REVIEW)
        val link = SwapExchangerAOrderLinkLocal(metaId = WALLET, orderAttemptId = REVIEW.value, swapId = "swap", stepId = "0")
        val route = SwapRouteEdgeLocal(
            exchangeType = SwapExchangeTypeLocal.EXCHANGER_A,
            assetIn = AssetAndChainId(chainId = pay.chainId, assetId = pay.id),
            assetOut = AssetAndChainId(chainId = receive.chainId, assetId = receive.id),
            poolId = null,
            simulationScenario = scenario,
        )
        val step = SwapStepLocal(swapId = "swap", id = "0", position = 0, type = SwapStepLocal.Type.EXCHANGER_A, route = listOf(route))
        whenever(swapDao.findOrderLink(WALLET, REVIEW.value)).thenReturn(link)
        whenever(swapDao.findStep("swap", "0")).thenReturn(step)

        assertEquals(ExternalSwapOrderState.Simulated, subject.confirm(quote))
        verify(source).createOrder(any(), eq(scenario))
        val saved = requireNotNull(orderDao.find(WALLET, REVIEW.value))
        assertNull(saved.reviewedDeposit)
        assertNull(saved.submission)
        assertEquals(ExternalSwapExecution.DepositState.Simulated, orderRepository.getExecution(key)?.depositState)

        whenever(debugSettings.changeNowSimulation()).thenReturn(ChangeNowSimulation.DISABLED)
        val restored = reopened()
        assertEquals(ExternalSwapOrderState.Simulated, restored.observeState(WALLET, REVIEW).first())
        assertEquals(ExternalSwapOrderState.Simulated, restored.confirm(quote()))
        val completed = statusResponse(
            orderId = SIMULATED_ORDER_ID,
            state = "completed",
            depositHash = TX_HASH,
            actualReceiveAmount = "0.118",
            depositAddress = payChain.addressOf(refundId),
        )
        whenever(source.orderStatus(SIMULATED_ORDER_ID, ORDER_KEY, scenario)).thenReturn(completed)
        orderRepository.refreshExecution(key)

        val execution = requireNotNull(orderRepository.getExecution(key))
        assertEquals(ExternalSwapExecution.Status.COMPLETED, execution.status)
        assertNull(execution.signedHash)
        assertEquals(TX_HASH, execution.depositTxHash)
        assertEquals(ExternalSwapOrderState.Simulated, restored.observeState(WALLET, REVIEW).first())
        assertEquals(1, requests.size)
        assertEquals(0, signingRequests)
        verifyNoInteractions(termsPreferences, showReceivedAssetUseCase, operationDao, orderAnalytics)
    }

    @Test
    fun `a changed simulation setting invalidates a pending quote before order creation`() = runTest {
        setup()
        val simulated = quote(simulation = ChangeNowSimulation.COMPLETED)
        assertTrue(runCatching { subject.confirm(simulated) }.exceptionOrNull() is IllegalStateException)

        whenever(debugSettings.changeNowSimulation()).thenReturn(ChangeNowSimulation.FAILED)
        assertTrue(runCatching { subject.confirm(quote()) }.exceptionOrNull() is IllegalStateException)
        assertTrue(requests.isEmpty())
        assertEquals(0, signingRequests)
    }

    @Test
    fun `activating simulation during a real create prevents a deposit signature`() = runTest {
        setup {
            whenever(debugSettings.changeNowSimulation()).thenReturn(ChangeNowSimulation.COMPLETED)
            response(it)
        }
        assertTrue(runCatching { subject.confirm(quote()) }.exceptionOrNull() is IllegalStateException)
        assertNull(orderDao.find(WALLET, REVIEW.value)?.submission)
        assertEquals(0, signingRequests)
    }

    @Test
    fun `history keeps one creation time when confirming a saved operation again`() = runTest {
        setup()
        subject.confirm(quote())
        val createdAt = requireNotNull(orderDao.find(WALLET, REVIEW.value)?.createdAt)
        assertTrue(createdAt > 0)

        subject.confirm(quote())
        assertEquals(createdAt, orderDao.find(WALLET, REVIEW.value)?.createdAt)
        assertEquals(1, requests.size)
        assertEquals(1, signingRequests)
        assertEquals(1, orderDao.observeHistory(WALLET).first().size)
        verify(orderAnalytics).orderCreated(WALLET, "swap")
        verify(orderAnalytics).depositSent(WALLET, "swap")
        verifyNoMoreInteractions(orderAnalytics)
    }

    @Test
    fun `saving a legacy order preserves unknown and first known creation times`() = runTest {
        setup()
        saveLegacyOrder()
        val key = OrderAttemptKey(WALLET, REVIEW)
        val blocked = ExternalSwapOrder.Blocked(ORDER_ID, ExternalSwapOrder.BlockReason.INCOMPLETE_RESPONSE)
        orderRepository.saveCreatedOrder(key, blocked)
        assertNull(orderDao.find(WALLET, REVIEW.value)?.createdAt)

        status = statusResponse(createdAt = Date(90))
        orderRepository.refreshExecution(key)
        orderRepository.saveCreatedOrder(key, blocked)
        assertEquals(90L, orderDao.find(WALLET, REVIEW.value)?.createdAt)
        orderRepository.saveCreatedOrder(key, blocked)
        assertEquals(90L, orderDao.find(WALLET, REVIEW.value)?.createdAt)
    }

    @Before
    fun mockAndroidLog() {
        androidLog = mockStatic(Log::class.java)
    }

    @After
    fun closeAndroidLog() {
        androidLog.close()
    }

    @Test
    fun `order uses catalogue IDs and execution restores both wallet IDs`() = runTest {
        setup()
        val pair = ExchangerASwapPair(assetIn = pay, assetOut = receive, remoteAssetInId = 71, remoteAssetOutId = 92)
        val quote = quote(pair = pair)
        assertEquals(ExternalSwapOrderState.DepositSubmitted, subject.confirm(quote))
        assertEquals(ExternalSwapOrderState.DepositSubmitted, reopened().confirm(quote))
        assertEquals(71, requests.single().from.assetId)
        assertEquals(92, requests.single().to.assetId)
        val saved = requireNotNull(orderDao.find(WALLET, REVIEW.value))
        assertEquals(pay.id, saved.payAssetId)
        assertEquals(receive.id, saved.receiveAssetId)
        assertEquals(71, saved.exchangerPayAssetId)
        assertEquals(92, saved.exchangerReceiveAssetId)
        val execution = requireNotNull(orderRepository.getExecution(OrderAttemptKey(metaAccountId = WALLET, attemptId = REVIEW)))
        assertEquals(pay.fullId, execution.payAsset)
        assertEquals(receive.fullId, execution.receiveAsset)
    }

    @Test
    fun `Receive creates one order for reviewed Pay and wallet addresses across recreation`() = runTest {
        setup()
        val quote = quote()
        assertEquals(ExternalSwapOrderState.DepositSubmitted, subject.confirm(quote))
        assertEquals(ExternalSwapOrderState.DepositSubmitted, subject.confirm(quote))
        val restored = reopened()
        assertEquals(ExternalSwapOrderState.DepositSubmitted, restored.confirm(quote))
        assertEquals(1, signingRequests)

        val sent = requests.single()
        assertEquals("2.34", sent.payAmount)
        assertEquals("hub", sent.from.chainId)
        assertEquals(2, sent.from.assetId)
        assertEquals("bittensor", sent.to.chainId)
        assertEquals(0, sent.to.assetId)
        assertEquals(payChain.addressOf(refundId), sent.refundAddress)
        assertEquals(receiveChain.addressOf(payoutId), sent.payoutAddress)
        val saved = requireNotNull(orderDao.find(WALLET, REVIEW.value))
        assertEquals(TX_HASH, saved.submission?.transactionHash)
        assertEquals(ExchangerAOrderLocal.Submission.State.SUBMITTED, saved.submission?.state)
        assertEquals(feeAsset.id, saved.reviewedDeposit?.feeAssetId)
        assertEquals(submissionFee.amount, saved.reviewedDeposit?.feeAmount)
        assertEquals(payChain.addressOf(submissionFee.submissionOrigin.signingAccount), saved.reviewedDeposit?.signingAddress)
        assertEquals(quote.requestedAmount, saved.reviewedDeposit?.requestedAmount)
        assertEquals(listOf(quote.planksIn), signedAmounts)
        assertEquals("0.12", saved.estimatedReceiveAmount)
        assertEquals("0.118", saved.created?.amounts?.receiveAmount)
        assertEquals(payChain.addressOf(depositId), saved.created?.deposit?.depositAddress)
        assertEquals(ExternalSwapOrderState.DepositSubmitted, subject.observeState(WALLET, REVIEW).first())
        verify(termsPreferences).markAccepted(SwapExchangeType.EXCHANGER_A)
    }

    @Test
    fun `tracking a paid order persists actual amounts and shows the payout asset once`() = runTest {
        setup()
        subject.confirm(quote())
        val key = OrderAttemptKey(WALLET, REVIEW)
        assertEquals(listOf(key), orderRepository.unfinishedOrderKeys())

        status = statusResponse(state = "confirming", actualPayAmount = "2.34", depositHash = TX_HASH)
        orderRepository.refreshExecution(key)
        val confirming = requireNotNull(orderRepository.observeExecution(key).first())
        assertEquals(ExternalSwapExecution.Status.CONFIRMING, confirming.status)
        assertEquals(BigDecimal("2.34"), confirming.actualPayAmount)
        assertEquals(TX_HASH, confirming.depositTxHash)

        status = statusResponse(state = "completed", actualReceiveAmount = "0.115", payoutHash = "payout-hash")
        orderRepository.refreshExecution(key)
        orderRepository.refreshExecution(key)
        reopened().confirm(quote())

        val completed = requireNotNull(orderRepository.getExecution(key))
        assertEquals(payChain.addressOf(submissionFee.submissionOrigin.signingAccount), completed.signingAddress)
        assertEquals(ExternalSwapExecution.Status.COMPLETED, completed.status)
        assertEquals(BigDecimal("0.115"), completed.actualReceiveAmount)
        assertEquals(TX_HASH, completed.depositTxHash)
        assertEquals("payout-hash", completed.payoutTxHash)
        assertNull(completed.pollAfterSeconds)
        assertTrue(orderRepository.unfinishedOrderKeys().isEmpty())
        assertEquals(2, statusRequests)
        assertEquals(1, signingRequests)
        verify(showReceivedAssetUseCase).onOwnFundsReceivedByWallet(WALLET, receive.fullId)
    }

    @Test
    fun `an order settles once with its swap, deposit and provider duration`() = runTest {
        setup()
        subject.confirm(quote())
        val key = OrderAttemptKey(WALLET, REVIEW)
        val step = mock(SwapStepLocal::class.java)
        whenever(step.swapId).thenReturn("swap")
        whenever(swapDao.findOrderLink(WALLET, REVIEW.value)).thenReturn(
            SwapExchangerAOrderLinkLocal(metaId = WALLET, orderAttemptId = REVIEW.value, swapId = "swap", stepId = "0")
        )
        whenever(swapDao.findStep("swap", "0")).thenReturn(step)
        status = statusResponse(state = "exchanging", createdAt = Date(1_000), updatedAt = Date(2_000))
        assertNull(orderRepository.refreshExecution(key))

        status = statusResponse(state = "refunded", createdAt = Date(1_000), updatedAt = Date(61_000))
        val expected = SettledExternalOrder(
            swapId = "swap",
            result = SettledExternalOrder.Result.REFUNDED,
            depositSent = true,
            durationMillis = 60_000,
        )
        assertEquals(expected, orderRepository.refreshExecution(key))
        assertNull(orderRepository.refreshExecution(key))
        orderRepository.refreshMissingResult(key)
    }

    @Test
    fun `a stale awaiting reply or a status failure cannot reopen an externally funded order`() = runTest {
        setup()
        saveLegacyOrder()
        val key = OrderAttemptKey(WALLET, REVIEW)
        status = statusResponse(state = "exchanging", actualPayAmount = "2.34")
        orderRepository.refreshExecution(key)
        status = statusResponse(state = "unknown", pollingDelay = 60)
        orderRepository.refreshExecution(key)
        val last = requireNotNull(orderRepository.getExecution(key))
        assertEquals(ExternalSwapExecution.Status.UNKNOWN, last.status)
        assertEquals(60, last.pollAfterSeconds)

        status = statusResponse(state = "awaiting_deposit")
        orderRepository.refreshExecution(key)
        doAnswer { throw IOException("Order unavailable") }.`when`(source).orderStatus(ORDER_ID, ORDER_KEY)
        assertTrue(runCatching { orderRepository.refreshExecution(key) }.exceptionOrNull() is IOException)
        assertEquals(last, orderRepository.getExecution(key))
        reopened().confirm(quote())
        assertEquals(0, signingRequests)
        assertEquals(ExternalSwapOrderState.DepositBlocked, reopened().observeState(WALLET, REVIEW).first())
    }

    @Test
    fun `a mismatched status cannot complete an order or change the wallet visibility`() = runTest {
        setup()
        saveLegacyOrder()
        val key = OrderAttemptKey(WALLET, REVIEW)
        status = statusResponse(state = "provider_added_state", pollingDelay = 60)
        orderRepository.refreshExecution(key)
        val unknown = requireNotNull(orderRepository.getExecution(key))
        assertEquals(State.UNKNOWN, orderDao.findWithStatus(WALLET, REVIEW.value)?.status?.state)
        assertEquals(ExternalSwapExecution.Status.UNKNOWN, unknown.status)
        assertEquals(listOf(key), orderRepository.unfinishedOrderKeys())

        status = statusResponse(state = "completed", payout = "different-recipient")
        assertTrue(runCatching { orderRepository.refreshExecution(key) }.exceptionOrNull() is IOException)
        assertEquals(unknown, orderRepository.getExecution(key))
        verifyNoInteractions(showReceivedAssetUseCase)

        status = statusResponse(state = "completed")
        orderRepository.refreshExecution(key)
        val completed = requireNotNull(orderRepository.getExecution(key))
        assertEquals(ExternalSwapExecution.Status.COMPLETED, completed.status)
        assertNull(completed.actualReceiveAmount)
        assertNull(completed.payoutTxHash)
    }

    @Test
    fun `late payout fills a completed order only once without another success notification`() = runTest {
        setup()
        saveLegacyOrder()
        val key = OrderAttemptKey(metaAccountId = WALLET, attemptId = REVIEW)
        status = statusResponse(state = "completed", actualPayAmount = "2.34", createdAt = Date(90), updatedAt = Date(100))
        orderRepository.refreshExecution(key)
        val completed = requireNotNull(orderRepository.getExecution(key))
        assertTrue(completed.hasIncompleteResult)

        status = statusResponse(
            state = "completed",
            actualPayAmount = "2.340",
            actualReceiveAmount = "0.115",
            depositHash = TX_HASH,
            payoutHash = "payout",
            refundHash = "unrelated",
            receiveAmount = "0.1",
            createdAt = Date(110),
            updatedAt = Date(120),
        )
        orderRepository.refreshExecution(key)
        assertEquals(1, statusRequests)
        orderRepository.refreshMissingResult(key)
        orderRepository.refreshMissingResult(key)

        val expected = completed.copy(actualReceiveAmount = BigDecimal("0.115"), depositTxHash = TX_HASH, payoutTxHash = "payout")
        assertEquals(expected, orderRepository.getExecution(key))
        assertEquals(90L, orderDao.findWithStatus(WALLET, REVIEW.value)?.status?.createdAt)
        assertEquals(2, statusRequests)
        verify(showReceivedAssetUseCase).onOwnFundsReceivedByWallet(WALLET, receive.fullId)
        assertTrue(orderRepository.unfinishedOrderKeys().isEmpty())
        assertTrue(requests.isEmpty())
        assertEquals(0, signingRequests)
    }

    @Test
    fun `late refund ignores conflicts stale data and a different final status`() = runTest {
        setup()
        saveLegacyOrder()
        val key = OrderAttemptKey(metaAccountId = WALLET, attemptId = REVIEW)
        status = statusResponse(state = "refunded", refundAmount = "2.1", depositHash = TX_HASH, updatedAt = Date(100))
        orderRepository.refreshExecution(key)
        val refunded = requireNotNull(orderRepository.getExecution(key))
        val rejected = listOf(
            statusResponse(state = "completed", actualReceiveAmount = "0.115", payoutHash = "payout"),
            statusResponse(state = "refunded", refundHash = "stale", updatedAt = Date(99)),
            statusResponse(state = "refunded", refundHash = "conflict", refundAmount = "2.2"),
            statusResponse(state = "refunded", refundHash = "invalid", depositHash = "another-deposit"),
            statusResponse(state = "refunded", refundHash = " "),
        )
        for (reply in rejected) {
            status = reply
            orderRepository.refreshMissingResult(key)
            assertEquals(refunded, orderRepository.getExecution(key))
        }

        status = statusResponse(state = "refunded", refundHash = "refund", orderId = "different")
        assertTrue(runCatching { orderRepository.refreshMissingResult(key) }.exceptionOrNull() is IOException)
        assertEquals(refunded, orderRepository.getExecution(key))

        status = statusResponse(state = "refunded", refundHash = "refund", actualPayAmount = "2.34", payoutHash = "unrelated")
        orderRepository.refreshMissingResult(key)
        assertEquals(refunded.copy(actualPayAmount = BigDecimal("2.34"), refundTxHash = "refund"), orderRepository.getExecution(key))
        verifyNoInteractions(showReceivedAssetUseCase)
    }

    @Test
    fun `result lookup skips active failed and expired orders`() = runTest {
        setup()
        saveLegacyOrder()
        val key = OrderAttemptKey(metaAccountId = WALLET, attemptId = REVIEW)
        orderRepository.refreshMissingResult(key)
        assertEquals(0, statusRequests)
        status = statusResponse(state = "failed")
        orderRepository.refreshExecution(key)
        val failed = requireNotNull(orderRepository.getExecution(key))
        assertTrue(!failed.copy(status = ExternalSwapExecution.Status.EXPIRED).hasIncompleteResult)
        orderRepository.refreshMissingResult(key)
        assertEquals(1, statusRequests)
        verifyNoInteractions(showReceivedAssetUseCase)
    }

    @Test
    fun `deleting the wallet while refreshing drops the provider reply`() = runTest {
        setup()
        saveLegacyOrder()
        val key = OrderAttemptKey(WALLET, REVIEW)
        doAnswer {
            orderDao.removeOrder(WALLET, REVIEW.value)
            statusResponse(state = "completed")
        }.`when`(source).orderStatus(ORDER_ID, ORDER_KEY)

        orderRepository.refreshExecution(key)

        assertNull(orderRepository.getExecution(key))
        assertTrue(orderRepository.unfinishedOrderKeys().isEmpty())
        verifyNoInteractions(showReceivedAssetUseCase)
    }

    @Test
    fun `on hold continues tracking until the refund details are saved`() = runTest {
        setup()
        saveLegacyOrder()
        val key = OrderAttemptKey(WALLET, REVIEW)
        status = statusResponse(state = "on_hold", pollingDelay = 300)
        orderRepository.refreshExecution(key)
        assertEquals(300, orderRepository.getExecution(key)?.pollAfterSeconds)
        assertEquals(listOf(key), orderRepository.unfinishedOrderKeys())

        status = statusResponse(state = "refunded", refundAmount = "2.1", refundHash = "refund-hash")
        orderRepository.refreshExecution(key)
        val refunded = requireNotNull(orderRepository.getExecution(key))
        assertEquals(ExternalSwapExecution.Status.REFUNDED, refunded.status)
        assertEquals(BigDecimal("2.1"), refunded.refundAmount)
        assertEquals("refund-hash", refunded.refundTxHash)
        assertTrue(refunded.isFinished)
        assertTrue(orderRepository.unfinishedOrderKeys().isEmpty())
        verifyNoInteractions(showReceivedAssetUseCase)
    }

    @Test
    fun `a lost answer allows a new order only on the next confirm even after reopening`() = runTest {
        for (failure in listOf(IOException("lost response"), CancellationException("request cancelled"))) {
            setup { request ->
                if (requests.size == 1) throw failure
                response(request)
            }
            val review = OrderAttemptId.create()
            val quote = quote()
            assertEquals(failure, runCatching { subject.confirm(quote, review) }.exceptionOrNull())
            val restored = reopened()
            assertEquals(ExternalSwapOrderState.CreationPending, restored.observeState(WALLET, review).first())
            assertEquals(1, requests.size)
            val updatedQuote = quote(planksIn = quote.planksIn * BigInteger.TEN)
            restored.confirm(updatedQuote, review)
            assertEquals(2, requests.size)
            assertEquals("23.4", requests.last().payAmount)
            assertEquals("23.4", orderDao.find(WALLET, review.value)?.payAmount)
            assertEquals(ExternalSwapOrderState.DepositSubmitted, restored.observeState(WALLET, review).first())
        }
    }

    @Test
    fun `overlapping confirms send a single order request`() = runTest {
        val quote = quote()
        setup { request ->
            if (requests.size == 1) {
                runBlocking { assertEquals(ExternalSwapOrderState.CreationPending, subject.confirm(quote)) }
            }
            response(request)
        }
        assertEquals(ExternalSwapOrderState.DepositSubmitted, subject.confirm(quote))
        assertEquals(1, requests.size)
        assertEquals(1, signingRequests)
        assertEquals(ExternalSwapOrderState.DepositSubmitted, subject.observeState(WALLET, REVIEW).first())
    }

    @Test
    fun `closing confirmation after receiving the order still persists the known result`() = runTest {
        lateinit var confirmation: Job
        setup { request ->
            confirmation.cancel()
            response(request)
        }
        confirmation = launch(start = CoroutineStart.LAZY) { subject.confirm(quote()) }
        confirmation.start()
        confirmation.join()

        assertTrue(confirmation.isCancelled)
        assertEquals(0, signingRequests)
        assertEquals(ExternalSwapOrderState.Created, subject.observeState(WALLET, REVIEW).first())
        verify(termsPreferences).markAccepted(SwapExchangeType.EXCHANGER_A)
    }

    @Test
    fun `closing confirmation keeps incomplete instructions and their valid order key`() = runTest {
        lateinit var confirmation: Job
        setup {
            confirmation.cancel()
            throw ExchangerAIncompleteOrder(orderId = ORDER_ID, orderKey = ORDER_KEY)
        }
        confirmation = launch(start = CoroutineStart.LAZY) { subject.confirm(quote()) }
        confirmation.start()
        confirmation.join()

        assertTrue(confirmation.isCancelled)
        assertEquals(0, signingRequests)
        assertEquals(ExternalSwapOrderState.DepositBlocked, reopened().observeState(WALLET, REVIEW).first())
        val encrypted = requireNotNull(orderDao.find(WALLET, REVIEW.value)?.created?.encryptedOrderKey)
        assertEquals(ORDER_KEY, orderKeyCipher.decrypt(ORDER_ID, encrypted))
    }

    @Test
    fun `closing confirmation still removes a regionally refused attempt`() = runTest {
        lateinit var confirmation: Job
        setup {
            confirmation.cancel()
            throw SwapRegionUnavailableException()
        }
        confirmation = launch(start = CoroutineStart.LAZY) { subject.confirm(quote()) }
        confirmation.start()
        confirmation.join()

        assertTrue(confirmation.isCancelled)
        assertEquals(0, signingRequests)
        assertEquals(ExternalSwapOrderState.NotStarted, reopened().observeState(WALLET, REVIEW).first())
    }

    @Test
    fun `a rejected order can be retried on a new confirm`() = runTest {
        setup { throw SwapRegionUnavailableException() }
        val quote = quote()
        assertTrue(runCatching { subject.confirm(quote) }.isFailure)
        assertEquals(ExternalSwapOrderState.NotStarted, subject.observeState(WALLET, REVIEW).first())
        verifyNoInteractions(termsPreferences)
        setup()
        subject.confirm(quote)
        assertEquals(ExternalSwapOrderState.DepositSubmitted, subject.observeState(WALLET, REVIEW).first())
    }

    @Test
    fun `unsupported routes and wallets never reserve or send an order`() = runTest {
        setup()
        for (quote in listOf(quote(mixed = true), quote(planksIn = BigInteger.ONE))) {
            assertTrue(runCatching { subject.confirm(quote) }.isFailure)
        }
        `when`(wallet.accountIdIn(receiveChain)).thenReturn(null)
        assertTrue(runCatching { subject.confirm(quote()) }.isFailure)
        `when`(wallet.type).thenReturn(LightMetaAccount.Type.WATCH_ONLY)
        val watchOnly = runCatching { subject.confirm(quote()) }.exceptionOrNull()
        assertTrue(watchOnly is WatchOnlySwapOrderException)
        assertEquals(ExternalSwapOrderState.NotStarted, subject.observeState(WALLET, REVIEW).first())
        assertTrue(requests.isEmpty())
        verifyNoInteractions(termsPreferences)
    }

    @Test
    fun `a wallet with delayed execution cannot create an order`() = runTest {
        setup()
        doAnswer { throw DelayedSwapDepositException() }.`when`(depositSender).requireImmediate(wallet)
        assertTrue(runCatching { subject.confirm(quote()) }.exceptionOrNull() is DelayedSwapDepositException)
        assertEquals(ExternalSwapOrderState.NotStarted, subject.observeState(WALLET, REVIEW).first())
        assertTrue(requests.isEmpty())
        assertEquals(0, signingRequests)
    }

    @Test
    fun `an order with a deposit address for the wrong network stays blocked after reopening Review`() = runTest {
        setup { response(it, deposit = receiveChain.addressOf(depositId)) }
        assertBlockedAfterReopening(BlockReason.INVALID_DEPOSIT_ADDRESS)
    }

    @Test
    fun `an order for a different pay amount keeps its ID without usable deposit instructions`() = runTest {
        setup { response(it, amount = "12.0") }
        assertBlockedAfterReopening(BlockReason.INVALID_AMOUNT)
    }

    @Test
    fun `a malformed payout keeps the order ID and blocks signing`() = runTest {
        setup { response(it, receiveAmount = "invalid") }
        assertBlockedAfterReopening(BlockReason.INVALID_AMOUNT)
    }

    @Test
    fun `a payout with a fraction of a plank is blocked before signing`() = runTest {
        setup { response(it, receiveAmount = "0.1200000001") }
        assertBlockedAfterReopening(BlockReason.INVALID_AMOUNT)
    }

    @Test
    fun `Pay accepts a payout exactly at the reviewed minimum`() = runTest {
        assertOrderAccepted(SwapDirection.SPECIFIED_IN, "0.1176")
    }

    @Test
    fun `Pay blocks an order one plank below the reviewed minimum`() = runTest {
        assertOutsideSwapLimitsAfterReopening(SwapDirection.SPECIFIED_IN, "0.117599999")
    }

    @Test
    fun `Receive accepts the smallest whole-plank payout within the reviewed rate`() = runTest {
        assertOrderAccepted(SwapDirection.SPECIFIED_OUT, "0.117647059")
    }

    @Test
    fun `Receive blocks an order one plank below the reviewed rate`() = runTest {
        assertOutsideSwapLimitsAfterReopening(SwapDirection.SPECIFIED_OUT, "0.117647058")
    }

    @Test
    fun `an order for a different payout address keeps its ID without usable deposit instructions`() = runTest {
        setup { response(it, payout = receiveChain.addressOf(refundId)) }
        assertBlockedAfterReopening(BlockReason.ADDRESS_MISMATCH)
    }

    @Test
    fun `a completed order stays identifiable and cannot receive another deposit`() = runTest {
        setup { response(it, state = "completed") }
        assertBlockedAfterReopening(BlockReason.NOT_AWAITING_DEPOSIT)
    }

    @Test
    fun `an incomplete response with a known order ID stays blocked after reopening Review`() = runTest {
        setup { throw ExchangerAIncompleteOrder(orderId = ORDER_ID) }
        assertBlockedAfterReopening(BlockReason.INCOMPLETE_RESPONSE)
        val key = OrderAttemptKey(metaAccountId = WALLET, attemptId = REVIEW)
        assertNull(orderRepository.getExecutionForTracking(key))
        assertEquals(ExternalSwapExecution.Status.DEPOSIT_BLOCKED, orderRepository.getExecution(key)?.status)
    }

    @Test
    fun `an order retains its encrypted key across submission and status refresh`() = runTest {
        setup()
        val key = OrderAttemptKey(metaAccountId = WALLET, attemptId = REVIEW)
        subject.confirm(quote())
        val created = requireNotNull(orderDao.find(WALLET, REVIEW.value)?.created)
        val encrypted = requireNotNull(created.encryptedOrderKey)
        assertFalse(encrypted.contains(ORDER_KEY))
        assertFalse(created.toString().contains(encrypted))

        orderRepository.refreshExecution(key)
        assertEquals(1, statusRequests)
        assertEquals(encrypted, orderDao.find(WALLET, REVIEW.value)?.created?.encryptedOrderKey)
    }

    @Test
    fun `a missing or swapped key cannot refresh or fund a saved order`() = runTest {
        setup()
        val saved = saveLegacyOrder()
        val created = requireNotNull(saved.created)
        val foreignKey = orderKeyCipher.encrypt("otherorder1234", ORDER_KEY)
        val key = OrderAttemptKey(metaAccountId = WALLET, attemptId = REVIEW)

        for (unusable in listOf(null, foreignKey)) {
            orderDao.update(saved.copy(created = created.copy(encryptedOrderKey = unusable)))
            assertTrue(runCatching { orderRepository.refreshExecution(key) }.exceptionOrNull() is IOException)
            assertTrue(runCatching { reopened().confirm(quote()) }.exceptionOrNull() is IOException)
        }

        assertEquals(0, statusRequests)
        assertEquals(0, signingRequests)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `a keystore failure cannot leave a payable order or sign a deposit`() = runTest {
        setup()
        val unavailable = mock(AesEncryptionKey::class.java)
        doAnswer { throw IOException("Key unavailable") }.`when`(unavailable).getOrCreate()
        val interactor = reopened(unavailable)

        assertTrue(runCatching { interactor.confirm(quote()) }.exceptionOrNull() is IOException)
        assertNull(orderDao.find(WALLET, REVIEW.value)?.created)
        assertEquals(1, requests.size)
        assertEquals(0, signingRequests)
        verifyNoInteractions(termsPreferences)
    }

    @Test
    fun `incomplete instructions keep a valid key without permitting a deposit`() = runTest {
        setup { throw ExchangerAIncompleteOrder(orderId = ORDER_ID, orderKey = ORDER_KEY) }
        assertBlockedAfterReopening(BlockReason.INCOMPLETE_RESPONSE)
        val key = OrderAttemptKey(metaAccountId = WALLET, attemptId = REVIEW)
        assertEquals(ORDER_ID, orderRepository.getExecutionForTracking(key)?.orderId)
        val encrypted = requireNotNull(orderDao.find(WALLET, REVIEW.value)?.created?.encryptedOrderKey)
        assertEquals(ORDER_KEY, orderKeyCipher.decrypt(ORDER_ID, encrypted))
    }

    @Test
    fun `a blocked order with an unqueryable ID is never polled`() = runTest {
        setup { throw ExchangerAIncompleteOrder(orderId = "Order-123", orderKey = ORDER_KEY) }
        val key = OrderAttemptKey(metaAccountId = WALLET, attemptId = REVIEW)

        assertEquals(ExternalSwapOrderState.DepositBlocked, subject.confirm(quote()))
        assertNull(orderRepository.getExecutionForTracking(key))
        assertEquals(0, signingRequests)
    }

    @Test
    fun `a local save failure keeps the attempt unfunded until a manual retry`() = runTest {
        setup()
        orderDao.failUpdate = true
        val quote = quote()
        assertTrue(runCatching { subject.confirm(quote) }.isFailure)
        assertEquals(ExternalSwapOrderState.CreationPending, subject.observeState(WALLET, REVIEW).first())
        assertEquals(1, requests.size)
        verifyNoInteractions(termsPreferences)
        orderDao.failUpdate = false
        subject.confirm(quote)
        assertEquals(2, requests.size)
        assertEquals(ExternalSwapOrderState.DepositSubmitted, subject.observeState(WALLET, REVIEW).first())
    }

    @Test
    fun `a cancelled signature is retried only on a new confirm for the same order`() = runTest {
        setup()
        val quote = quote()
        broadcast = { beforeBroadcast ->
            if (signingRequests == 1) throw SigningCancelledException()
            beforeBroadcast(TX_HASH)
            TX_HASH
        }

        assertTrue(runCatching { subject.confirm(quote) }.exceptionOrNull() is SigningCancelledException)
        val restored = reopened()
        assertEquals(ExternalSwapOrderState.Created, restored.observeState(WALLET, REVIEW).first())
        assertEquals(1, signingRequests)
        assertEquals(0, statusRequests)

        restored.confirm(quote)
        assertEquals(2, signingRequests)
        assertEquals(1, requests.size)
        assertEquals(1, statusRequests)
        assertEquals(ExternalSwapOrderState.DepositSubmitted, restored.observeState(WALLET, REVIEW).first())
    }

    @Test
    fun `continuing an unpaid order validates the provider again and never creates another order`() = runTest {
        setup()
        val quote = quote()
        val key = OrderAttemptKey(metaAccountId = WALLET, attemptId = REVIEW)
        broadcast = { throw SigningCancelledException() }
        assertTrue(runCatching { subject.confirm(quote) }.exceptionOrNull() is SigningCancelledException)

        val saved = orderRepository.observeHistoryState(key).first() as ExternalSwapHistoryState.Created
        assertEquals(ExternalSwapExecution.DepositState.ReadyToSubmit, saved.execution.depositState)
        broadcast = { beforeBroadcast ->
            val signing = orderRepository.observeHistoryState(key).first() as ExternalSwapHistoryState.Created
            assertEquals(ExternalSwapExecution.DepositState.Signing, signing.execution.depositState)
            beforeBroadcast(TX_HASH)
            TX_HASH
        }
        val step = SwapStepReference(swapId = "swap", stepId = "0", order = SwapStepReference.Order.Existing(ORDER_ID))
        assertEquals(ExternalSwapOrderState.DepositSubmitted, subject.confirm(quote, step = step))
        assertEquals(1, requests.size)
        assertEquals(1, statusRequests)
        val sent = orderRepository.observeHistoryState(key).first() as ExternalSwapHistoryState.Created
        assertEquals(ExternalSwapExecution.DepositState.Submitted, sent.execution.depositState)
    }

    @Test
    fun `a removed order cannot be recreated by a stale history confirmation`() = runTest {
        setup()
        val step = SwapStepReference(swapId = "swap", stepId = "0", order = SwapStepReference.Order.Existing(ORDER_ID))
        val error = runCatching { subject.confirm(quote(), step = step) }.exceptionOrNull()

        assertTrue(error is IllegalStateException)
        assertTrue(requests.isEmpty())
        assertEquals(0, signingRequests)
    }

    @Test
    fun `deleting the order before its signed hash is saved prevents broadcast`() = runTest {
        setup()
        var rpcCalls = 0
        broadcast = { beforeBroadcast ->
            orderDao.removeOrder(WALLET, REVIEW.value)
            beforeBroadcast(TX_HASH)
            rpcCalls++
            TX_HASH
        }

        val failure = runCatching { subject.confirm(quote()) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertEquals(1, signingRequests)
        assertEquals(0, rpcCalls)
        assertNull(orderDao.find(WALLET, REVIEW.value))
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `failed broadcast and cancellation writes release the signing claim for an explicit same-process retry`() = runTest {
        setup()
        val quote = quote()
        val observed = mutableListOf<ExternalSwapOrderState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            subject.observeState(WALLET, REVIEW).collect { observed += it }
        }
        var rpcCalls = 0
        broadcast = { beforeBroadcast ->
            if (signingRequests == 1) {
                testScheduler.runCurrent()
                assertEquals(ExternalSwapOrderState.DepositSigning, observed.last())
                orderDao.failUpdate = true
            }
            beforeBroadcast(TX_HASH)
            rpcCalls++
            TX_HASH
        }

        assertTrue(runCatching { subject.confirm(quote) }.exceptionOrNull() is IOException)
        runCurrent()
        assertEquals(
            listOf(ExchangerAOrderLocal.Submission.State.BROADCASTING, ExchangerAOrderLocal.Submission.State.CANCELLED),
            orderDao.failedSubmissionWrites,
        )
        assertEquals(ExchangerAOrderLocal.Submission.State.SIGNING, orderDao.find(WALLET, REVIEW.value)?.submission?.state)
        assertEquals(ExternalSwapOrderState.Created, observed.last())
        assertEquals(0, rpcCalls)

        orderDao.failUpdate = false
        subject.confirm(quote)
        assertEquals(1, requests.size)
        assertEquals(1, statusRequests)
        assertEquals(1, rpcCalls)
        assertEquals(ExternalSwapOrderState.DepositSubmitted, subject.observeState(WALLET, REVIEW).first())
    }

    @Test
    fun `rolling back the local reservation before broadcast permits explicit retry on the same order`() = runTest {
        setup()
        val quote = quote()
        val failure = IOException("Local transaction rolled back")
        broadcast = { beforeBroadcast ->
            val signing = requireNotNull(orderDao.find(WALLET, REVIEW.value))
            beforeBroadcast(TX_HASH)
            orderDao.update(signing)
            throw failure
        }

        assertEquals(failure, runCatching { subject.confirm(quote) }.exceptionOrNull())
        assertEquals(ExternalSwapOrderState.Created, subject.observeState(WALLET, REVIEW).first())
        broadcast = { beforeBroadcast ->
            beforeBroadcast(TX_HASH)
            TX_HASH
        }
        subject.confirm(quote)
        assertEquals(1, requests.size)
        assertEquals(TX_HASH, orderDao.find(WALLET, REVIEW.value)?.submission?.transactionHash)
    }

    @Test
    fun `a lost response after broadcast keeps the signed hash and prevents any resubmission`() = runTest {
        setup()
        broadcast = { beforeBroadcast ->
            beforeBroadcast(TX_HASH)
            val durable = requireNotNull(orderDao.find(WALLET, REVIEW.value)?.submission)
            assertEquals(ExchangerAOrderLocal.Submission.State.BROADCASTING, durable.state)
            assertEquals(TX_HASH, durable.transactionHash)
            val key = OrderAttemptKey(metaAccountId = WALLET, attemptId = REVIEW)
            val active = orderRepository.observeHistoryState(key).first() as ExternalSwapHistoryState.Created
            assertEquals(ExternalSwapExecution.DepositState.Submitting, active.execution.depositState)
            throw IOException("Connection closed during submit")
        }

        val quote = quote()
        assertEquals(ExternalSwapOrderState.DepositSubmissionUnknown, subject.confirm(quote))
        val key = OrderAttemptKey(metaAccountId = WALLET, attemptId = REVIEW)
        val dropped = orderRepository.observeHistoryState(key).first() as ExternalSwapHistoryState.Created
        assertEquals(ExternalSwapExecution.DepositState.SubmissionUnknown, dropped.execution.depositState)
        val restored = reopened()
        assertEquals(ExternalSwapOrderState.DepositSubmissionUnknown, restored.observeState(WALLET, REVIEW).first())
        assertEquals(ExternalSwapOrderState.DepositSubmissionUnknown, restored.confirm(quote))
        assertEquals(1, signingRequests)
        assertEquals(1, requests.size)
        assertEquals(TX_HASH, orderDao.find(WALLET, REVIEW.value)?.submission?.transactionHash)
    }

    @Test
    fun `an RPC error after broadcast stays unknown after restart and cannot repeat the transfer`() = runTest {
        setup()
        broadcast = { beforeBroadcast ->
            beforeBroadcast(TX_HASH)
            throw RpcException("Invalid transaction")
        }
        val quote = quote()
        assertEquals(ExternalSwapOrderState.DepositSubmissionUnknown, subject.confirm(quote))
        val restored = reopened()
        assertEquals(ExternalSwapOrderState.DepositSubmissionUnknown, restored.observeState(WALLET, REVIEW).first())
        assertEquals(ExternalSwapOrderState.DepositSubmissionUnknown, restored.confirm(quote))
        assertEquals(1, signingRequests)
        assertEquals(1, requests.size)
        val durable = requireNotNull(orderDao.find(WALLET, REVIEW.value)?.submission)
        assertEquals(ExchangerAOrderLocal.Submission.State.BROADCASTING, durable.state)
        assertEquals(TX_HASH, durable.transactionHash)
    }

    @Test
    fun `overlapping confirms return the current signing or recorded hash state without a second transfer`() = runTest {
        setup()
        val quote = quote()
        broadcast = { beforeBroadcast ->
            assertEquals(ExternalSwapOrderState.DepositSigning, subject.confirm(quote))
            beforeBroadcast(TX_HASH)
            assertEquals(ExternalSwapOrderState.DepositSubmissionUnknown, subject.confirm(quote))
            TX_HASH
        }

        assertEquals(ExternalSwapOrderState.DepositSubmitted, subject.confirm(quote))
        assertEquals(1, requests.size)
        assertEquals(1, signingRequests)
    }

    @Test
    fun `failures before recording a hash preserve their cause and leave the deposit available`() = runTest {
        setup()
        val failures = listOf(IOException("Signing unavailable"), RpcException("Signing failed"), CancellationException("Signing cancelled"))
        for (failure in failures) {
            val attempt = OrderAttemptId.create()
            broadcast = { throw failure }

            assertEquals(failure, runCatching { subject.confirm(quote(), attempt) }.exceptionOrNull())
            assertEquals(ExternalSwapOrderState.Created, subject.observeState(WALLET, attempt).first())
            assertNull(orderDao.find(WALLET, attempt.value)?.submission?.transactionHash)
        }
        assertEquals(failures.size, signingRequests)
    }

    @Test
    fun `coroutine cancellation after recording a hash propagates without releasing the deposit for retry`() = runTest {
        setup()
        val cancellation = CancellationException("Screen closed")
        broadcast = { beforeBroadcast ->
            beforeBroadcast(TX_HASH)
            throw cancellation
        }
        val quote = quote()

        assertEquals(cancellation, runCatching { subject.confirm(quote) }.exceptionOrNull())
        assertEquals(ExternalSwapOrderState.DepositSubmissionUnknown, reopened().confirm(quote))
        assertEquals(1, signingRequests)
        assertEquals(TX_HASH, orderDao.find(WALLET, REVIEW.value)?.submission?.transactionHash)
    }

    @Test
    fun `a mismatching accepted hash returns an unknown deposit without permitting another transfer`() = runTest {
        setup()
        broadcast = { beforeBroadcast ->
            beforeBroadcast(TX_HASH)
            "different-hash"
        }
        val quote = quote()

        assertEquals(ExternalSwapOrderState.DepositSubmissionUnknown, subject.confirm(quote))
        assertEquals(ExternalSwapOrderState.DepositSubmissionUnknown, reopened().confirm(quote))
        assertEquals(1, signingRequests)
    }

    @Test
    fun `a failed submitted write returns the durable unknown deposit state`() = runTest {
        setup()
        broadcast = { beforeBroadcast ->
            beforeBroadcast(TX_HASH)
            orderDao.failUpdate = true
            TX_HASH
        }
        val quote = quote()

        assertEquals(ExternalSwapOrderState.DepositSubmissionUnknown, subject.confirm(quote))
        orderDao.failUpdate = false
        assertEquals(ExternalSwapOrderState.DepositSubmissionUnknown, reopened().confirm(quote))
        assertEquals(1, signingRequests)
        assertEquals(Submission.State.BROADCASTING, orderDao.find(WALLET, REVIEW.value)?.submission?.state)
    }

    @Test
    fun `a rejection reconciled during broadcast wins over the successful node response`() = runTest {
        setup()
        broadcast = { beforeBroadcast ->
            beforeBroadcast(TX_HASH)
            orderRepository.rejectDeposit(OrderAttemptKey(WALLET, REVIEW), TX_HASH)
            TX_HASH
        }
        val quote = quote()

        assertEquals(ExternalSwapOrderState.DepositRejected, subject.confirm(quote))
        assertEquals(ExternalSwapOrderState.DepositRejected, reopened().confirm(quote))
        assertEquals(1, signingRequests)
        assertEquals(Submission.State.REJECTED, orderDao.find(WALLET, REVIEW.value)?.submission?.state)
    }

    @Test
    fun `a rejected deposit is followed until the provider closes the order`() = runTest {
        setup()
        subject.confirm(quote())
        val key = OrderAttemptKey(WALLET, REVIEW)
        val saved = requireNotNull(orderDao.find(WALLET, REVIEW.value))
        orderDao.update(saved.copy(submission = saved.submission?.copy(state = Submission.State.REJECTED)))
        val rejected = requireNotNull(orderRepository.getExecution(key))
        assertEquals(ExternalSwapExecution.Status.DEPOSIT_FAILED, rejected.status)
        assertTrue(rejected.awaitsProviderResult)
        assertEquals(listOf(key), orderRepository.unfinishedOrderKeys())

        status = statusResponse(state = "completed", depositHash = TX_HASH, actualReceiveAmount = "0.118")
        orderRepository.refreshExecution(key)
        val completed = requireNotNull(orderRepository.getExecution(key))
        assertEquals(ExternalSwapExecution.Status.COMPLETED, completed.status)
        assertFalse(completed.awaitsProviderResult)
        verify(showReceivedAssetUseCase).onOwnFundsReceivedByWallet(WALLET, receive.fullId)
    }

    @Test
    fun `a rejected deposit stays failed when its order expires`() = runTest {
        setup()
        subject.confirm(quote())
        val key = OrderAttemptKey(WALLET, REVIEW)
        val saved = requireNotNull(orderDao.find(WALLET, REVIEW.value))
        orderDao.update(saved.copy(submission = saved.submission?.copy(state = Submission.State.REJECTED)))

        status = statusResponse(state = "expired")
        orderRepository.refreshExecution(key)
        val expired = requireNotNull(orderRepository.getExecution(key))
        assertEquals(ExternalSwapExecution.Status.DEPOSIT_FAILED, expired.status)
        assertEquals(ExternalSwapExecution.DepositState.Rejected, expired.depositState)
        assertFalse(expired.awaitsProviderResult)
    }

    @Test
    fun `a confirmation reconciled before a lost node response returns the confirmed deposit state`() = runTest {
        setup()
        broadcast = { beforeBroadcast ->
            beforeBroadcast(TX_HASH)
            orderRepository.confirmDeposit(OrderAttemptKey(WALLET, REVIEW), TX_HASH)
            throw IOException("Node response lost")
        }

        assertEquals(ExternalSwapOrderState.DepositSubmitted, subject.confirm(quote()))
        assertEquals(1, signingRequests)
        assertEquals(Submission.State.SUBMITTED, orderDao.find(WALLET, REVIEW.value)?.submission?.state)
    }

    @Test
    fun `an older ready order is checked with the provider before an explicit deposit`() = runTest {
        setup()
        saveLegacyOrder()
        status = statusResponse()
        assertEquals(ExternalSwapOrderState.Created, subject.observeState(WALLET, REVIEW).first())
        assertEquals(0, signingRequests)
        assertEquals(0, statusRequests)
        val differentPayAmount = quote(planksIn = 3_000_000_000.toBigInteger())
        assertTrue(runCatching { subject.confirm(differentPayAmount) }.isFailure)
        assertEquals(0, signingRequests)

        subject.confirm(quote())
        assertEquals(1, statusRequests)
        assertTrue(requests.isEmpty())
        assertEquals(1, signingRequests)
        assertEquals(ExternalSwapOrderState.DepositSubmitted, subject.observeState(WALLET, REVIEW).first())
    }

    @Test
    fun `an order removed during the status check is not signed or recreated`() = runTest {
        setup()
        saveLegacyOrder()
        doAnswer {
            orderDao.removeOrder(WALLET, REVIEW.value)
            statusResponse()
        }.`when`(source).orderStatus(ORDER_ID, ORDER_KEY)

        val failure = runCatching { subject.confirm(quote()) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertEquals(0, signingRequests)
        assertTrue(requests.isEmpty())
        assertNull(orderDao.find(WALLET, REVIEW.value))
    }

    @Test
    fun `a previous process that stopped before broadcast leaves an explicit retry available`() = runTest {
        setup()
        val oldOrder = saveLegacyOrder()
        val reviewed = ExchangerAOrderLocal.ReviewedDeposit(
            specifiedSide = ExchangerAOrderLocal.SpecifiedSide.RECEIVE,
            requestedAmount = quote().requestedAmount,
            amountLimit = 2_386_800_000.toBigInteger(),
            feeAssetId = feeAsset.id,
            feeAmount = submissionFee.amount,
            confirmedAt = 1L,
        )
        val abandonedSigning = oldOrder.copy(
            reviewedDeposit = reviewed,
            submission = ExchangerAOrderLocal.Submission(ExchangerAOrderLocal.Submission.State.SIGNING, "previous-process", attempt = 1),
        )
        orderDao.update(abandonedSigning)
        status = statusResponse()

        assertEquals(ExternalSwapOrderState.Created, subject.observeState(WALLET, REVIEW).first())
        assertEquals(0, signingRequests)
        subject.confirm(quote())
        assertEquals(1, signingRequests)
        assertEquals(1, statusRequests)
        assertTrue(requests.isEmpty())
        assertEquals(2, orderDao.find(WALLET, REVIEW.value)?.submission?.attempt)
    }

    @Test
    fun `an expired order with an abandoned signature clears the signing claim and blocks the deposit`() = runTest {
        setup()
        val savedOrder = saveLegacyOrder()
        val abandonedSigning = ExchangerAOrderLocal.Submission(ExchangerAOrderLocal.Submission.State.SIGNING, "previous-process", attempt = 1)
        orderDao.update(savedOrder.copy(submission = abandonedSigning))
        status = statusResponse(state = "expired")
        subject.confirm(quote())

        assertEquals(1, statusRequests)
        assertTrue(requests.isEmpty())
        assertEquals(0, signingRequests)
        assertNull(orderDao.find(WALLET, REVIEW.value)?.submission)
        assertEquals(savedOrder.created?.deposit, orderDao.find(WALLET, REVIEW.value)?.created?.deposit)
        assertEquals(ExternalSwapOrderState.DepositBlocked, subject.observeState(WALLET, REVIEW).first())
    }

    @Test
    fun `an order that expires while the user signs is never broadcast`() = runTest {
        setup()
        whileSigning = { status = statusResponse(state = "expired") }
        broadcast = { error("Unexpected broadcast") }

        assertEquals(ExternalSwapOrderState.DepositBlocked, subject.confirm(quote()))
        assertEquals(1, signingRequests)
        assertNull(orderDao.find(WALLET, REVIEW.value)?.submission)
        assertEquals(1, checksAfterSigning)
        assertEquals(ExternalSwapOrderState.DepositBlocked, reopened().confirm(quote()))
        assertEquals(1, signingRequests)
    }

    @Test
    fun `a payout that drops below the reviewed limit while the user signs is never broadcast`() = runTest {
        setup()
        whileSigning = { status = statusResponse(receiveAmount = "0.05") }
        broadcast = { error("Unexpected broadcast") }

        val expected = ExternalSwapOrderState.OutsideSwapLimits(BigDecimal("2.34"), BigDecimal("0.05"))
        assertEquals(expected, subject.confirm(quote()))
        assertEquals(1, signingRequests)
    }

    @Test
    fun `an unavailable order status after signing keeps the order unpaid for an explicit retry`() = runTest {
        setup()
        whileSigning = { status = statusResponse(state = "unknown") }
        assertTrue(runCatching { subject.confirm(quote()) }.exceptionOrNull() is IOException)
        assertNull(orderDao.find(WALLET, REVIEW.value)?.submission?.transactionHash)
        assertEquals(ExternalSwapOrderState.Created, subject.observeState(WALLET, REVIEW).first())

        whileSigning = {}
        status = statusResponse()
        assertEquals(ExternalSwapOrderState.DepositSubmitted, subject.confirm(quote()))
        assertEquals(1, requests.size)
    }

    @Test
    fun `a different order returned by GET cannot authorize a deposit even with the same address`() = runTest {
        setup()
        val order = saveLegacyOrder()
        status = statusResponse(orderId = "different")

        assertTrue(runCatching { subject.confirm(quote()) }.exceptionOrNull() is IOException)
        assertEquals(order, orderDao.find(WALLET, REVIEW.value))
        assertEquals(0, signingRequests)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `a deposit already observed by the provider blocks a second transfer`() = runTest {
        setup()
        saveLegacyOrder()
        status = statusResponse(actualPayAmount = "0.01")

        subject.confirm(quote())
        reopened().confirm(quote())

        assertEquals(ExternalSwapOrderState.DepositBlocked, subject.observeState(WALLET, REVIEW).first())
        assertEquals(1, statusRequests)
        assertEquals(0, signingRequests)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `an unknown provider status leaves the same order available for an explicit retry`() = runTest {
        setup()
        val savedOrder = saveLegacyOrder()
        status = statusResponse(state = "unknown")

        assertTrue(runCatching { subject.confirm(quote()) }.exceptionOrNull() is IOException)
        assertEquals(savedOrder, orderDao.find(WALLET, REVIEW.value))
        assertEquals(0, signingRequests)

        status = statusResponse()
        reopened().confirm(quote())

        assertEquals(2, statusRequests)
        assertEquals(1, signingRequests)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `a new provider estimate outside the restored review limit prevents a deposit`() = runTest {
        setup()
        saveLegacyOrder()
        status = statusResponse(receiveAmount = "0.11")
        subject.confirm(quote())

        assertEquals(ExternalSwapOrderState.OutsideSwapLimits(BigDecimal("2.34"), BigDecimal("0.11")), subject.observeState(WALLET, REVIEW).first())
        assertEquals(1, statusRequests)
        assertEquals(0, signingRequests)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `an accepted floating rate still cannot create a payout below the recipient minimum`() = runTest {
        setup()
        val receiveId = receive.fullId
        `when`(assetsValidationContext.getExistentialDeposit(receiveId)).thenReturn(119_000_000.toBigInteger())
        subject.confirm(quote())

        assertEquals(1, requests.size)
        assertEquals(0, signingRequests)
        assertNull(orderDao.find(WALLET, REVIEW.value)?.created?.deposit)
    }

    private suspend fun saveLegacyOrder(): ExchangerAOrderLocal {
        val attempt = ExchangerAOrderLocal(
            metaId = WALLET,
            orderAttemptId = REVIEW.value,
            payChainId = pay.chainId,
            payAssetId = pay.id,
            receiveChainId = receive.chainId,
            receiveAssetId = receive.id,
            exchangerPayAssetId = pay.id,
            exchangerReceiveAssetId = receive.id,
            payAmount = "2.34",
            estimatedReceiveAmount = "0.12",
            payoutAddress = receiveChain.addressOf(payoutId),
            refundAddress = payChain.addressOf(refundId),
        )
        val deposit = ExchangerAOrderLocal.Deposit(30, payChain.addressOf(depositId))
        val created = ExchangerAOrderLocal.Created(
            orderId = ORDER_ID,
            deposit = deposit,
            amounts = ExchangerAOrderLocal.Amounts(payAmount = "2.34", receiveAmount = "0.118"),
            encryptedOrderKey = orderKeyCipher.encrypt(ORDER_ID, ORDER_KEY)
        )
        val legacyOrder = attempt.copy(created = created)
        assertTrue(orderDao.insertIfAbsent(legacyOrder))
        return legacyOrder
    }

    private suspend fun assertOrderAccepted(direction: SwapDirection, payout: String) {
        setup { response(it, receiveAmount = payout) }
        assertEquals(ExternalSwapOrderState.DepositSubmitted, subject.confirm(quote(direction = direction)))

        assertEquals(ExternalSwapOrderState.DepositSubmitted, subject.observeState(WALLET, REVIEW).first())
        val created = requireNotNull(orderDao.find(WALLET, REVIEW.value)?.created)
        assertEquals(ExchangerAOrderLocal.Amounts("2.34", payout), created.amounts)
        assertEquals(payChain.addressOf(depositId), created.deposit?.depositAddress)
        verify(termsPreferences).markAccepted(SwapExchangeType.EXCHANGER_A)
    }

    private suspend fun assertOutsideSwapLimitsAfterReopening(direction: SwapDirection, payout: String) {
        setup { response(it, receiveAmount = payout) }
        val quote = quote(direction = direction)
        val expected = ExternalSwapOrderState.OutsideSwapLimits(BigDecimal("2.34"), BigDecimal(payout))
        assertEquals(expected, subject.confirm(quote))

        val restored = reopened()
        assertEquals(expected, restored.observeState(WALLET, REVIEW).first())
        assertEquals(expected, restored.confirm(quote))

        val created = requireNotNull(orderDao.find(WALLET, REVIEW.value)?.created)
        assertEquals(ORDER_ID, created.orderId)
        assertEquals(BlockReason.OUTSIDE_SWAP_LIMITS, created.blockReason)
        assertEquals(ExchangerAOrderLocal.Amounts("2.34", payout), created.amounts)
        assertNull(created.deposit)
        assertEquals(0, signingRequests)
        assertEquals(1, requests.size)
        verifyNoInteractions(termsPreferences)
    }

    private suspend fun assertBlockedAfterReopening(reason: BlockReason) {
        val quote = quote()
        assertEquals(ExternalSwapOrderState.DepositBlocked, subject.confirm(quote))

        val restored = reopened()
        assertEquals(ExternalSwapOrderState.DepositBlocked, restored.observeState(WALLET, REVIEW).first())
        assertEquals(ExternalSwapOrderState.DepositBlocked, restored.confirm(quote))

        val created = requireNotNull(orderDao.find(WALLET, REVIEW.value)?.created)
        assertEquals(ORDER_ID, created.orderId)
        assertEquals(reason, created.blockReason)
        assertNull(created.deposit)
        assertNull(created.amounts)
        assertEquals(0, signingRequests)
        assertEquals(1, requests.size)
        verifyNoInteractions(termsPreferences)
    }

    private suspend fun setup(create: (ExchangerAOrderRequest) -> ExchangerACreatedOrderRemote = { response(it) }) {
        `when`(debugSettings.changeNowSimulation()).thenReturn(ChangeNowSimulation.DISABLED)
        requests.clear()
        val receiveId = receive.fullId
        `when`(assetsValidationContextFactory.create(WALLET)).thenReturn(assetsValidationContext)
        `when`(assetsValidationContext.getExistentialDeposit(receiveId)).thenReturn(BigInteger.ZERO)
        `when`(assetsValidationContext.getAsset(receive)).thenReturn(receiveBalance)
        `when`(receiveBalance.balanceCountedTowardsEDInPlanks).thenReturn(BigInteger.ZERO)
        statusRequests = 0
        checksAfterSigning = 0
        signedAmounts.clear()
        `when`(wallet.type).thenReturn(LightMetaAccount.Type.SECRETS)
        `when`(wallet.id).thenReturn(WALLET)
        `when`(payChain.id).thenReturn(pay.chainId)
        `when`(receiveChain.id).thenReturn(receive.chainId)
        `when`(payChain.addressPrefix).thenReturn(0)
        `when`(receiveChain.addressPrefix).thenReturn(42)
        `when`(chainRegistry.getChain(pay.chainId)).thenReturn(payChain)
        `when`(chainRegistry.getChain(receive.chainId)).thenReturn(receiveChain)
        `when`(accountRepository.getMetaAccount(WALLET)).thenReturn(wallet)
        `when`(wallet.accountIdIn(payChain)).thenReturn(refundId)
        `when`(wallet.accountIdIn(receiveChain)).thenReturn(payoutId)
        doAnswer { invocation ->
            val request = invocation.getArgument<ExchangerAOrderRequest>(0)
            requests += request
            create(request)
        }.`when`(source).createOrder(any(), any())
        doAnswer {
            if (checkingAfterSigning) checksAfterSigning++ else statusRequests++
            status ?: statusResponse(requests.last().payAmount)
        }.`when`(source).orderStatus(ORDER_ID, ORDER_KEY)
        doAnswer { invocation ->
            signedAmounts += invocation.getArgument<BigInteger>(4)
            assertEquals(wallet, invocation.getArgument<MetaAccount>(0))
            assertEquals(payChain, invocation.getArgument<Chain>(1))
            assertEquals(pay, invocation.getArgument<Chain.Asset>(2))
            assertEquals(payChain.addressOf(depositId), invocation.getArgument<String>(3))
            val fee = invocation.getArgument<SubmissionFee>(5)
            assertEquals(submissionFee.asset, fee.asset)
            assertEquals(submissionFee.amount, fee.amount)
            val beforeBroadcast = invocation.getArgument<suspend (String) -> Unit>(7)
            val afterSigning = invocation.getArgument<suspend () -> Unit>(6)
            runBlocking {
                whileSigning()
                checkingAfterSigning = true
                try {
                    afterSigning()
                } finally {
                    checkingAfterSigning = false
                }
                broadcast(beforeBroadcast)
            }
        }.`when`(depositSender).submit(any(), any(), any(), any(), any(), any(), any(), any())
    }

    private fun statusResponse(
        payAmount: String = "2.34",
        receiveAmount: String = "0.118",
        state: String = "awaiting_deposit",
        actualPayAmount: String? = null,
        actualReceiveAmount: String? = null,
        depositHash: String? = null,
        payoutHash: String? = null,
        refundAmount: String? = null,
        refundHash: String? = null,
        pollingDelay: Int? = 30,
        payout: String = receiveChain.addressOf(payoutId),
        createdAt: Date? = null,
        updatedAt: Date? = null,
        orderId: String = ORDER_ID,
        depositAddress: String = payChain.addressOf(depositId),
    ) = ExchangerAOrderStatusRemote(
        orderId = orderId,
        state = state,
        pollAfterSeconds = pollingDelay,
        payAmount = ExchangerAOrderStatusRemote.Amount(payAmount, actual = actualPayAmount),
        receiveAmount = ExchangerAOrderStatusRemote.Amount(receiveAmount, actual = actualReceiveAmount),
        depositAddress = depositAddress,
        payoutAddress = payout,
        refundAddress = payChain.addressOf(refundId),
        depositTxHash = depositHash,
        payoutTxHash = payoutHash,
        refund = ExchangerAOrderStatusRemote.Refund(refundAmount, refundHash),
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

    private fun reopened(encryptionKey: AesEncryptionKey = this.encryptionKey): ExternalSwapOrderInteractor {
        val sessions = SwapOrderSessions()
        val cipher = AesGcmCipher(encryptionKey)
        val orderKeyCipher = ExchangerAOrderKeyCipher(cipher)
        val orderRepository = ExchangerAOrderRepository(
            source = source,
            orderKeyCipher = orderKeyCipher,
            orderDao = orderDao,
            amountConstraints = amountConstraints,
            showReceivedAssetUseCase = showReceivedAssetUseCase,
            swapSource = swapSource,
            orderSessions = sessions
        )
        return ExternalSwapOrderInteractor(
            accountRepository = accountRepository,
            chainRegistry = chainRegistry,
            orderRepository = orderRepository,
            depositSender = depositSender,
            assetsValidationContextFactory = assetsValidationContextFactory,
            termsPreferences = termsPreferences,
            orderSessions = sessions,
            debugSettings = debugSettings,
            orderAnalytics = orderAnalytics,
        )
    }

    private fun response(
        request: ExchangerAOrderRequest,
        state: String = "awaiting_deposit",
        amount: String = request.payAmount,
        receiveAmount: String = "0.118",
        deposit: String = payChain.addressOf(depositId),
        payout: String = request.payoutAddress,
        orderId: String = ORDER_ID,
    ) = ExchangerACreatedOrderRemote(
        orderId = orderId,
        orderKey = ORDER_KEY,
        state = state,
        pollAfterSeconds = 30,
        depositAddress = deposit,
        payAmount = amount,
        receiveAmount = receiveAmount,
        payoutAddress = payout,
        refundAddress = request.refundAddress,
    )

    private fun quote(
        planksIn: BigInteger = BigInteger("2340000000"),
        mixed: Boolean = false,
        direction: SwapDirection = SwapDirection.SPECIFIED_OUT,
        simulation: ChangeNowSimulation = ChangeNowSimulation.DISABLED,
        pair: ExchangerASwapPair = ExchangerASwapPair(assetIn = pay, assetOut = receive, remoteAssetInId = pay.id, remoteAssetOutId = receive.id),
    ): SwapQuote {
        val planksOut = BigInteger("120000000")
        val edge = mock(ExchangerAGraphEdge::class.java)
        whenever(edge.pair).thenReturn(pair)
        `when`(edge.exchangeType).thenReturn(SwapExchangeType.EXCHANGER_A)
        val from = pay.fullId
        val to = receive.fullId
        `when`(edge.from).thenReturn(from)
        `when`(edge.to).thenReturn(to)
        val external: QuotedEdge<SwapGraphEdge> = when (direction) {
            SwapDirection.SPECIFIED_IN -> QuotedEdge(quotedAmount = planksIn, quote = planksOut, edge = edge, simulation = simulation)
            SwapDirection.SPECIFIED_OUT -> QuotedEdge(quotedAmount = planksOut, quote = planksIn, edge = edge, simulation = simulation)
        }
        val path = if (mixed) {
            val preceding = mock(SwapGraphEdge::class.java)
            `when`(preceding.from).thenReturn(from)
            `when`(preceding.to).thenReturn(from)
            `when`(preceding.exchangeType).thenReturn(SwapExchangeType.HYDRATION)
            listOf(QuotedEdge(planksIn, planksIn, preceding), external)
        } else {
            listOf(external)
        }
        val requestedAmount = when (direction) {
            SwapDirection.SPECIFIED_IN -> planksIn
            SwapDirection.SPECIFIED_OUT -> planksOut + BigInteger.ONE
        }
        return SwapQuote(
            amountIn = ChainAssetWithAmount(pay, planksIn),
            amountOut = ChainAssetWithAmount(receive, planksOut),
            requestedAmount = requestedAmount,
            priceImpact = Fraction.ZERO,
            executionEstimate = null,
            quotedPath = QuotedPath(direction, path, PathRoughFeeEstimation.zero(), netAmountOut = planksOut, requestedAmount = requestedAmount),
            direction = direction,
        )
    }

    private suspend fun ExternalSwapOrderInteractor.confirm(
        quote: SwapQuote,
        attemptId: OrderAttemptId = REVIEW,
        step: SwapStepReference = SwapStepReference(swapId = "swap", stepId = "0"),
    ): ExternalSwapOrderState {
        val edge = quote.quotedPath.path.last()
        val reviewedLimit = SwapLimit(quote.direction, edge.quotedAmount, 2.percents, edge.quote)
        return submitDeposit(WALLET, step, attemptId, quote, reviewedLimit, submissionFee)
    }

    private fun asset(chainId: String, id: Int) = Chain.Asset(
        icon = null,
        id = id,
        priceId = null,
        chainId = chainId,
        symbol = TokenSymbol(chainId),
        precision = 9.asPrecision(),
        buyProviders = emptyMap(),
        sellProviders = emptyMap(),
        staking = emptyList(),
        type = Chain.Asset.Type.Native,
        source = Chain.Asset.Source.DEFAULT,
        name = chainId,
    )

    private class InMemoryOrders : ExchangerAOrderDao() {
        private val rows = mutableMapOf<Pair<Long, String>, MutableStateFlow<ExchangerAOrderLocal?>>()
        private val history = MutableStateFlow<List<ExchangerAOrderLocal>>(emptyList())
        var failUpdate = false
        val failedSubmissionWrites = mutableListOf<ExchangerAOrderLocal.Submission.State>()

        private fun row(metaId: Long, orderAttemptId: String) = rows.getOrPut(metaId to orderAttemptId) { MutableStateFlow(null) }

        override suspend fun find(metaId: Long, orderAttemptId: String) = row(metaId, orderAttemptId).value

        override fun observe(metaId: Long, orderAttemptId: String): Flow<ExchangerAOrderLocal?> = row(metaId, orderAttemptId)

        private val statuses = MutableStateFlow<Map<String, ExchangerAOrderStatusLocal>>(emptyMap())

        override fun observeWithStatus(metaId: Long, orderAttemptId: String) = row(metaId, orderAttemptId).combine(statuses) { order, stored ->
            order?.let { ExchangerAOrderWithStatus(it, stored[it.created?.orderId]) }
        }

        override suspend fun findWithStatus(metaId: Long, orderAttemptId: String) = find(metaId, orderAttemptId)?.let { order ->
            ExchangerAOrderWithStatus(order, statuses.value[order.created?.orderId])
        }

        override fun observeHistory(metaId: Long) = history.combine(statuses) { orders, storedStatuses ->
            orders.filter { it.metaId == metaId && it.created != null }
                .map { ExchangerAOrderWithStatus(it, storedStatuses[it.created?.orderId]) }
                .sortedByDescending { it.order.createdAt ?: it.status?.createdAt ?: it.order.reviewedDeposit?.confirmedAt }
        }

        override suspend fun unfinishedAttempts(finalStates: List<State>): List<AttemptId> = rows.values.mapNotNull { it.value }.filter {
            it.created != null && statuses.value[it.created?.orderId]?.state !in finalStates
        }.map { AttemptId(it.metaId, it.orderAttemptId) }

        override suspend fun saveStatus(status: ExchangerAOrderStatusLocal) {
            statuses.value += (status.orderId to status)
        }

        override suspend fun reconcileSubmission(
            metaId: Long,
            orderAttemptId: String,
            hash: String,
            fromStates: List<ExchangerAOrderLocal.Submission.State>,
            newState: ExchangerAOrderLocal.Submission.State,
        ) {
            val order = find(metaId, orderAttemptId) ?: return
            val submission = order.submission ?: return
            if (submission.transactionHash == hash && submission.state in fromStates && statuses.value[order.created?.orderId]?.depositClosed != true) {
                updateRow(order.copy(submission = submission.copy(state = newState)))
            }
        }

        override suspend fun insertRow(order: ExchangerAOrderLocal): Long {
            if (!row(order.metaId, order.orderAttemptId).compareAndSet(null, order)) return -1L
            history.value = rows.values.mapNotNull { it.value }
            return 1L
        }

        override suspend fun updateRow(order: ExchangerAOrderLocal): Int {
            if (failUpdate) {
                order.submission?.let { failedSubmissionWrites += it.state }
                throw IOException("Save failed")
            }
            val storedOrder = row(order.metaId, order.orderAttemptId)
            if (storedOrder.value == null) return 0

            storedOrder.value = order
            history.value = rows.values.mapNotNull { it.value }
            return 1
        }

        override suspend fun updateSignedSubmission(metaId: Long, orderAttemptId: String, signedHash: String, newState: Submission.State): Int {
            val order = find(metaId, orderAttemptId) ?: return 0
            val submission = order.submission ?: return 0
            if (statuses.value[order.created?.orderId]?.depositClosed == true) return 0
            if (submission.state != Submission.State.SIGNING || submission.transactionHash != null) return 0
            return updateRow(order.copy(submission = submission.copy(state = newState, transactionHash = signedHash)))
        }

        override suspend fun updateSubmissionStateRow(metaId: Long, orderAttemptId: String, newState: Submission.State): Int {
            val order = find(metaId, orderAttemptId) ?: return 0
            val submission = order.submission ?: return 0
            if (newState == Submission.State.CANCELLED && (submission.state != Submission.State.SIGNING || submission.transactionHash != null)) return 1
            val preservedState = when (submission.state) {
                Submission.State.SUBMITTED, Submission.State.REJECTED -> submission.state
                else -> newState
            }
            return updateRow(order.copy(submission = submission.copy(state = preservedState)))
        }

        override suspend fun deletePendingAttempt(metaId: Long, orderAttemptId: String) {
            if (find(metaId, orderAttemptId)?.created == null) removeOrder(metaId, orderAttemptId)
        }

        fun removeOrder(metaId: Long, orderAttemptId: String) {
            row(metaId, orderAttemptId).value = null
            history.value = rows.values.mapNotNull { it.value }
        }
    }

    private companion object {
        const val WALLET = 17L
        val REVIEW = OrderAttemptId.fromString("review")
        const val SIMULATED_ORDER_ID = "simulated0123456789abcd"
        const val ORDER_ID = "0123456789abcd"

        const val ORDER_KEY = "k1_iSKoOyjcf69wGVFavLgErQ"
        const val TX_HASH = "0x000000000000000000000000000000000000000000000000000000000000beef"
    }
}
