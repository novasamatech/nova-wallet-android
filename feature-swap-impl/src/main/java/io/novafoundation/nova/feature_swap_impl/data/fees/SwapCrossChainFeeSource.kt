package io.novafoundation.nova.feature_swap_impl.data.fees

import io.novafoundation.nova.common.data.network.runtime.binding.bindList
import io.novafoundation.nova.common.data.network.runtime.binding.castToDictEnum
import io.novafoundation.nova.common.data.network.runtime.binding.castToStruct
import io.novafoundation.nova.common.utils.instanceOf
import io.novafoundation.nova.common.utils.isNonNegative
import io.novafoundation.nova.common.utils.isNonPositive
import io.novafoundation.nova.common.address.AccountIdKey
import io.novafoundation.nova.feature_swap_impl.data.SwapTransactionBlockSource
import io.novafoundation.nova.feature_xcm_api.asset.MultiAsset
import io.novafoundation.nova.core_db.model.SwapStepLocal
import io.novafoundation.nova.core_db.model.SwapStepExecutionLocal
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.XcmMessageResult
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.processedXcmEvents
import io.novafoundation.nova.feature_wallet_api.data.network.crosschain.sentXcmMessageId
import io.novafoundation.nova.feature_xcm_api.asset.MultiAssets
import io.novafoundation.nova.feature_xcm_api.asset.requireFungible
import io.novafoundation.nova.feature_xcm_api.converter.MultiLocationConverterFactory
import io.novafoundation.nova.feature_xcm_api.multiLocation.accountId
import io.novafoundation.nova.feature_xcm_api.multiLocation.bindMultiLocation
import io.novafoundation.nova.feature_xcm_api.versions.XcmVersion
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.runtime.multiNetwork.runtime.repository.EventsRepository
import io.novasama.substrate_sdk_android.extensions.fromHex
import io.novasama.substrate_sdk_android.runtime.definitions.types.composite.DictEnum
import io.novasama.substrate_sdk_android.runtime.definitions.types.generics.GenericEvent
import java.io.IOException
import java.math.BigInteger
import javax.inject.Inject

/** Reads evidence for the already submitted message. Missing evidence keeps the confirmed estimate. */
class SwapCrossChainFeeSource @Inject constructor(
    private val chainRegistry: ChainRegistry,
    private val eventsRepository: EventsRepository,
    private val blockSource: SwapTransactionBlockSource,
    private val assetSourceRegistry: AssetSourceRegistry,
    private val multiLocationConverterFactory: MultiLocationConverterFactory,
) {

    @Throws(IOException::class, IllegalStateException::class, IllegalArgumentException::class)
    suspend fun paidFromAmount(step: SwapStepLocal, origin: List<GenericEvent.Instance>): BigInteger? {
        val execution = step.execution ?: return null
        if (execution.state != SwapStepExecutionLocal.State.COMPLETED) return null
        val transfer = directTransfer(origin) ?: return null
        if (!transfer.messageId.equals(execution.messageId, ignoreCase = true)) return null

        val amount = transfer.asset.requireFungible().amount
        if (amount.isNonPositive || amount != execution.amountInPlanks.toBigInteger()) return null
        val spent = execution.actualSpentAmountInPlanks?.toBigInteger()
        if (spent != null && spent != amount) return null

        val destination = chainRegistry.getChain(step.route.last().assetOut.chainId)
        val asset = destinationAsset(step, transfer.asset, destination) ?: return null
        val blockHash = execution.destinationBlockHash ?: return null
        if (!blockSource.isFinalized(destination, blockHash)) return null
        val received = receivedAmount(asset, blockHash, transfer) ?: return null
        if (received.isNonPositive || received != execution.receivedAmountInPlanks?.toBigInteger()) return null

        val fee = amount - received
        return fee.takeIf { it.isNonNegative }
    }

    @Throws(IllegalStateException::class)
    private fun directTransfer(origin: List<GenericEvent.Instance>): DirectTransfer? {
        val messageId = sentXcmMessageId(origin) ?: return null
        if (origin.any { it.isXcmEvent("AssetsTrapped") }) return null
        val sent = origin.singleOrNull { it.isXcmEvent("Sent") } ?: return null
        val instructions = bindList(sent.arguments[2]) { it.castToDictEnum() }
        val initial = instructions.firstOrNull() ?: return null
        if (initial.name !in setOf("WithdrawAsset", "ReserveAssetDeposited", "ReceiveTeleportedAsset")) return null
        val asset = bindAssets(initial.value).value.singleOrNull() ?: return null

        // TODO(NW-2529): Resolve remote-reserve and origin holding charges before supporting forwarded messages.
        val remaining = instructions.drop(1)
        val directInstructions = setOf("ClearOrigin", "BuyExecution", "RefundSurplus", "DepositAsset", "SetTopic")
        if (remaining.any { it.name !in directInstructions } || remaining.count { it.name == "BuyExecution" } != 1) return null
        val deposit = remaining.singleOrNull { it.name == "DepositAsset" } ?: return null
        val beneficiary = bindMultiLocation(deposit.value.castToStruct()["beneficiary"])
        if (beneficiary.parents != 0) return null
        val recipient = beneficiary.accountId() ?: return null
        return DirectTransfer(messageId = messageId, asset = asset, recipient = recipient)
    }

    private suspend fun destinationAsset(step: SwapStepLocal, asset: MultiAsset, destination: Chain): Chain.Asset? {
        val routeAsset = step.route.last().assetOut
        val input = step.route.first().assetIn
        val inputChain = chainRegistry.getChain(input.chainId)
        val inputAsset = inputChain.assetsById[input.assetId] ?: return null
        val converter = multiLocationConverterFactory.defaultSync(destination)
        val destinationAsset = converter.toChainAsset(asset.id.multiLocation) ?: return null
        if (destinationAsset.fullId != FullChainAssetId(chainId = routeAsset.chainId, assetId = routeAsset.assetId)) return null
        return destinationAsset.takeIf { it.precision == inputAsset.precision }
    }

    @Throws(IOException::class, IllegalStateException::class)
    private suspend fun receivedAmount(asset: Chain.Asset, blockHash: String, transfer: DirectTransfer): BigInteger? {
        val block = eventsRepository.getBlockEvents(asset.chainId, blockHash)
        val groups = listOf(block.initialization) + block.applyExtrinsic.map { it.events } + listOf(block.finalization)
        val result = groups.mapNotNull { processedXcmEvents(it, transfer.messageId) }.singleOrNull() as? XcmMessageResult.Success ?: return null
        if (result.events.any { it.isXcmEvent("AssetsTrapped") }) return null
        val detector = assetSourceRegistry.getEventDetector(asset)
        val deposits = result.events.mapNotNull { detector.detectDeposit(it) }
        return deposits.singleOrNull { it.destination == transfer.recipient }?.amount
    }

    @Throws(IOException::class, IllegalStateException::class, IllegalArgumentException::class)
    suspend fun paidByAccount(step: SwapStepLocal, asset: Chain.Asset, origin: List<GenericEvent.Instance>): BigInteger? {
        val execution = step.execution ?: return null
        if (asset.chainId != execution.chainId) return null
        val sender = execution.executingAccount?.fromHex() ?: return null
        val payment = origin.singleOrNull { it.isXcmEvent("FeesPaid") } ?: return null
        val payer = bindMultiLocation(payment.arguments[0])
        if (payer.parents != 0 || payer.accountId()?.value?.contentEquals(sender) != true) return null
        val paid = bindAssets(payment.arguments[1]).value.singleOrNull() ?: return null
        val chain = chainRegistry.getChain(execution.chainId)
        val converter = multiLocationConverterFactory.defaultSync(chain)
        val paidAsset = converter.toChainAsset(paid.id.multiLocation) ?: return null
        if (paidAsset.fullId != asset.fullId) return null
        return paid.requireFungible().amount.takeIf { it.isNonNegative }
    }

    @Throws(IllegalStateException::class)
    private fun bindAssets(raw: Any?): MultiAssets {
        val first = (raw as? List<*>)?.firstOrNull()?.castToStruct() ?: return MultiAssets(emptyList())
        val id: Any? = first["id"]
        val version = if (id is DictEnum.Entry<*>) XcmVersion.V3 else XcmVersion.V4
        return MultiAssets.bind(raw, version)
    }

    private class DirectTransfer(val messageId: String, val asset: MultiAsset, val recipient: AccountIdKey)

    private fun GenericEvent.Instance.isXcmEvent(name: String): Boolean = instanceOf("PolkadotXcm", name) || instanceOf("XcmPallet", name)
}
