package io.novafoundation.nova.feature_swap_impl.data.fees

import android.util.Log
import io.novafoundation.nova.common.utils.isNonNegative
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.core_db.model.SwapExchangeTypeLocal
import io.novafoundation.nova.core_db.model.SwapFeeLocal
import io.novafoundation.nova.core_db.model.SwapStepLocal
import io.novafoundation.nova.feature_swap_impl.data.SwapTransactionBlockSource
import io.novafoundation.nova.feature_swap_impl.domain.swap.ExternalSwapExecution
import io.novafoundation.nova.runtime.ext.accountIdOf
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.runtime.repository.EventsRepository
import io.novasama.substrate_sdk_android.extensions.fromHex
import io.novasama.substrate_sdk_android.runtime.AccountId
import io.novasama.substrate_sdk_android.runtime.definitions.types.generics.GenericEvent
import java.io.IOException
import java.math.BigInteger
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds
import javax.inject.Inject

class SwapPaidFeeSource @Inject constructor(
    private val chainRegistry: ChainRegistry,
    private val blockSource: SwapTransactionBlockSource,
    private val eventsRepository: EventsRepository,
    private val submissionFeeBinding: SwapSubmissionFeeBinding,
    private val crossChainFeeSource: SwapCrossChainFeeSource,
) {

    @Throws(IOException::class, IllegalArgumentException::class)
    suspend fun paidFees(
        step: SwapStepLocal,
        confirmedFees: List<SwapFeeLocal>,
        order: ExternalSwapExecution?,
    ): List<SwapFeeLocal> {
        val receipt = when (step.type) {
            SwapStepLocal.Type.ON_CHAIN -> originReceipt(step)
            SwapStepLocal.Type.EXCHANGER_A -> order?.let { depositReceipt(step, it) }
        } ?: return emptyList()

        val fees = confirmedFees.filter { it.segmentIndex == step.position && it.kind != SwapFeeLocal.Kind.SERVICE_COMMISSION }
        return fees.mapNotNull { fee ->
            if (fee.payment?.transactionHash == receipt.hash || fees.count { it.kind == fee.kind } != 1) return@mapNotNull null

            // Missing proof for one component must not discard the other components of the receipt.
            val amount = runCatchingCancellable { paidAmount(step, receipt, fee) }
                .onFailure { Log.w("SwapHistory", "Cannot resolve ${fee.kind} on ${fee.asset.chainId}", it) }
                .getOrNull() ?: return@mapNotNull null
            if (!amount.isNonNegative) return@mapNotNull null
            fee.copy(payment = SwapFeeLocal.Payment(transactionHash = receipt.hash, amountInPlanks = amount.toString()))
        }
    }

    @Throws(IOException::class, IllegalArgumentException::class)
    private suspend fun originReceipt(step: SwapStepLocal): Receipt? {
        val execution = step.execution ?: return null
        val hash = execution.signedHash ?: return null
        val signer = execution.signingAccount?.fromHex() ?: return null
        val chain = chainRegistry.getChain(execution.chainId)
        val account = execution.executingAccount?.fromHex()
        val block = awaitFinalizedBlock { blockSource.findOrigin(chain, hash, execution.blockHash, account) } ?: return null
        return receipt(chain, hash, block, signer)
    }

    @Throws(IOException::class, IllegalArgumentException::class)
    private suspend fun depositReceipt(step: SwapStepLocal, order: ExternalSwapExecution): Receipt? {
        val hash = order.signedHash ?: return null
        if (order.isSimulated || step.route.single().simulationScenario != null) return null
        val input = step.route.single().assetIn
        if (order.payAsset.chainId != input.chainId || order.payAsset.assetId != input.assetId) return null

        val chain = chainRegistry.getChain(input.chainId)
        val signer = order.signingAddress?.let(chain::accountIdOf) ?: return null
        val block = awaitFinalizedBlock { blockSource.findDeposit(chain, order, hash) } ?: return null
        return receipt(chain, hash, block, signer)
    }

    // Same-chain swaps can finish on inclusion. Finality and the deposit index can lag behind the visible record.
    @Throws(IOException::class)
    private suspend fun awaitFinalizedBlock(findBlock: suspend () -> String?): String? {
        repeat(2) {
            findBlock()?.let { return it }
            delay(12.seconds)
        }

        return findBlock()
    }

    @Throws(IOException::class)
    private suspend fun receipt(chain: Chain, hash: String, block: String, signer: AccountId): Receipt? {
        val extrinsic = eventsRepository.getExtrinsicWithEvents(chain.id, hash, block) ?: return null
        if (extrinsic.extrinsicHash != hash) return null
        return Receipt(chain = chain, hash = hash, signer = signer, events = extrinsic.events)
    }

    @Throws(IOException::class, IllegalArgumentException::class, IllegalStateException::class)
    private suspend fun paidAmount(step: SwapStepLocal, receipt: Receipt, fee: SwapFeeLocal): BigInteger? {
        if (fee.asset.chainId != receipt.chain.id) return null
        val asset = receipt.chain.assetsById[fee.asset.assetId] ?: return null
        val transfer = step.route.singleOrNull()?.takeIf { it.exchangeType == SwapExchangeTypeLocal.CROSS_CHAIN }
        return when (fee.kind) {
            SwapFeeLocal.Kind.SUBMISSION -> submissionFeeBinding.paidAmount(receipt.chain, asset, receipt.signer, receipt.events)
            SwapFeeLocal.Kind.PAID_BY_ACCOUNT -> {
                if (transfer == null) return null
                crossChainFeeSource.paidByAccount(step, asset, receipt.events)
            }
            SwapFeeLocal.Kind.PAID_FROM_AMOUNT -> {
                if (fee.asset != transfer?.assetIn) return null
                crossChainFeeSource.paidFromAmount(step, receipt.events)
            }
            SwapFeeLocal.Kind.SERVICE_COMMISSION -> null
        }
    }

    private class Receipt(
        val chain: Chain,
        val hash: String,
        val signer: AccountId,
        val events: List<GenericEvent.Instance>,
    )
}
