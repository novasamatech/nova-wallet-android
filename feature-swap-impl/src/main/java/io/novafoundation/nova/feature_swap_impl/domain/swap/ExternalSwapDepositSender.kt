package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.runtime.ethereum.EvmRpcException
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmission
import io.novafoundation.nova.feature_account_api.data.model.EvmFee
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.usesEvmTransfers
import io.novafoundation.nova.feature_wallet_api.domain.EvmSubmissionCallbacks
import io.novafoundation.nova.common.base.errors.SigningCancelledException
import io.novafoundation.nova.feature_account_api.data.fee.FeePaymentCurrency.Asset.Companion.toFeePaymentCurrency
import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import io.novafoundation.nova.feature_account_api.data.signer.SignerProvider
import io.novafoundation.nova.feature_account_api.data.signer.isImmediate
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_account_api.domain.model.requireAccountIdIn
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.tranfers.WeightedAssetTransfer
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import io.novafoundation.nova.feature_wallet_api.domain.SendUseCase
import io.novafoundation.nova.feature_wallet_api.domain.TransferSubmissionMode
import io.novafoundation.nova.feature_wallet_api.domain.model.OriginFee
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
import io.novafoundation.nova.runtime.ext.isValidAddress
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novasama.substrate_sdk_android.wsrpc.exception.RpcException
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.coroutineScope

class DelayedSwapDepositException : IllegalStateException("An external swap deposit requires immediate execution")

class ExternalSwapDepositSender @Inject constructor(
    private val sendUseCase: SendUseCase,
    private val signerProvider: SignerProvider,
    private val depositValidation: EvmDepositValidation,
) {

    @Throws(DelayedSwapDepositException::class)
    suspend fun requireImmediate(wallet: MetaAccount) {
        if (!signerProvider.rootSignerFor(wallet).callExecutionType().isImmediate()) throw DelayedSwapDepositException()
    }

    @Throws(DelayedSwapDepositException::class, SigningCancelledException::class, RpcException::class, EvmRpcException::class, IOException::class)
    suspend fun submit(
        wallet: MetaAccount,
        chain: Chain,
        asset: Chain.Asset,
        depositAddress: String,
        amount: Balance,
        fee: SubmissionFee,
        onDepositRejected: suspend (String) -> Unit,
        beforeBroadcast: suspend (String) -> Unit,
    ): String = coroutineScope {
        require(asset.chainId == chain.id && fee.asset.chainId == chain.id)
        require(amount > Balance.ZERO && chain.isValidAddress(depositAddress))
        require(fee.submissionOrigin.executingAccount.contentEquals(wallet.requireAccountIdIn(chain)))
        requireImmediate(wallet)

        val transfer = WeightedAssetTransfer(
            sender = wallet,
            recipient = depositAddress,
            originChain = chain,
            originChainAsset = asset,
            destinationChain = chain,
            destinationChainAsset = asset,
            feePaymentCurrency = fee.asset.toFeePaymentCurrency(),
            amount = asset.amountFromPlanks(amount),
            transferringMaxAmount = false,
            fee = OriginFee(submissionFee = fee, deliveryFee = null),
        )
        val evm = asset.usesEvmTransfers()
        if (evm) {
            require(fee is EvmFee)
            check(depositValidation.canSubmit(transfer, fee)) { "The EVM deposit requires another review" }
        }

        val callbacks = object : EvmSubmissionCallbacks {

            override suspend fun onBeforeBroadcast(submission: ExtrinsicSubmission) {
                if (!submission.callExecutionType.isImmediate()) throw DelayedSwapDepositException()
                check(evm == (submission is ExtrinsicSubmission.Evm))
                check(submission.submissionOrigin == fee.submissionOrigin) { "The signing account has changed since Review" }
                beforeBroadcast(submission.hash)
            }

            override suspend fun onRejected(submission: ExtrinsicSubmission.Evm) {
                onDepositRejected(submission.hash)
            }
        }
        val submission = sendUseCase.performOnChainTransfer(
            transfer = transfer,
            fee = fee,
            coroutineScope = this,
            submissionMode = TransferSubmissionMode.RecordedBeforeBroadcast(callbacks),
        ).getOrThrow()

        submission.hash
    }
}
