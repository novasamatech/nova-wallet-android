package io.novafoundation.nova.feature_wallet_impl.data.repository

import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransactionService
import io.novafoundation.nova.feature_wallet_api.domain.TransferPurpose
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_wallet_impl.data.source.EvmTrackingSource
import io.novafoundation.nova.core_db.dao.OperationDao
import io.novafoundation.nova.core_db.dao.PhishingAddressDao
import io.novafoundation.nova.core_db.model.operation.EvmTransferTrackingLocal
import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal.Status.COMPLETED
import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal.Status.FAILED
import io.novafoundation.nova.core_db.model.operation.OperationLocal
import io.novafoundation.nova.core_db.model.operation.TransferTypeLocal
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmTransferOutcome
import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_currency_api.domain.interfaces.CurrencyRepository
import io.novafoundation.nova.feature_wallet_api.data.cache.AssetCache
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.WeightedAssetTransfer
import io.novafoundation.nova.feature_wallet_api.data.source.CoinPriceRemoteDataSource
import io.novafoundation.nova.feature_wallet_api.domain.model.OriginFee
import io.novafoundation.nova.feature_wallet_api.domain.model.PendingEvmSubmission
import io.novafoundation.nova.feature_wallet_impl.data.network.phishing.PhishingApi
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.any
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.isNull
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.math.BigInteger

class WalletRepositoryEvmSubmissionTest {

    private val row = EvmTransferTrackingLocal("ethereum", "0xabcd", "sender", BigInteger.ONE, submittedAt = 1L)

    private val resolved = MutableStateFlow<EvmTransferTrackingLocal?>(null)

    private val operationDao = mock(OperationDao::class.java).apply {
        `when`(observeResolvedEvmSubmission(row.chainId, row.hash)).thenReturn(resolved)
    }

    private val phishingApi = mock(PhishingApi::class.java)

    private val accounts = mock(AccountRepository::class.java)

    private val assets = mock(AssetCache::class.java)

    private val phishingAddresses = mock(PhishingAddressDao::class.java)

    private val prices = mock(CoinPriceRemoteDataSource::class.java)

    private val chains = mock(ChainRegistry::class.java).apply { `when`(hasRegisteredEthereumApi(row.chainId)).thenReturn(true) }

    private val currencies = mock(CurrencyRepository::class.java)

    private val trackingSource = EvmTrackingSource(operations = operationDao, chainRegistry = chains)

    private val evmTransactions = mock(EvmTransactionService::class.java)

    private val repository = WalletRepositoryImpl(
        operationDao = operationDao,
        evmTracking = trackingSource,
        evmTransactions = evmTransactions,
        phishingApi = phishingApi,
        accountRepository = accounts,
        assetCache = assets,
        phishingAddressDao = phishingAddresses,
        coinPriceRemoteDataSource = prices,
        chainRegistry = chains,
        currencyRepository = currencies
    )

    private fun submission(hash: String, nonce: BigInteger): ExtrinsicSubmission.Evm {
        val submission = mock(ExtrinsicSubmission.Evm::class.java)
        `when`(submission.hash).thenReturn(hash)
        `when`(submission.nonce).thenReturn(nonce)
        return submission
    }

    @Test
    fun `reserves the actual funding amount and fee and tracks both gift recipients`() = runTest {
        val transfer = fundingTransfer()

        `when`(operationDao.reserveEvmTransfer(any() ?: row, any(OperationLocal::class.java))).thenReturn(true)
        `when`(operationDao.reserveEvmTransfer(any() ?: row, isNull())).thenReturn(true)
        trackingSource.reserve(submission("0xABCD", BigInteger.ONE), transfer, TransferPurpose.GIFT_FUNDING)
        val tracking = ArgumentCaptor.forClass(EvmTransferTrackingLocal::class.java)
        val draft = ArgumentCaptor.forClass(OperationLocal::class.java)
        verify(operationDao).reserveEvmTransfer(tracking.capture() ?: row, draft.capture())
        val funding = draft.value.type as TransferTypeLocal
        assertEquals("evm:0xabcd", draft.value.base.id)
        assertEquals(17, draft.value.base.assetId.assetId)
        assertEquals("recipient", funding.receiver)
        assertEquals(2003.toBigInteger(), funding.amount)
        assertEquals(3.toBigInteger(), funding.fee)
        assertEquals(row.hash, tracking.value.hash)
        assertEquals("recipient", tracking.value.recipient)
        assertEquals(BigInteger.ONE, tracking.value.nonce)
        assertEquals(EvmTransferTrackingLocal.Purpose.GIFT_FUNDING, tracking.value.purpose)

        trackingSource.reserve(submission("0xCAFE", BigInteger.TEN), transfer, TransferPurpose.GIFT_SPEND, signedBytes = "0x01")
        val spend = ArgumentCaptor.forClass(EvmTransferTrackingLocal::class.java)
        verify(operationDao).reserveEvmTransfer(spend.capture() ?: row, isNull())
        assertEquals("0xcafe", spend.value.hash)
        assertEquals(BigInteger.TEN, spend.value.nonce)
        assertEquals("0x01", spend.value.signedBytes)
        assertEquals("recipient", spend.value.recipient)
        assertEquals(EvmTransferTrackingLocal.Purpose.GIFT_SPEND, spend.value.purpose)
    }

    @Test
    fun `a failed history insert must never leave an unreachable funding reservation`() = runTest {
        val transfer = fundingTransfer()
        val draftFailure = IllegalStateException("draft unavailable")
        `when`(operationDao.reserveEvmTransfer(any() ?: row, any(OperationLocal::class.java))).thenThrow(draftFailure)

        val failure = runCatching {
            trackingSource.reserve(submission(row.hash, BigInteger.ONE), transfer, TransferPurpose.GIFT_FUNDING)
        }.exceptionOrNull()

        assertSame(draftFailure, failure)
        verify(operationDao, org.mockito.Mockito.never()).reserveEvmTransfer(any() ?: row, isNull())
    }

    @Test
    fun `draft mapping failure aborts before reserving an invisible standard transfer`() = runTest {
        val transfer = fundingTransfer()
        val mappingFailure = IllegalStateException("amount unavailable")
        `when`(transfer.amount).thenThrow(mappingFailure)

        val failure = runCatching {
            trackingSource.reserve(submission(row.hash, BigInteger.ONE), transfer, TransferPurpose.STANDARD)
        }.exceptionOrNull()

        assertSame(mappingFailure, failure)
        verify(operationDao, org.mockito.Mockito.never()).reserveEvmTransfer(any() ?: row, isNull())
    }

    @Test
    fun `cancelling one waiter leaves another waiter and late subscribers able to read the receipt`() = runTest {
        val closedScreen = async(start = CoroutineStart.UNDISPATCHED) { repository.awaitEvmSubmission(row.chainId, "0xABCD") }
        val activeScreen = async(start = CoroutineStart.UNDISPATCHED) { repository.awaitEvmSubmission(row.chainId, row.hash) }
        closedScreen.cancelAndJoin()
        assertFalse(activeScreen.isCompleted)

        resolved.value = row.copy(status = COMPLETED, fee = 10.toBigInteger(), blockHash = "block", blockNumber = 42.toBigInteger())

        val expected = EvmTransferOutcome.Included(successful = true, fee = 10.toBigInteger(), blockHash = "block", blockNumber = 42.toBigInteger())
        assertEquals(expected, activeScreen.await())
        assertEquals(expected, repository.awaitEvmSubmission(row.chainId, row.hash))
    }

    @Test
    fun `dropped transactions are distinct from reverted receipts`() = runTest {
        resolved.value = row.copy(nonce = BigInteger.ONE, status = FAILED, fee = BigInteger.ZERO, dropped = true)
        assertEquals(EvmTransferOutcome.Dropped(BigInteger.ONE), repository.awaitEvmSubmission(row.chainId, row.hash))

        resolved.value = row.copy(status = FAILED, fee = 3.toBigInteger(), blockHash = "block")
        assertEquals(
            EvmTransferOutcome.Included(successful = false, fee = 3.toBigInteger(), blockHash = "block", blockNumber = null),
            repository.awaitEvmSubmission(row.chainId, row.hash)
        )
    }

    @Test
    fun `pending claim preserves its recipient and distinguishes legacy unknown destinations`() = runTest {
        `when`(operationDao.pendingEvmSubmission(row.chainId, row.sender)).thenReturn(row.copy(recipient = "recipient"), row)
        assertEquals(PendingEvmSubmission(row.hash, "recipient"), repository.pendingEvmSubmission(row.chainId, row.sender))
        assertEquals(PendingEvmSubmission(row.hash, null), repository.pendingEvmSubmission(row.chainId, row.sender))
    }

    @Test
    fun `without a registered endpoint reports pending immediately and still replays a stored receipt`() = runTest {
        `when`(chains.hasRegisteredEthereumApi(row.chainId)).thenReturn(false)
        val pending = runCatching { repository.awaitEvmSubmission(row.chainId, row.hash) }.exceptionOrNull() as EvmSubmissionException.Pending
        assertEquals(row.hash, pending.hash)

        resolved.value = row.copy(status = COMPLETED, blockHash = "block")
        assertEquals(
            EvmTransferOutcome.Included(successful = true, fee = null, blockHash = "block", blockNumber = null),
            repository.awaitEvmSubmission(row.chainId, row.hash)
        )
    }

    @Test
    fun `indexed success preserves missing block metadata`() = runTest {
        resolved.value = row.copy(status = COMPLETED)
        assertEquals(
            EvmTransferOutcome.Included(successful = true, fee = null, blockHash = null, blockNumber = null),
            repository.awaitEvmSubmission(row.chainId, row.hash)
        )
    }

    private fun fundingTransfer(): WeightedAssetTransfer {
        val chain = mock(Chain::class.java).apply {
            `when`(id).thenReturn(row.chainId)
            `when`(isEthereumBased).thenReturn(true)
        }
        val asset = mock(Chain.Asset::class.java).apply {
            `when`(chainId).thenReturn(row.chainId)
            `when`(id).thenReturn(17)
            doReturn(3).`when`(this).precision
        }
        val sender = mock(MetaAccount::class.java).apply { `when`(accountIdIn(chain)).thenReturn(ByteArray(20)) }
        val submissionFee = mock(SubmissionFee::class.java).apply { `when`(displayAmount).thenReturn(3.toBigInteger()) }
        val originFee = OriginFee(submissionFee, deliveryFee = null)
        val transfer = mock(WeightedAssetTransfer::class.java)
        `when`(transfer.sender).thenReturn(sender)
        `when`(transfer.recipient).thenReturn("recipient")
        `when`(transfer.originChain).thenReturn(chain)
        `when`(transfer.originChainAsset).thenReturn(asset)
        `when`(transfer.amount).thenReturn("2.003".toBigDecimal())
        `when`(transfer.fee).thenReturn(originFee)
        return transfer
    }
}
