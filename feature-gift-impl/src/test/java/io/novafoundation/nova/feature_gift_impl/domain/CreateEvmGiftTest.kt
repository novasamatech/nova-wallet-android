package io.novafoundation.nova.feature_gift_impl.domain

import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.AssetTransfers
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.AssetTransfer
import io.novafoundation.nova.common.data.secrets.v2.ChainAccountSecrets
import io.novafoundation.nova.common.utils.Precision
import io.novafoundation.nova.common.utils.TokenSymbol
import io.novafoundation.nova.core_db.dao.GiftsDao
import io.novafoundation.nova.core_db.model.GiftLocal
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.fee.FeePaymentCurrency.Asset.Companion.toFeePaymentCurrency
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_gift_impl.data.GiftSecretsRepository
import io.novafoundation.nova.feature_gift_impl.data.RealGiftsRepository
import io.novafoundation.nova.feature_gift_impl.domain.models.CreateGiftModel
import io.novafoundation.nova.feature_gift_impl.domain.models.Gift
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSource
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.balances.AssetBalance
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.balances.model.ChainAssetBalance
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.TransactionExecution
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.WeightedAssetTransfer
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.amountInPlanks
import io.novafoundation.nova.feature_wallet_api.domain.SendUseCase
import io.novafoundation.nova.feature_wallet_api.domain.TransferPurpose
import io.novafoundation.nova.feature_wallet_api.domain.model.OriginFee
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
import io.novafoundation.nova.runtime.ethereum.gas.GasPricing
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.ext.accountIdOf
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novasama.substrate_sdk_android.encrypt.keypair.BaseKeypair
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.web3j.crypto.ECKeyPair
import org.web3j.utils.Numeric
import java.math.BigDecimal
import java.math.BigInteger

class CreateEvmGiftTest {

    private val hash = "0x1234"

    private val chain = mock(Chain::class.java).apply {
        `when`(id).thenReturn("ethereum")
        `when`(isEthereumBased).thenReturn(true)
    }

    private val asset = Chain.Asset(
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
        name = "Ethereum"
    )

    private val sender = mock(MetaAccount::class.java)

    private val seed = ByteArray(10)

    private val keypair = ECKeyPair.create(BigInteger.ONE).let {
        BaseKeypair(Numeric.toBytesPadded(it.privateKey, 32), Numeric.toBytesPadded(it.publicKey, 64))
    }

    private val giftAccountId = chain.accountIdOf(keypair.publicKey)

    private val fee = EvmFee(21_000.toBigInteger(), GasPricing.Legacy(BigInteger.ONE), SubmissionOrigin.singleOrigin(ByteArray(20)), asset)

    private val giftModel = CreateGiftModel(sender, chain, asset, BigDecimal.ONE)

    private val transfer = WeightedAssetTransfer(
        sender = sender,
        recipient = "",
        originChain = chain,
        originChainAsset = asset,
        destinationChain = chain,
        destinationChainAsset = asset,
        feePaymentCurrency = asset.toFeePaymentCurrency(),
        amount = giftModel.amount + asset.amountFromPlanks(fee.amount * BigInteger.TWO),
        transferringMaxAmount = false,
        fee = OriginFee(fee, deliveryFee = null)
    )

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val giftSecretsUseCase = mock(GiftSecretsUseCase::class.java)

    private val balances = mock(AssetBalance::class.java)

    private val assetSource = mock(AssetSource::class.java).apply { `when`(balance).thenReturn(balances) }

    private val assetSourceRegistry = mock(AssetSourceRegistry::class.java).apply { `when`(sourceFor(asset)).thenReturn(assetSource) }

    private val unusedGiftQueries = mock(GiftsDao::class.java)

    private val gifts = RecordingGiftsDao(unusedGiftQueries)

    private val repository = RealGiftsRepository(gifts)

    private val secrets = RecordingSecretsRepository()

    @Test
    fun `persists the gift and its seed before broadcast and keeps them after a timeout`() = runBlocking {
        val pending = EvmSubmissionException.Pending(hash)

        val result = fundGiftWithFailure(pending)

        assertSame(pending, result.exceptionOrNull())
        assertEquals(GiftLocal.Status.AWAITING_FUNDING, gifts.status)
        val draft = repository.getGift(1L)
        assertEquals(Gift.Status.AWAITING_FUNDING, draft.status)
        assertEquals(BigInteger.TEN.pow(18), draft.amount)
        assertEquals(transfer.amountInPlanks, draft.expectedFundingAmount)
        assertTrue(secrets.seedSaved)
    }

    @Test
    fun `keeps the gift after the awaiting screen is cancelled`() = runBlocking {
        val cancellation = CancellationException()

        val result = runCatching { fundGiftWithFailure(cancellation) }

        assertSame(cancellation, result.exceptionOrNull())
        assertEquals(GiftLocal.Status.AWAITING_FUNDING, gifts.status)
        assertTrue(secrets.seedSaved)
    }

    @Test
    fun `does not broadcast if the encrypted seed cannot be persisted`() = runBlocking {
        val writeFailure = IllegalStateException()
        secrets.writeFailure = writeFailure

        val result = fundGiftWithFailure(EvmSubmissionException.Pending(hash))

        assertSame(writeFailure, result.exceptionOrNull())
        assertNull(gifts.status)
        assertFalse(secrets.seedSaved)
    }

    @Test
    fun `reports a revert but keeps the draft and seed in case the receipt is reorganized`() = runBlocking {
        val reverted = EvmSubmissionException.Reverted(hash)
        val emptyBalance = ChainAssetBalance.fromFree(asset, BigInteger.ZERO)
        `when`(balances.queryAccountBalance(chain, asset, giftAccountId)).thenReturn(emptyBalance)

        val result = fundGiftWithFailure(reverted)

        assertSame(reverted, result.exceptionOrNull())
        assertEquals(GiftLocal.Status.AWAITING_FUNDING, gifts.status)
        assertTrue(secrets.seedSaved)
    }

    @Test
    fun `a node rejection after broadcast keeps the draft and seed`() = runBlocking {
        val rejected = EvmSubmissionException.Rejected(hash, IllegalStateException("insufficient funds"))

        val result = fundGiftWithFailure(rejected)

        assertSame(rejected, result.exceptionOrNull())
        assertEquals(GiftLocal.Status.AWAITING_FUNDING, gifts.status)
        assertTrue(secrets.seedSaved)
    }

    @Test
    fun `a reverted funding transaction cannot discard the seed for a partially funded address`() = runBlocking {
        val partialBalance = ChainAssetBalance.fromFree(asset, BigInteger.ONE)
        `when`(balances.queryAccountBalance(chain, asset, giftAccountId)).thenReturn(partialBalance)

        val result = fundGiftWithFailure(EvmSubmissionException.Reverted(hash))

        assertTrue(result.exceptionOrNull() is EvmSubmissionException.Pending)
        assertEquals(GiftLocal.Status.AWAITING_FUNDING, gifts.status)
        assertTrue(secrets.seedSaved)
    }

    @Test
    fun `a revert with an unavailable balance keeps the draft and the original seed`() = runBlocking {
        `when`(balances.queryAccountBalance(chain, asset, giftAccountId)).thenThrow(IllegalStateException())

        val result = fundGiftWithFailure(EvmSubmissionException.Reverted(hash))

        assertTrue(result.exceptionOrNull() is EvmSubmissionException.Pending)
        assertEquals(GiftLocal.Status.AWAITING_FUNDING, gifts.status)
        assertTrue(secrets.seedSaved)
    }

    @Test
    fun `keeps a partial replacement hidden and retains the seed even when only one wei of the reserve is missing`() = runBlocking {
        val nominal = BigInteger.TEN.pow(18)
        for (amount in listOf(BigInteger.ONE, nominal, transfer.amountInPlanks - BigInteger.ONE)) {
            val onChainBalance = ChainAssetBalance.fromFree(asset, amount)
            `when`(balances.queryAccountBalance(chain, asset, giftAccountId)).thenReturn(onChainBalance)

            val result = fundGiftWithFailure(EvmSubmissionException.Dropped(hash))

            assertTrue(result.exceptionOrNull() is EvmSubmissionException.Pending)
            assertEquals(GiftLocal.Status.AWAITING_FUNDING, gifts.status)
            assertTrue(secrets.seedSaved)
        }
    }

    @Test
    fun `makes a replacement visible when the full gift and claim reserve arrive`() = runBlocking {
        val onChainBalance = ChainAssetBalance.fromFree(asset, transfer.amountInPlanks)
        `when`(balances.queryAccountBalance(chain, asset, giftAccountId)).thenReturn(onChainBalance)

        val result = fundGiftWithFailure(EvmSubmissionException.Dropped(hash))

        assertEquals(1L, (result.getOrThrow() as GiftSubmission.Completed).value)
        assertEquals(GiftLocal.Status.PENDING, gifts.status)
        assertTrue(secrets.seedSaved)
    }

    @Test
    fun `keeps a gift pending when the balance check after replacement fails`() = runBlocking {
        `when`(balances.queryAccountBalance(chain, asset, giftAccountId)).thenThrow(IllegalStateException())

        val result = fundGiftWithFailure(EvmSubmissionException.Dropped(hash))

        assertTrue(result.exceptionOrNull() is EvmSubmissionException.Pending)
        assertEquals(GiftLocal.Status.AWAITING_FUNDING, gifts.status)
        assertTrue(secrets.seedSaved)
    }

    @Test
    fun `keeps a replaced gift hidden when a node still reports zero`() = runBlocking {
        val onChainBalance = ChainAssetBalance.fromFree(asset, BigInteger.ZERO)
        `when`(balances.queryAccountBalance(chain, asset, giftAccountId)).thenReturn(onChainBalance)
        val dropped = EvmSubmissionException.Dropped(hash)

        val result = fundGiftWithFailure(dropped)

        assertTrue(result.exceptionOrNull() is EvmSubmissionException.Pending)
        assertEquals(GiftLocal.Status.AWAITING_FUNDING, gifts.status)
        assertTrue(secrets.seedSaved)
    }

    @Test
    fun `failed draft write does not broadcast and removes its seed`() = runBlocking {
        val failure = IllegalStateException("Room storage full")
        gifts.insertFailure = failure

        assertSame(failure, fundGiftWithFailure(EvmSubmissionException.Pending(hash)).exceptionOrNull())
        assertFalse(secrets.seedSaved)
        assertNull(gifts.status)
    }

    @Test
    fun `cancelled draft write removes the unused seed and propagates cancellation`() = runBlocking {
        val cancellation = CancellationException()
        gifts.insertFailure = cancellation

        val result = runCatching { fundGiftWithFailure(EvmSubmissionException.Pending(hash)) }

        assertSame(cancellation, result.exceptionOrNull())
        assertFalse(secrets.seedSaved)
        assertNull(gifts.status)
    }

    @Test
    fun `a late storage failure after observing funding keeps the seed and blocks repeat payment`() = runBlocking {
        gifts.updateFailure = IllegalStateException("Storage unavailable")
        val onChainBalance = ChainAssetBalance.fromFree(asset, transfer.amountInPlanks + BigInteger.ONE)
        `when`(balances.queryAccountBalance(chain, asset, giftAccountId)).thenReturn(onChainBalance)

        assertTrue(fundGiftWithFailure(EvmSubmissionException.Dropped(hash)).exceptionOrNull() is EvmSubmissionException.Pending)
        assertEquals(GiftLocal.Status.AWAITING_FUNDING, gifts.status)
        assertTrue(secrets.seedSaved)
    }

    @Test
    fun `a new account that requires more gas than reviewed cannot be funded`() = runBlocking {
        val result = fundGiftWithFailure(AssertionError(), fee.copy(gasLimit = 207_391.toBigInteger()))

        assertEquals(GiftSubmission.Reason.FEE_CHANGED, (result.getOrThrow() as GiftSubmission.ReviewRequired).failure.reason)
        assertNull(gifts.status)
        assertFalse(secrets.seedSaved)
    }

    private suspend fun CoroutineScope.fundGiftWithFailure(error: Throwable, required: EvmFee = fee): Result<GiftSubmission<GiftId>> {
        val senderId = ByteArray(20)
        `when`(sender.accountIdIn(chain)).thenReturn(senderId)
        `when`(balances.queryAccountBalance(chain, asset, senderId)).thenReturn(ChainAssetBalance.fromFree(asset, transfer.amountInPlanks + fee.amount))
        val transfers = object : AssetTransfers by mock(AssetTransfers::class.java) {
            override suspend fun calculateFeeForSubmission(transfer: AssetTransfer, coroutineScope: CoroutineScope): EvmFee {
                assertEquals(chain.addressOf(giftAccountId), transfer.recipient)
                return required
            }
        }
        `when`(assetSource.transfers).thenReturn(transfers)
        `when`(chainRegistry.getChain(chain.id)).thenReturn(chain)
        `when`(giftSecretsUseCase.createRandomGiftSeed()).thenReturn(seed)
        `when`(giftSecretsUseCase.createGiftSecrets(chain, seed)).thenReturn(ChainAccountSecrets(keypair))

        val unusedSendMethods = mock(SendUseCase::class.java)
        val submitter = object : SendUseCase by unusedSendMethods {
            override suspend fun performOnChainTransferAndAwaitExecution(
                transfer: WeightedAssetTransfer,
                fee: SubmissionFee,
                coroutineScope: CoroutineScope,
                purpose: TransferPurpose
            ): Result<TransactionExecution> {
                assertEquals(TransferPurpose.GIFT_FUNDING, purpose)
                assertEquals(this@CreateEvmGiftTest.transfer.amount, transfer.amount)
                assertEquals(chain.addressOf(giftAccountId), transfer.recipient)
                assertEquals(GiftLocal.Status.AWAITING_FUNDING, gifts.status)
                assertTrue(secrets.seedSaved)
                return Result.failure(error)
            }
        }

        val interactor = RealCreateGiftInteractor(
            assetSourceRegistry = assetSourceRegistry,
            chainRegistry = chainRegistry,
            giftSecretsRepository = secrets,
            giftsRepository = repository,
            sendUseCase = submitter,
            giftSecretsUseCase = giftSecretsUseCase
        )
        return interactor.createAndSaveGift(giftModel, transfer, fee, this)
    }

    private class RecordingGiftsDao(unusedMethods: GiftsDao) : GiftsDao by unusedMethods {

        var insertFailure: Exception? = null

        var updateFailure: Exception? = null

        private var draft: GiftLocal? = null

        var status: GiftLocal.Status? = null
            private set

        override suspend fun createNewGift(giftLocal: GiftLocal): Long {
            insertFailure?.let { throw it }
            draft = giftLocal
            status = giftLocal.status
            return 1L
        }

        override suspend fun getGiftById(id: Long): GiftLocal {
            return requireNotNull(draft)
        }

        override suspend fun updateGiftState(id: Long, expected: GiftLocal.Status, updated: GiftLocal.Status): Int {
            updateFailure?.let { throw it }
            assertEquals(expected, status)
            status = updated
            return 1
        }

        override suspend fun deleteGiftWithStatus(id: Long, status: GiftLocal.Status): Int {
            assertEquals(status, this.status)
            this.status = null
            draft = null
            return 1
        }
    }

    private class RecordingSecretsRepository : GiftSecretsRepository {

        var seedSaved = false
            private set

        var writeFailure: Throwable? = null

        override suspend fun putGiftAccountSeed(accountId: ByteArray, seed: ByteArray) {
            writeFailure?.let { throw it }
            seedSaved = true
        }

        override suspend fun getGiftAccountSeed(accountId: ByteArray): ByteArray? = error("This path does not read the seed")

        override suspend fun removeGiftAccountSeed(accountId: ByteArray) {
            seedSaved = false
        }
    }
}
