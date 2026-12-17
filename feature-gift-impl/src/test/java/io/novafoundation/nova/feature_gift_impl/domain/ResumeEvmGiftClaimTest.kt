package io.novafoundation.nova.feature_gift_impl.domain

import io.novafoundation.nova.common.data.secrets.v2.SecretStoreV2
import io.novafoundation.nova.feature_account_api.data.ethereum.transaction.EvmSubmissionException
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.interfaces.CreateGiftMetaAccountUseCase
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_gift_impl.domain.models.ClaimableGift
import io.novafoundation.nova.feature_gift_impl.domain.models.GiftAmountWithFee
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.domain.SendUseCase
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.WalletRepository
import io.novafoundation.nova.feature_wallet_api.domain.model.PendingEvmSubmission
import io.novafoundation.nova.runtime.ext.addressOf
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import java.math.BigDecimal

class ResumeEvmGiftClaimTest {

    private val chain = mock(Chain::class.java).apply {
        `when`(id).thenReturn("ethereum")
        `when`(isEthereumBased).thenReturn(true)
    }

    private val giftAccount = ByteArray(20) { 1 }

    private val recipientAccount = ByteArray(20) { 2 }

    private val asset = mock(Chain.Asset::class.java).apply { `when`(type).thenReturn(Chain.Asset.Type.EvmNative) }

    private val gift = mock(ClaimableGift::class.java).apply {
        `when`(chain).thenReturn(this@ResumeEvmGiftClaimTest.chain)
        `when`(accountId).thenReturn(giftAccount)
        `when`(chainAsset).thenReturn(asset)
    }

    private val recipient = mock(MetaAccount::class.java).apply {
        `when`(accountIdIn(chain)).thenReturn(recipientAccount)
    }

    private val temporaryWallet = mock(MetaAccount::class.java)

    private val fee = mock(EvmFee::class.java)

    private val quote = GiftAmountWithFee(amount = BigDecimal.ZERO, fee = fee)

    private val repository = mock(WalletRepository::class.java)

    private val unusedSend = mock(SendUseCase::class.java)

    private val assetSources = mock(AssetSourceRegistry::class.java)

    private val secretStore = mock(SecretStoreV2::class.java)

    private val giftSecrets = mock(GiftSecretsUseCase::class.java)

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val createWallet = mock(CreateGiftMetaAccountUseCase::class.java)

    private val accounts = mock(AccountRepository::class.java)

    private val hash = "0x1234"

    private suspend fun storePendingClaim(destination: ByteArray) {
        val saved = PendingEvmSubmission(hash = hash, recipient = chain.addressOf(destination))
        `when`(repository.pendingEvmSubmission(chain.id, chain.addressOf(giftAccount))).thenReturn(saved)
    }

    private fun interactor(await: suspend () -> Result<Unit>): RealClaimGiftInteractor {
        val send = object : SendUseCase by unusedSend {
            override suspend fun awaitEvmSubmission(chain: Chain, hash: String): Result<Unit> {
                assertEquals(this@ResumeEvmGiftClaimTest.chain, chain)
                assertEquals(this@ResumeEvmGiftClaimTest.hash, hash)
                return await()
            }
        }
        return RealClaimGiftInteractor(
            giftSecretsUseCase = giftSecrets,
            chainRegistry = chainRegistry,
            assetSourceRegistry = assetSources,
            sendUseCase = send,
            walletRepository = repository,
            createGiftMetaAccountUseCase = createWallet,
            secretStoreV2 = secretStore,
            accountRepository = accounts
        )
    }

    @Test
    fun `a pending tracked claim reports its original hash without signing again`() = runBlocking {
        storePendingClaim(recipientAccount)
        val interactor = interactor { Result.failure(EvmSubmissionException.Pending(hash)) }

        val recovered = claim(interactor).exceptionOrNull() as EvmSubmissionException.Pending
        assertEquals(hash, recovered.hash)
        verifyNoInteractions(unusedSend, secretStore, assetSources)
    }

    @Test
    fun `reopening a pending claim cannot attribute it to a different recipient`() = runBlocking {
        val otherRecipient = ByteArray(20) { 3 }
        storePendingClaim(otherRecipient)
        val interactor = interactor { error("The selected wallet does not match the original recipient") }

        assertTrue(claim(interactor).exceptionOrNull() is EvmSubmissionException.Pending)
        verifyNoInteractions(unusedSend, secretStore, assetSources)
    }

    @Test
    fun `reopening a pending reclaim confirms the original recipient without signing again`() = runBlocking {
        storePendingClaim(recipientAccount)
        val interactor = interactor { Result.success(Unit) }

        assertTrue(claim(interactor).isSuccess)
        verifyNoInteractions(unusedSend, secretStore, assetSources)
    }

    @Test
    fun `a simultaneous claim cannot sign again and cancelling a wait releases the gift`() = runBlocking {
        storePendingClaim(recipientAccount)
        val started = CompletableDeferred<Unit>()
        val receipt = CompletableDeferred<Unit>()
        val interactor = interactor {
            started.complete(Unit)
            receipt.await()
            Result.success(Unit)
        }
        val first = async { claim(interactor) }
        withTimeout(5_000) { started.await() }

        assertTrue(claim(interactor).exceptionOrNull() is GiftClaimInProgress)
        first.cancelAndJoin()

        receipt.complete(Unit)
        assertTrue(claim(interactor).isSuccess)
        verifyNoInteractions(unusedSend, secretStore, assetSources)
    }

    @Test
    fun `a spend discovered after a fresh quote only waits for the original receipt`() = runBlocking {
        storePendingClaim(recipientAccount)
        val interactor = interactor { Result.success(Unit) }
        val prepared = PreparedGiftClaim.Quoted(amountWithFee = quote, giftMetaAccount = temporaryWallet)

        val result = interactor.claimGift(gift, prepared, recipient, this)

        assertTrue(result.isSuccess)
        verifyNoInteractions(unusedSend, secretStore, assetSources)
    }

    @Test
    fun `a recorded failure never triggers a fresh submission from a pending claim`() = runBlocking {
        storePendingClaim(recipientAccount)
        val failure = EvmSubmissionException.Reverted(hash)
        val interactor = interactor { Result.failure(failure) }

        assertEquals(failure, claim(interactor).exceptionOrNull())
        verifyNoInteractions(unusedSend, secretStore, assetSources, createWallet)
    }

    @Test
    fun `a deep link with a pending spend opens without a new balance or fee query`() = runBlocking {
        storePendingClaim(recipientAccount)
        val interactor = interactor { error("Opening the screen should not broadcast") }

        assertTrue(!interactor.isGiftAlreadyClaimed(gift))
        assertTrue(interactor.prepareClaim(gift, this) is PreparedGiftClaim.Pending)

        verifyNoInteractions(unusedSend, secretStore, assetSources, createWallet)
    }

    private suspend fun CoroutineScope.claim(interactor: RealClaimGiftInteractor): Result<Unit> {
        val prepared = interactor.prepareClaim(gift, this)
        assertTrue(prepared is PreparedGiftClaim.Pending)
        return interactor.claimGift(gift, prepared, recipient, this)
    }
}
