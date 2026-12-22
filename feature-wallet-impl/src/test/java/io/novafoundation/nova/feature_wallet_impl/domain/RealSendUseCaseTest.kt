package io.novafoundation.nova.feature_wallet_impl.domain

import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmissionCallbacks
import io.novafoundation.nova.feature_account_api.data.extrinsic.SubmissionOrigin
import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import io.novafoundation.nova.feature_account_api.data.signer.CallExecutionType
import io.novafoundation.nova.feature_account_api.data.signer.SubmissionHierarchy
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSource
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.AssetTransfers
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.WeightedAssetTransfer
import io.novafoundation.nova.feature_wallet_api.domain.TransferSubmissionMode
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.WalletRepository
import io.novafoundation.nova.feature_wallet_impl.domain.evm.EvmTransferSubmission
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

class RealSendUseCaseTest {

    @Test
    fun `journaled transfer returns the node receipt when wallet history cannot be written`() = runBlocking {
        val chain = mock(Chain::class.java)
        val asset = mock(Chain.Asset::class.java)
        val wallet = mock(MetaAccount::class.java)
        val registry = mock(AssetSourceRegistry::class.java)
        val source = mock(AssetSource::class.java)
        val walletRepository = mock(WalletRepository::class.java)
        val transfer = mock(WeightedAssetTransfer::class.java)
        val fee = mock(SubmissionFee::class.java)
        val receipt = ExtrinsicSubmission.Substrate(
            hash = "0xf0",
            submissionOrigin = SubmissionOrigin.singleOrigin(byteArrayOf(1)),
            callExecutionType = CallExecutionType.IMMEDIATE,
            submissionHierarchy = SubmissionHierarchy(wallet, CallExecutionType.IMMEDIATE),
        )
        val unusedTransfers = mock(AssetTransfers::class.java)
        val transfers = object : AssetTransfers by unusedTransfers {
            override suspend fun performTransfer(
                transfer: WeightedAssetTransfer,
                coroutineScope: CoroutineScope,
                submissionCallbacks: ExtrinsicSubmissionCallbacks?,
            ): Result<ExtrinsicSubmission> {
                submissionCallbacks?.onBeforeBroadcast(receipt)
                return Result.success(receipt)
            }
        }
        `when`(transfer.originChain).thenReturn(chain)
        `when`(transfer.destinationChain).thenReturn(chain)
        `when`(transfer.originChainAsset).thenReturn(asset)
        `when`(registry.sourceFor(asset)).thenReturn(source)
        `when`(source.transfers).thenReturn(transfers)
        val historyFailure = IllegalStateException("History write failed")
        `when`(walletRepository.insertPendingTransfer(receipt.hash, transfer, fee)).thenThrow(historyFailure)
        val evmTransferSubmission = mock(EvmTransferSubmission::class.java)
        val sender = RealSendUseCase(
            walletRepository = walletRepository,
            assetSourceRegistry = registry,
            evmTransferSubmission = evmTransferSubmission,
        )
        var journaledHash: String? = null

        val mode = TransferSubmissionMode.RecordedBeforeBroadcast { signed -> journaledHash = signed.hash }
        val submitted = sender.performOnChainTransfer(transfer, fee, this, mode)

        assertEquals(receipt.hash, journaledHash)
        assertSame(receipt, submitted.getOrThrow())
        val ordinaryFailure = runCatching { sender.performOnChainTransfer(transfer, fee, this) }.exceptionOrNull()
        assertEquals(historyFailure.javaClass, ordinaryFailure?.javaClass)
        assertEquals(historyFailure.message, ordinaryFailure?.message)
    }
}
