package io.novafoundation.nova.feature_swap_impl.domain.interactor

import io.novafoundation.nova.feature_swap_api.presentation.state.SwapSettingsState
import io.novafoundation.nova.common.validation.ValidationSystem
import io.novafoundation.nova.core.updater.UpdateSystem
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_account_api.data.model.FeeBase
import io.novafoundation.nova.feature_swap_api.domain.model.ReQuoteTrigger
import io.novafoundation.nova.feature_swap_api.domain.model.SlippageConfig
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFeeArgs
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraphEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapRouteEdgeId
import io.novafoundation.nova.feature_swap_impl.domain.swap.SwapSession
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuoteArgs
import io.novafoundation.nova.feature_swap_api.domain.model.allBasicFees
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapService
import io.novafoundation.nova.feature_swap_impl.data.network.blockhain.updaters.SwapUpdateSystemFactory
import io.novafoundation.nova.feature_swap_impl.domain.swap.PriceImpactThresholds
import io.novafoundation.nova.feature_swap_impl.domain.SwapInputReserve
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationFailure
import io.novafoundation.nova.feature_swap_impl.domain.validation.SwapValidationSystem
import io.novafoundation.nova.feature_swap_impl.domain.validation.availableSlippage
import io.novafoundation.nova.feature_swap_impl.domain.validation.canPayAllFees
import io.novafoundation.nova.feature_swap_impl.domain.validation.enoughAssetInToPayForSwap
import io.novafoundation.nova.feature_swap_impl.domain.validation.enoughAssetInToPayForSwapAndFee
import io.novafoundation.nova.feature_swap_impl.domain.validation.enoughLiquidity
import io.novafoundation.nova.feature_swap_impl.domain.validation.poolTradeLimits
import io.novafoundation.nova.feature_swap_impl.domain.validation.positiveAmountIn
import io.novafoundation.nova.feature_swap_impl.domain.validation.positiveAmountOut
import io.novafoundation.nova.feature_swap_impl.domain.validation.priceImpactValidation
import io.novafoundation.nova.feature_swap_impl.domain.validation.rateNotExceedSlippage
import io.novafoundation.nova.feature_swap_impl.domain.validation.sufficientAmountOutToStayAboveED
import io.novafoundation.nova.feature_swap_impl.domain.validation.sufficientBalanceConsideringConsumersValidation
import io.novafoundation.nova.feature_swap_impl.domain.validation.swapFeeSufficientBalance
import io.novafoundation.nova.feature_swap_impl.domain.validation.swapSmallRemainingBalance
import io.novafoundation.nova.feature_swap_impl.domain.validation.utils.SharedQuoteValidationRetriever
import io.novafoundation.nova.feature_swap_impl.domain.validation.validations.CanReceiveAssetOutValidationFactory
import io.novafoundation.nova.feature_swap_impl.domain.validation.validations.intermediateReceivesMeetEDValidation
import io.novafoundation.nova.feature_swap_impl.domain.validation.validations.sufficientBalanceConsideringNonSufficientAssetsValidation
import io.novafoundation.nova.feature_swap_impl.domain.validation.validations.sufficientNativeBalanceToPayFeeConsideringED
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TokenRepository
import io.novafoundation.nova.feature_wallet_api.domain.model.FiatAmount
import io.novafoundation.nova.feature_wallet_api.domain.model.planksToFiatOrNull
import io.novafoundation.nova.feature_wallet_api.domain.validation.context.AssetsValidationContext
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import android.util.Log
import io.novafoundation.nova.common.utils.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow

class SwapInteractor internal constructor(
    private val priceImpactThresholds: PriceImpactThresholds,
    private val swapService: SwapService,
    private val tokenRepository: TokenRepository,
    private val swapUpdateSystemFactory: SwapUpdateSystemFactory,
    private val swapInputReserve: SwapInputReserve,
    private val assetsValidationContextFactory: AssetsValidationContext.Factory,
    private val canReceiveAssetOutValidationFactory: CanReceiveAssetOutValidationFactory,
) {

    fun amountInputConstraints(pay: Chain.Asset?, receive: Chain.Asset?, scope: CoroutineScope) =
        swapService.amountInputConstraints(pay, receive, scope)

    internal suspend fun calculateFeePrices(swapFee: SwapFee): SwapFeePrices {
        return calculateFeePrices(swapFee.segments.map { it.fee.allBasicFees() })
    }

    internal suspend fun calculateFeePrices(feesBySegment: List<List<FeeBase>>): SwapFeePrices {
        val assets = feesBySegment.flatten().map { it.asset }
        val tokens = runCatchingCancellable {
            withContext(Dispatchers.Default) { tokenRepository.getTokens(assets) }
        }.getOrElse { error ->
            Log.w("Swaps", "Could not price network fees, showing token amounts", error)
            emptyMap()
        }

        val segments = feesBySegment.map { fees ->
            val asset = fees.firstOrNull()?.asset ?: return@map null
            val currency = tokens[asset.fullId]?.currency ?: return@map null
            val total = fees.sumOf { fee ->
                val token = tokens[fee.asset.fullId] ?: return@map null
                if (token.currency != currency) return@map null

                token.planksToFiatOrNull(fee.amount) ?: return@map null
            }
            FiatAmount(currency = currency, price = total)
        }
        return SwapFeePrices(tokens = tokens, segments = segments)
    }

    suspend fun sync(coroutineScope: CoroutineScope) {
        swapService.sync(coroutineScope)
    }

    suspend fun getUpdateSystem(
        chainFlow: Flow<Chain>,
        state: SwapSettingsState,
        coroutineScope: CoroutineScope
    ): UpdateSystem {
        return swapUpdateSystemFactory.create(chainFlow, state, coroutineScope)
    }

    suspend fun resolveRoute(route: List<SwapRouteEdgeId>, scope: CoroutineScope): List<SwapGraphEdge> {
        return swapService.resolveRoute(route, scope)
    }

    suspend fun quote(quoteArgs: SwapQuoteArgs, computationalScope: CoroutineScope): Result<SwapQuote> {
        return swapService.quote(quoteArgs, computationalScope)
    }

    suspend fun warmUpSwapCommonlyUsedChains(computationalScope: CoroutineScope) {
        swapService.warmUpCommonChains(computationalScope)
    }

    suspend fun estimateFee(executeArgs: SwapFeeArgs): SwapFee {
        return swapService.estimateFee(executeArgs)
    }

    suspend fun slippageConfig(chainId: ChainId): SlippageConfig {
        return swapService.defaultSlippageConfig(chainId)
    }

    fun runSubscriptions(metaAccount: MetaAccount): Flow<ReQuoteTrigger> {
        return swapService.runSubscriptions(metaAccount)
    }

    fun validationSystem(metaAccountId: Long, acknowledged: Set<SwapValidationFailure> = emptySet()): SwapValidationSystem {
        return validationSystem(metaAccountId, acknowledged, SwapSession.Start.New)
    }

    internal fun validationSystem(
        metaAccountId: Long,
        acknowledged: Set<SwapValidationFailure>,
        start: SwapSession.Start,
    ): SwapValidationSystem {
        val assetsValidationContext = assetsValidationContextFactory.create(metaAccountId)
        val unpaidOrder = start is SwapSession.Start.Continue && start.order == SwapSession.Order.Unpaid

        return ValidationSystem {
            positiveAmountIn()

            positiveAmountOut()

            canPayAllFees(assetsValidationContext)

            enoughAssetInToPayForSwap(assetsValidationContext)

            enoughAssetInToPayForSwapAndFee(assetsValidationContext)

            sufficientNativeBalanceToPayFeeConsideringED(assetsValidationContext)

            canReceiveAssetOutValidationFactory.canReceiveAssetOut(assetsValidationContext, metaAccountId)

            availableSlippage(swapService)

            // An unpaid order is checked against its own GET terms on Review and again immediately before signing.
            if (!unpaidOrder) {
                val freshQuote = SharedQuoteValidationRetriever(swapService, assetsValidationContext, metaAccountId)
                enoughLiquidity(freshQuote)
                poolTradeLimits(assetsValidationContext)
                rateNotExceedSlippage(freshQuote)
            }

            intermediateReceivesMeetEDValidation(assetsValidationContext)

            swapFeeSufficientBalance(assetsValidationContext)

            sufficientBalanceConsideringNonSufficientAssetsValidation(assetsValidationContext)

            sufficientBalanceConsideringConsumersValidation(assetsValidationContext, swapInputReserve)

            swapSmallRemainingBalance(assetsValidationContext, acknowledged)

            sufficientAmountOutToStayAboveED(assetsValidationContext)

            priceImpactValidation(priceImpactThresholds, acknowledged)
        }
    }
}
