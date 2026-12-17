package io.novafoundation.nova.feature_wallet_impl.data.network.blockchain.assets.transfers

import io.novafoundation.nova.feature_wallet_api.domain.TransferPurpose
import io.novafoundation.nova.common.utils.Precision
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.core_db.dao.OperationDao
import io.novafoundation.nova.core_db.model.operation.EvmTransferTrackingLocal
import io.novafoundation.nova.core_db.model.operation.OperationLocal
import io.novafoundation.nova.core_db.model.operation.TransferTypeLocal
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransactionBuilding
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransactionService
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransferOutcome
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.SignedEvmTransaction
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.TransactionOrigin
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.fee.FeePaymentCurrency.Asset.Companion.toFeePaymentCurrency
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_account_api.data.model.Fee
import io.novafoundation.nova.feature_account_api.data.signer.CallExecutionType
import io.novafoundation.nova.feature_account_api.data.signer.SubmissionHierarchy
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSource
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.TransactionExecution
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.WeightedAssetTransfer
import io.novafoundation.nova.feature_wallet_api.domain.EvmSubmissionCallbacks
import io.novafoundation.nova.feature_wallet_api.domain.TransferSubmissionMode
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.WalletRepository
import io.novafoundation.nova.feature_wallet_api.domain.model.OriginFee
import io.novafoundation.nova.feature_wallet_impl.data.network.blockchain.assets.transfers.evmErc20.EvmErc20AssetTransfers
import io.novafoundation.nova.feature_wallet_impl.data.network.blockchain.assets.transfers.evmNative.EvmNativeAssetTransfers
import io.novafoundation.nova.feature_wallet_impl.data.source.EvmTrackingSource
import io.novafoundation.nova.feature_wallet_impl.domain.RealSendUseCase
import io.novafoundation.nova.feature_wallet_impl.domain.evm.EvmTransferSubmission
import io.novafoundation.nova.feature_wallet_impl.domain.evm.FreshEvmSubmissions
import io.novafoundation.nova.runtime.ethereum.contract.erc20.Erc20Standard
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.ethereum.transaction.builder.RealEvmTransactionBuilder
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.eq
import io.novafoundation.nova.test_shared.whenever
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import org.web3j.utils.Numeric
import java.math.BigDecimal
import java.math.BigInteger

@RunWith(Parameterized::class)
class EvmAssetTransfersTest(private val erc20: Boolean) {

    companion object {

        @JvmStatic
        @Parameterized.Parameters(name = "ERC20={0}")
        fun assets() = listOf(false, true)
    }

    private val chain = mock(Chain::class.java).apply {
        whenever(id).thenReturn("ethereum")
        whenever(isEthereumBased).thenReturn(true)
    }

    private val sender = mock(MetaAccount::class.java)

    private val recipient = "0x" + "22".repeat(20)

    private val contract = "0x" + "33".repeat(20)

    private val native = Chain.Asset(
        icon = null,
        id = 0,
        priceId = null,
        chainId = chain.id,
        symbol = TokenSymbol("ETH"),
        precision = Precision(18),
        buyProviders = emptyMap(),
        sellProviders = emptyMap(),
        staking = emptyList(),
        type = Chain.Asset.Type.EvmNative,
        source = Chain.Asset.Source.DEFAULT,
        name = "Ether"
    )

    private val asset = if (erc20) {
        native.copy(id = 1, symbol = TokenSymbol("USDC"), precision = Precision(6), type = Chain.Asset.Type.EvmErc20(contract))
    } else {
        native
    }

    private val origin = SubmissionOrigin.singleOrigin(ByteArray(20) { 1 })

    private val fee = EvmFee(45_000.toBigInteger(), GasPricing.Legacy(BigInteger.TEN), origin, native)

    private val transfer = WeightedAssetTransfer(
        sender = sender,
        recipient = recipient,
        originChain = chain,
        originChainAsset = asset,
        destinationChain = chain,
        destinationChainAsset = asset,
        feePaymentCurrency = native.toFeePaymentCurrency(),
        amount = BigDecimal("1.25"),
        transferringMaxAmount = false,
        fee = OriginFee(fee, deliveryFee = null)
    )

    private val hierarchy = SubmissionHierarchy(sender, CallExecutionType.IMMEDIATE)

    private val submission = ExtrinsicSubmission.Evm(
        hash = "0x1234",
        submissionOrigin = origin,
        submissionHierarchy = hierarchy,
        nonce = BigInteger.ONE
    )

    private var broadcastSigned: suspend () -> Unit = { error("Only the submission coordinator can broadcast") }

    private val signed = SignedEvmTransaction(
        submission = submission,
        broadcast = { broadcastSigned() }
    )

    private val expectedGasLimit = if (erc20) 200_000.toBigInteger() else 21_000.toBigInteger()

    private val fallbackGasLimits = mutableListOf<BigInteger?>()

    private val unusedServiceMethods = mock(EvmTransactionService::class.java)

    private val service = object : EvmTransactionService by unusedServiceMethods {
        override suspend fun calculateFee(
            chainId: String,
            origin: TransactionOrigin,
            fallbackGasLimit: BigInteger?,
            building: EvmTransactionBuilding
        ): Fee {
            fallbackGasLimits += fallbackGasLimit
            assertTransaction(chainId, origin, building)
            return fee
        }

        override suspend fun signTransaction(
            chainId: String,
            presetFee: Fee?,
            origin: TransactionOrigin,
            fallbackGasLimit: BigInteger,
            building: EvmTransactionBuilding
        ): Result<SignedEvmTransaction> {
            assertSame(fee, presetFee)
            assertEquals(expectedGasLimit, fallbackGasLimit)
            assertTransaction(chainId, origin, building)
            return Result.success(signed)
        }
    }

    private val tracked = mock(EvmTransferSubmission::class.java)

    private val sources = mock(AssetSourceRegistry::class.java)

    private val standard = Erc20Standard()

    private val transfers = transferSource(tracked)

    private val operations = mock(OperationDao::class.java)

    private val steps = mutableListOf<String>()

    private fun transferSource(tracked: EvmTransferSubmission) = if (erc20) {
        EvmErc20AssetTransfers(service, tracked, standard, sources)
    } else {
        EvmNativeAssetTransfers(service, tracked, sources)
    }

    @Test
    fun `submission estimates the same transfer without a fallback gas limit`() = runBlocking {
        assertSame(fee, transfers.calculateFee(transfer, this))
        assertSame(fee, transfers.calculateFeeForSubmission(transfer, this))
        assertEquals(listOf(expectedGasLimit, null), fallbackGasLimits)
        verifyNoInteractions(tracked)
    }

    @Test
    fun `ordinary send records history and returns the hash immediately`() = runBlocking {
        whenever(tracked.submit(signed, transfer, TransferPurpose.STANDARD)).thenReturn(Result.success(submission))

        assertSame(submission, transfers.performTransfer(transfer, this).getOrThrow())
        verify(tracked).submit(signed, transfer, TransferPurpose.STANDARD)
        verifyNoMoreInteractions(tracked)
    }

    @Test
    fun `ordinary wallet send leaves the pending history entry to the EVM tracker`() = runBlocking {
        val source = mock(AssetSource::class.java)
        val walletRepository = mock(WalletRepository::class.java)
        whenever(sources.sourceFor(asset)).thenReturn(source)
        whenever(source.transfers).thenReturn(transfers)
        whenever(tracked.submit(signed, transfer, TransferPurpose.STANDARD)).thenReturn(Result.success(submission))
        val sendUseCase = RealSendUseCase(
            walletRepository = walletRepository,
            assetSourceRegistry = sources,
            evmTransferSubmission = tracked,
        )

        assertSame(submission, sendUseCase.performOnChainTransfer(transfer, fee, this).getOrThrow())
        verify(tracked).submit(signed, transfer, TransferPurpose.STANDARD)
        verifyNoInteractions(walletRepository)
    }

    @Test
    fun `the signed deposit and history are reserved together before broadcast`() = runBlocking {
        val sendUseCase = depositSender()
        val mode = TransferSubmissionMode.RecordedBeforeBroadcast { signed ->
            assertSame(submission, signed)
            steps += "order"
        }
        broadcastSigned = { steps += "broadcast" }

        assertSame(submission, sendUseCase.performOnChainTransfer(transfer, fee, this, mode).getOrThrow())
        assertEquals(listOf("reserve", "order", "commit", "broadcast"), steps)
    }

    @Test
    fun `order write failure prevents broadcast`() = runBlocking {
        val sendUseCase = depositSender()
        val failure = IllegalStateException("Order is closed")
        val mode = TransferSubmissionMode.RecordedBeforeBroadcast { throw failure }
        broadcastSigned = { steps += "unexpected broadcast" }

        assertSame(failure, sendUseCase.performOnChainTransfer(transfer, fee, this, mode).exceptionOrNull())
        assertEquals(listOf("reserve"), steps)
    }

    @Test
    fun `a definitive rejection updates the order in the same transaction as releasing the hash`() = runBlocking {
        val sendUseCase = depositSender()
        val rejection = EvmSubmissionException.Rejected(submission.hash, IllegalStateException("invalid sender"))
        broadcastSigned = {
            steps += "broadcast"
            throw rejection
        }
        val callbacks = object : EvmSubmissionCallbacks {
            override suspend fun onBeforeBroadcast(submission: ExtrinsicSubmission) {
                steps += "order"
            }

            override suspend fun onRejected(submission: ExtrinsicSubmission.Evm) {
                assertSame(this@EvmAssetTransfersTest.submission, submission)
                steps += "rejected"
            }
        }
        val mode = TransferSubmissionMode.RecordedBeforeBroadcast(callbacks)
        whenever(operations.discardRejectedEvmSubmission(eq(chain.id), eq(submission.hash), any())).thenAnswer { invocation ->
            steps += "release"
            val recordRejection = invocation.getArgument<suspend () -> Unit>(2)
            runBlocking { recordRejection() }
            steps += "commit"
            true
        }

        val result = sendUseCase.performOnChainTransfer(transfer, fee, this, mode)
        assertTrue(result.exceptionOrNull() is EvmSubmissionException.Rejected)
        assertEquals(listOf("reserve", "order", "commit", "broadcast", "release", "rejected", "commit"), steps)
    }

    @Test
    fun `gift creation records history and waits for inclusion`() = runBlocking {
        assertGiftSubmission(purpose = TransferPurpose.GIFT_FUNDING)
    }

    @Test
    fun `claim and reclaim wait without adding an outgoing history row`() = runBlocking {
        assertGiftSubmission(purpose = TransferPurpose.GIFT_SPEND)
    }

    private suspend fun CoroutineScope.assertGiftSubmission(purpose: TransferPurpose) {
        val inclusion = EvmTransferOutcome.Included(successful = true, fee = BigInteger.TEN, blockHash = "0xba", blockNumber = BigInteger.ONE)
        whenever(tracked.submit(signed, transfer, purpose)).thenReturn(Result.success(submission))
        whenever(tracked.awaitInclusion(chain, submission.hash)).thenReturn(Result.success(inclusion))

        val result = transfers.performTransferAndAwaitExecution(transfer, this, purpose).getOrThrow() as TransactionExecution.Ethereum
        assertEquals(submission.hash, result.ethereumTransactionExecution.extrinsicHash)
        assertEquals(inclusion.blockHash, result.ethereumTransactionExecution.blockHash)
        assertSame(hierarchy, result.ethereumTransactionExecution.submissionHierarchy)
        verify(tracked).submit(signed, transfer, purpose)
        verify(tracked).awaitInclusion(chain, submission.hash)
        verifyNoMoreInteractions(tracked)
    }

    private suspend fun depositSender(): RealSendUseCase {
        val source = mock(AssetSource::class.java)
        val walletRepository = mock(WalletRepository::class.java)
        val registry = mock(ChainRegistry::class.java)
        val tracking = EvmTrackingSource(operations = operations, chainRegistry = registry)
        val fresh = FreshEvmSubmissions()
        val coordinator = EvmTransferSubmission(walletRepository = walletRepository, tracking = tracking, freshSubmissions = fresh)
        val depositTransfers = transferSource(coordinator)
        whenever(sender.accountIdIn(chain)).thenReturn(origin.executingAccount)
        whenever(sources.sourceFor(asset)).thenReturn(source)
        whenever(source.transfers).thenReturn(depositTransfers)
        whenever(operations.reserveEvmDeposit(any(), any(), any())).thenAnswer { invocation ->
            val row = invocation.getArgument<EvmTransferTrackingLocal>(0)
            val draft = invocation.getArgument<OperationLocal>(1)
            val recordSignedHash = invocation.getArgument<suspend () -> Unit>(2)
            assertEquals(EvmTransferTrackingLocal.Purpose.SWAP_DEPOSIT, row.purpose)
            assertEquals(submission.hash, row.hash)
            assertEquals(submission.nonce, row.nonce)
            assertEquals(row.hash, draft.base.hash)
            assertEquals(asset.id, draft.base.assetId.assetId)
            val history = draft.type as TransferTypeLocal
            assertEquals(transfer.amountPlanks, history.amount)
            assertEquals(recipient, history.receiver)
            assertEquals(fee.displayAmount, history.fee)
            steps += "reserve"
            runBlocking { recordSignedHash() }
            steps += "commit"
            true
        }
        return RealSendUseCase(walletRepository = walletRepository, assetSourceRegistry = sources, evmTransferSubmission = coordinator)
    }

    private fun assertTransaction(chainId: String, origin: TransactionOrigin, building: EvmTransactionBuilding) {
        assertEquals(chain.id, chainId)
        assertSame(sender, (origin as TransactionOrigin.Wallet).metaAccount)
        val builder = RealEvmTransactionBuilder().apply(building)
        val transaction = builder.buildForSign(1L, BigInteger.ONE, fee.gasPricing, fee.gasLimit)
        assertEquals(fee.gasLimit, transaction.gasLimit)

        if (erc20) {
            val destinationWord = Numeric.cleanHexPrefix(recipient).padStart(64, '0')
            val amountWord = 1_250_000.toString(16).padStart(64, '0')
            assertEquals(contract, transaction.to)
            assertEquals(BigInteger.ZERO, transaction.value)
            assertEquals("a9059cbb" + destinationWord + amountWord, Numeric.cleanHexPrefix(transaction.data))
        } else {
            assertEquals(recipient, transaction.to)
            assertEquals(BigInteger("1250000000000000000"), transaction.value)
            assertEquals("", Numeric.cleanHexPrefix(transaction.data))
        }
    }
}
