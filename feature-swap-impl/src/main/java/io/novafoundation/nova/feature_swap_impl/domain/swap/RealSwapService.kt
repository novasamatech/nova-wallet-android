package io.novafoundation.nova.feature_swap_impl.domain.swap

import io.novafoundation.nova.feature_account_api.data.model.SubmissionFee
import io.novafoundation.nova.common.data.storage.ChangeNowSimulation
import io.novafoundation.nova.common.utils.flowOfAll
import kotlinx.coroutines.flow.flowOf
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapAmountInputConstraints
import kotlinx.coroutines.launch
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapFlowSession
import io.novafoundation.nova.common.data.memory.LazyAsyncCache
import io.novafoundation.nova.feature_swap_api.domain.model.SwapRouteEdgeId
import android.util.Log
import io.novafoundation.nova.common.address.AccountIdKey
import io.novafoundation.nova.common.address.intoKey
import io.novafoundation.nova.common.data.memory.ComputationalCache
import io.novafoundation.nova.common.data.memory.SharedFlowCache
import io.novafoundation.nova.common.data.network.runtime.binding.BlockNumber
import io.novafoundation.nova.common.utils.Fraction
import io.novafoundation.nova.common.utils.Fraction.Companion.fractions
import io.novafoundation.nova.common.utils.atLeastZero
import io.novafoundation.nova.common.utils.filterNotNull
import io.novafoundation.nova.common.utils.flatMap
import io.novafoundation.nova.common.utils.forEachAsync
import io.novafoundation.nova.common.utils.graph.EdgeVisitFilter
import io.novafoundation.nova.common.utils.graph.Path
import io.novafoundation.nova.common.utils.graph.allEdges
import io.novafoundation.nova.common.utils.graph.findAllPossibleDestinations
import io.novafoundation.nova.common.utils.graph.hasOutcomingDirections
import io.novafoundation.nova.common.utils.graph.numberOfEdges
import io.novafoundation.nova.common.utils.isZero
import io.novafoundation.nova.common.utils.lazyAsync
import io.novafoundation.nova.common.utils.mapAsync
import io.novafoundation.nova.common.utils.measureExecution
import io.novafoundation.nova.common.utils.mergeIfMultiple
import io.novafoundation.nova.common.utils.orZero
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.common.utils.withFlowScope
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicService
import io.novafoundation.nova.feature_account_api.data.fee.FeePaymentCurrency
import io.novafoundation.nova.feature_account_api.data.fee.FeePaymentCurrency.Asset.Companion.toFeePaymentCurrency
import io.novafoundation.nova.feature_account_api.data.fee.FeePaymentProvider
import io.novafoundation.nova.feature_account_api.data.fee.FeePaymentProviderRegistry
import io.novafoundation.nova.feature_account_api.data.fee.capability.FastLookupCustomFeeCapability
import io.novafoundation.nova.feature_account_api.data.fee.fastLookupCustomFeeCapabilityOrDefault
import io.novafoundation.nova.feature_account_api.data.model.FeeBase
import io.novafoundation.nova.feature_account_api.data.model.SubstrateFeeBase
import io.novafoundation.nova.feature_account_api.data.signer.CallExecutionType
import io.novafoundation.nova.feature_account_api.data.signer.SignerProvider
import io.novafoundation.nova.feature_account_api.domain.interfaces.AccountRepository
import io.novafoundation.nova.feature_account_api.domain.model.MetaAccount
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperation
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperationArgs
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperationPrototype
import io.novafoundation.nova.feature_swap_api.domain.model.AtomicSwapOperationSubmissionArgs
import io.novafoundation.nova.feature_swap_api.domain.model.ReQuoteTrigger
import io.novafoundation.nova.feature_swap_api.domain.model.SlippageConfig
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExecutionCorrection
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExecutionEstimate
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFee
import io.novafoundation.nova.feature_account_api.data.extrinsic.ExtrinsicSubmissionCallbacks
import io.novafoundation.nova.feature_swap_api.domain.model.SwapExecutionObserver
import io.novafoundation.nova.feature_swap_api.domain.model.routeId
import io.novafoundation.nova.feature_swap_api.domain.model.SwapFeeArgs
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraph
import io.novafoundation.nova.feature_swap_api.domain.model.OnChainSwapEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapGraphEdge
import io.novafoundation.nova.feature_swap_api.domain.model.SwapLimit
import io.novafoundation.nova.feature_swap_api.domain.model.SwapProgress
import io.novafoundation.nova.feature_swap_api.domain.model.SwapProgressStep
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuote
import io.novafoundation.nova.feature_swap_api.domain.model.SwapQuoteArgs
import io.novafoundation.nova.feature_swap_api.domain.model.SwapSubmissionResult
import io.novafoundation.nova.feature_swap_api.domain.model.UsdConverter
import io.novafoundation.nova.feature_swap_api.domain.model.amountToLeaveOnOriginToPayTxFees
import io.novafoundation.nova.feature_swap_api.domain.model.buildSwapSegments
import io.novafoundation.nova.feature_swap_api.domain.model.replaceAmountIn
import io.novafoundation.nova.feature_swap_api.domain.model.amountRequiredFrom
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapService
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapSelectionAvailability
import io.novafoundation.nova.feature_swap_api.domain.swap.SwapAssetRole
import io.novafoundation.nova.feature_swap_core_api.data.paths.PathFeeEstimator
import io.novafoundation.nova.feature_swap_core_api.data.paths.PathQuoter
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.PathRoughFeeEstimation
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedEdge
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.QuotedPath
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.WeightBreakdown
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.firstSegmentQuote
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.firstSegmentQuotedAmount
import io.novafoundation.nova.feature_swap_core_api.data.paths.model.lastSegmentQuote
import io.novafoundation.nova.feature_swap_core_api.data.primitive.model.SwapDirection
import io.novafoundation.nova.feature_swap_impl.BuildConfig
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.AssetExchange
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.FeePaymentProviderOverride
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.ParentQuoterArgs
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.SharedSwapSubscriptions
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.assetConversion.AssetConversionExchangeFactory
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.crossChain.CrossChainTransferAssetExchangeFactory
import io.novafoundation.nova.feature_swap_impl.data.assetExchange.hydraDx.HydraDxExchangeFactory
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.AssetSourceRegistry
import io.novafoundation.nova.feature_swap_impl.domain.SwapInputReserve
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.types.Balance
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TokenRepository
import io.novafoundation.nova.feature_wallet_api.domain.model.Token
import io.novafoundation.nova.feature_wallet_api.domain.model.planksFromFiatOrZero
import io.novafoundation.nova.feature_wallet_api.domain.model.withAmount
import io.novafoundation.nova.feature_wallet_api.domain.model.amountFromPlanks
import io.novafoundation.nova.runtime.ext.Geneses
import io.novafoundation.nova.runtime.ext.assetConversionSupported
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.ext.hydraDxSupported
import io.novafoundation.nova.runtime.ext.isUtility
import io.novafoundation.nova.runtime.ext.utilityAsset
import io.novafoundation.nova.runtime.ext.utilityAssetOf
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.ChainWithAsset
import io.novafoundation.nova.runtime.multiNetwork.ChainsById
import io.novafoundation.nova.runtime.multiNetwork.asset
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.ChainId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import io.novafoundation.nova.runtime.multiNetwork.chainWithAssetOrNull
import io.novafoundation.nova.runtime.multiNetwork.chainsById
import io.novafoundation.nova.runtime.multiNetwork.enabledChainById
import io.novafoundation.nova.runtime.repository.ChainStateRepository
import io.novafoundation.nova.runtime.repository.expectedBlockTime
import io.novasama.substrate_sdk_android.hash.isPositive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import io.novafoundation.nova.feature_account_api.data.extrinsic.execution.ExtrinsicDispatch
import io.novafoundation.nova.feature_swap_api.domain.model.SwapSubmittedTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import io.novafoundation.nova.common.domain.asLoaded
import io.novafoundation.nova.common.domain.onError
import io.novafoundation.nova.common.utils.firstLoaded
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val EXCHANGES_CACHE = "RealSwapService.EXCHANGES"
private const val EXTRINSIC_SERVICE_CACHE = "RealSwapService.ExtrinsicService"
private const val QUOTER_CACHE = "RealSwapService.QUOTER"
private const val ROUTE_ACCOUNTS = "RealSwapService.RouteAccounts"
private const val NODE_VISIT_FILTER = "RealSwapService.NodeVisitFilter"
private const val SHARED_SUBSCRIPTIONS = "RealSwapService.SharedSubscriptions"

private val ADDITIONAL_ESTIMATE_BUFFER = 3.seconds

internal class RealSwapService(
    private val assetConversionFactory: AssetConversionExchangeFactory,
    private val hydraDxExchangeFactory: HydraDxExchangeFactory,
    private val externalExchange: AssetExchange.External,
    private val crossChainTransferFactory: CrossChainTransferAssetExchangeFactory,
    private val computationalCache: ComputationalCache,
    private val chainRegistry: ChainRegistry,
    private val quoterFactory: PathQuoter.Factory,
    private val extrinsicServiceFactory: ExtrinsicService.Factory,
    private val defaultFeePaymentProviderRegistry: FeePaymentProviderRegistry,
    private val assetSourceRegistry: AssetSourceRegistry,
    private val swapInputReserve: SwapInputReserve,
    private val accountRepository: AccountRepository,
    private val tokenRepository: TokenRepository,
    private val chainStateRepository: ChainStateRepository,
    private val signerProvider: SignerProvider,
    private val debug: Boolean = BuildConfig.DEBUG
) : SwapService {

    override suspend fun warmUpCommonChains(computationScope: CoroutineScope): Result<Unit> {
        return runCatching {
            withContext(Dispatchers.Default) {
                if (computationScope.coroutineContext[SwapFlowSession] != null) {
                    launch {
                        try {
                            computationalCache.externalConnections(computationScope).getOrCompute(externalExchange)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            Log.w("Swaps", "Could not preload external swap directions", failure)
                        }
                    }
                }
                warmUpChain(Chain.Geneses.HYDRA_DX, computationScope)
                warmUpChain(Chain.Geneses.POLKADOT_ASSET_HUB, computationScope)
            }
        }
    }

    private suspend fun warmUpChain(chainId: ChainId, computationScope: CoroutineScope) {
        nodeVisitFilter(computationScope).warmUpChain(chainId)
    }

    override suspend fun sync(coroutineScope: CoroutineScope) {
        Log.d("Swaps", "Syncing swap service")

        exchangeRegistry(coroutineScope)
            .allExchanges()
            .forEachAsync { exchange ->
                runCatchingCancellable { exchange.sync() }.onFailure { failure ->
                    Log.w("Swaps", "Failed to sync ${exchange::class.simpleName}", failure)
                }
            }
    }

    override suspend fun assetsAvailableForSwap(
        computationScope: CoroutineScope,
        role: SwapAssetRole
    ): Flow<Set<FullChainAssetId>> {
        return directionsGraph(computationScope).map { graph ->
            graph.assetsForRole(role)
        }
    }

    override suspend fun isSelectionCompatible(
        selected: FullChainAssetId,
        opposite: FullChainAssetId,
        selectingPay: Boolean,
        metaAccountId: Long,
        scope: CoroutineScope
    ): Boolean {
        val filter = nodeVisitFilter(scope, metaAccountId)
        val pay = if (selectingPay) selected else opposite
        val receive = if (selectingPay) opposite else selected
        val role = if (selectingPay) SwapAssetRole.PAY else SwapAssetRole.RECEIVE
        val graph = exchangeRegistry(scope).catalogue(scope)
            .map { catalogue ->
                // A selectable token can replace the current side even when the opposite network is unavailable.
                if (selected in catalogue.graph.assetsForRole(role)) catalogue.graph.asLoaded() else catalogue.graphForPair(pay, receive, filter)
            }
            .onError { throw it }
            .firstLoaded()
        return receive in graph.findAllPossibleDestinations(pay, filter)
    }

    override suspend fun availableSwapDirectionsFor(
        asset: Chain.Asset,
        computationScope: CoroutineScope,
        metaAccountId: Long?
    ): Flow<Set<FullChainAssetId>> {
        return directionsGraph(computationScope).map {
            val filter = nodeVisitFilter(computationScope, metaAccountId)
            measureExecution("findAllPossibleDestinations") {
                it.findAllPossibleDestinations(asset.fullId, filter) - asset.fullId
            }
        }
    }

    override fun amountInputConstraints(pay: Chain.Asset?, receive: Chain.Asset?, scope: CoroutineScope): Flow<SwapAmountInputConstraints> {
        if (receive == null) return flowOf(SwapAmountInputConstraints())

        return flowOfAll {
            val filter = nodeVisitFilter(scope)
            directionsGraph(scope).map { graph ->
                externalExchange.inputConstraintsForPair(pay, receive, graph, filter)
            }
        }
    }

    override suspend fun selectionAvailability(
        oppositeAsset: FullChainAssetId?,
        selectingPay: Boolean,
        metaAccountId: Long,
        computationScope: CoroutineScope
    ): Flow<SwapSelectionAvailability> {
        return exchangeRegistry(computationScope).catalogue(computationScope).map { catalogue ->
            withContext(Dispatchers.Default) {
                catalogue.selectionAvailability(
                    opposite = oppositeAsset,
                    selectingPay = selectingPay
                ) {
                    nodeVisitFilter(computationScope, metaAccountId).forSelection(selectingPay)
                }
            }
        }
    }

    override suspend fun hasAvailableSwapDirections(asset: Chain.Asset, computationScope: CoroutineScope): Flow<Boolean> {
        return directionsGraph(computationScope).map { it.hasOutcomingDirections(asset.fullId) }
    }

    override suspend fun quote(
        args: SwapQuoteArgs,
        computationSharingScope: CoroutineScope
    ): Result<SwapQuote> {
        return withContext(Dispatchers.Default) {
            runCatching {
                quoteInternal(args, computationSharingScope)
            }.onFailure {
                if (it is CancellationException) throw it
                Log.e("RealSwapService", "Error while quoting", it)
            }
        }
    }

    override suspend fun estimateFee(executeArgs: SwapFeeArgs): SwapFee {
        val atomicOperations = executeArgs.constructAtomicOperations()

        val commissionOperationIndex = atomicOperations.indexOfLast { it.chargesServiceCommission }
        val fees = atomicOperations.withIndex().mapAsync { (index, operation) ->
            operation.estimateFee(isServiceCommissionOperation = index == commissionOperationIndex)
        }
        val segments = buildSwapSegments(fees, atomicOperations)
        val convertedFees = segments.convertIntermediateSegmentsFeesToAssetIn(executeArgs.assetIn)

        return SwapFee(
            segments = segments,
            intermediateSegmentFeesInAssetIn = convertedFees,
            additionalMaxAmountDeduction = swapInputReserve.requiredFor(executeArgs.assetIn, segments.first()),
            route = executeArgs.executionPath.map { it.quotedSwapEdge.edge.routeId() },
        ).also { logFee(it, executeArgs.assetIn) }
    }

    override suspend fun resolveRoute(
        route: List<SwapRouteEdgeId>,
        computationScope: CoroutineScope
    ): List<SwapGraphEdge> {
        require(route.isNotEmpty())
        return exchangeRegistry(computationScope).catalogue(computationScope)
            .mapNotNull { it.resolveRouteOrNull(route) }
            .first()
    }

    override suspend fun constructOperations(args: SwapFeeArgs): List<AtomicSwapOperation> {
        return args.constructAtomicOperations()
    }

    override suspend fun swap(calculatedFee: SwapFee, observer: SwapExecutionObserver): Flow<SwapProgress> {
        val segments = calculatedFee.segments
        if (calculatedFee.requiresExternalOrder()) {
            val segment = segments.last()
            val display = segment.operation.constructDisplayData(segment.netFlow)
            val step = SwapProgressStep(segments.lastIndex, display, segment.operation)
            return flowOf(SwapProgress.Failure(IllegalStateException("Route requires a confirmed external order"), step))
        }

        val serviceFeeOperationIndex = segments.indexOfLast { it.operation.chargesServiceCommission }

        val initialCorrection: Result<SwapExecutionCorrection?> = Result.success(null)

        return flow {
            segments.withIndex().fold(initialCorrection) { prevStepCorrection, (index, segment) ->
                val (segmentFee, operation) = segment

                prevStepCorrection.flatMap { correction ->
                    val displayData = operation.constructDisplayData(segment.netFlow)
                    val step = SwapProgressStep(index, displayData, operation)

                    emit(SwapProgress.StepStarted(step))

                    val newAmountIn = if (correction != null) {
                        correction.actualReceivedAmount - segmentFee.amountToLeaveOnOriginToPayTxFees()
                    } else {
                        val amountIn = operation.estimatedSwapLimit.estimatedAmountIn()
                        amountIn + calculatedFee.additionalAmountForSwap.amount
                    }

                    // We cannot execute buy for segments after first one since we deal with actualReceivedAmount there
                    val shouldReplaceBuyWithSell = correction != null
                    val actualSwapLimit = operation.estimatedSwapLimit.replaceAmountIn(newAmountIn, shouldReplaceBuyWithSell)
                    var transaction: SwapSubmittedTransaction? = null
                    val result = runCatching { observer.start(index, segment, actualSwapLimit) }
                        .flatMap { journal ->
                            val segmentSubmissionArgs = AtomicSwapOperationSubmissionArgs(
                                actualSwapLimit = actualSwapLimit,
                                isServiceCommissionOperation = index == serviceFeeOperationIndex,
                                onCrossChainTracking = journal::crossChainTracking,
                                submissionCallbacks = ExtrinsicSubmissionCallbacks { submission ->
                                    journal.beforeBroadcast(submission)
                                    val signed = SwapSubmittedTransaction(operation.assetIn.chainId, submission.hash, failedOnChain = false)
                                    transaction = signed
                                    emit(SwapProgress.TransactionTracked(step, signed))
                                },
                                onExecuted = { receipt ->
                                    journal.executed(receipt)
                                    val submitted = SwapSubmittedTransaction(
                                        operation.assetIn.chainId,
                                        receipt.extrinsicHash,
                                        receipt.outcome is ExtrinsicDispatch.Failed
                                    )
                                    transaction = submitted
                                    emit(SwapProgress.TransactionTracked(step, submitted))
                                }
                            )

                            try {
                                val correction = operation.execute(segmentSubmissionArgs).getOrThrow()
                                journal.completed(correction)
                                Result.success(correction)
                            } catch (error: Exception) {
                                runCatching { journal.interrupted() }.onFailure { error.addSuppressed(it) }
                                if (error is CancellationException) throw error
                                currentCoroutineContext().ensureActive()
                                Result.failure(error)
                            }
                        }
                    result.onFailure {
                        if (it is CancellationException) throw it
                        currentCoroutineContext().ensureActive()
                        Log.e("SwapSubmission", "Swap failed on stage '$displayData'", it)

                        emit(SwapProgress.Failure(it, attemptedStep = step, transaction = transaction))
                    }
                }
            }.onSuccess {
                emit(SwapProgress.Done)
            }
        }
    }

    override suspend fun submitFirstSwapStep(calculatedFee: SwapFee, observer: SwapExecutionObserver): Result<SwapSubmissionResult> {
        if (calculatedFee.requiresExternalOrder()) {
            return Result.failure(IllegalStateException("Route requires a confirmed external order"))
        }
        val (_, operation) = calculatedFee.segments.firstOrNull() ?: return Result.failure(IllegalStateException("No segments"))

        val amountIn = operation.estimatedSwapLimit.estimatedAmountIn() + calculatedFee.additionalAmountForSwap.amount
        val actualSwapLimit = operation.estimatedSwapLimit.replaceAmountIn(amountIn, false)

        return runCatching {
            val journal = observer.start(0, calculatedFee.segments.first(), actualSwapLimit)
            val segmentSubmissionArgs = AtomicSwapOperationSubmissionArgs(
                actualSwapLimit = actualSwapLimit,
                isServiceCommissionOperation = operation.chargesServiceCommission,
                onExecuted = journal::executed,
                onCrossChainTracking = journal::crossChainTracking,
                submissionCallbacks = ExtrinsicSubmissionCallbacks(journal::beforeBroadcast),
            )
            try {
                operation.submit(segmentSubmissionArgs).getOrThrow()
            } catch (error: Exception) {
                runCatching { journal.interrupted() }.onFailure { error.addSuppressed(it) }
                throw error
            }
        }.onFailure {
            if (it is CancellationException) throw it
            currentCoroutineContext().ensureActive()
        }
    }

    // This executor accepts only the on-chain part. Order creation requires the final credited amount.
    private fun SwapFee.requiresExternalOrder(): Boolean = route.lastOrNull()?.exchangeType == externalExchange.exchangeType

    private fun SwapLimit.estimatedAmountIn(): Balance {
        return when (this) {
            is SwapLimit.SpecifiedIn -> amountIn
            is SwapLimit.SpecifiedOut -> amountInQuote
        }
    }

    private suspend fun List<SwapFee.SwapSegment>.convertIntermediateSegmentsFeesToAssetIn(assetIn: Chain.Asset): FeeBase {
        val convertedFees = foldRightIndexed(BigInteger.ZERO) { index, (operationFee, swapOperation), futureFeePlanks ->
            val amountInToGetFeesForOut = if (futureFeePlanks.isPositive()) {
                swapOperation.requiredAmountInToGetAmountOut(futureFeePlanks)
            } else {
                BigInteger.ZERO
            }

            amountInToGetFeesForOut + if (index != 0) {
                // Ensure everything is in the same asset
                operationFee.amountRequiredFrom(chainRegistry.asset(swapOperation.assetIn))
            } else {
                // First segment is not included
                BigInteger.ZERO
            }
        }

        return SubstrateFeeBase(convertedFees, assetIn)
    }

    private suspend fun SwapFeeArgs.constructAtomicOperations(): List<AtomicSwapOperation> {
        var currentSwapTx: AtomicSwapOperation? = null
        val finishedSwapTxs = mutableListOf<AtomicSwapOperation>()

        executionPath.forEachIndexed { index, segmentExecuteArgs ->
            val quotedEdge = segmentExecuteArgs.quotedSwapEdge

            val edge = quotedEdge.edge
            val operationArgs = quotedEdge.operationArgs(
                direction = direction,
                slippage = slippage,
                isFirstSegment = index == 0,
                firstSegmentFees = firstSegmentFees,
                metaAccountId = metaAccountId,
                depositAddress = depositAddress,
            )

            // Initial case - begin first operation
            if (currentSwapTx == null) {
                currentSwapTx = edge.beginOperation(operationArgs)
                return@forEachIndexed
            }

            // Try to append segment to current swap tx
            val maybeAppendedCurrentTx = edge.appendToOperation(currentSwapTx!!, operationArgs)

            currentSwapTx = if (maybeAppendedCurrentTx == null) {
                finishedSwapTxs.add(currentSwapTx!!)
                edge.beginOperation(operationArgs)
            } else {
                maybeAppendedCurrentTx
            }
        }

        finishedSwapTxs.add(currentSwapTx!!)

        return finishedSwapTxs
    }

    private suspend fun QuotedEdge<SwapGraphEdge>.operationArgs(
        direction: SwapDirection,
        slippage: Fraction,
        isFirstSegment: Boolean,
        firstSegmentFees: FeePaymentCurrency,
        metaAccountId: Long?,
        depositAddress: String? = null,
    ): AtomicSwapOperationArgs {
        return AtomicSwapOperationArgs(
            estimatedSwapLimit = SwapLimit(direction = direction, amount = quotedAmount, slippage = slippage, quotedBalance = quote),
            feePaymentCurrency = edge.identifySegmentCurrency(isFirstSegment, firstSegmentFees),
            metaAccountId = metaAccountId,
            depositAddress = depositAddress,
        )
    }

    private suspend fun SwapGraphEdge.identifySegmentCurrency(
        isFirstSegment: Boolean,
        firstSegmentFees: FeePaymentCurrency
    ): FeePaymentCurrency {
        return if (isFirstSegment) {
            firstSegmentFees
        } else {
            // When executing intermediate segments, always pay in sending asset
            chainRegistry.asset(from).toFeePaymentCurrency()
        }
    }

    private suspend fun quoteInternal(
        args: SwapQuoteArgs,
        computationSharingScope: CoroutineScope
    ): SwapQuote {
        val payAsset = args.tokenIn.configuration
        val receiveAsset = args.tokenOut.configuration
        val selectedRoute = args.route?.let(RouteScope::Selected)
        selectedRoute?.requireValidFor(payAsset.fullId, receiveAsset.fullId)

        val trade = quoteTrade(
            routeScope = selectedRoute ?: RouteScope.All,
            chainAssetIn = payAsset,
            chainAssetOut = receiveAsset,
            amount = args.amount,
            swapDirection = args.swapDirection,
            computationSharingScope = computationSharingScope,
            metaAccountId = args.metaAccountId
        )

        val amountIn = trade.amountIn()
        return SwapQuote(
            amountIn = payAsset.withAmount(amountIn),
            amountOut = receiveAsset.withAmount(trade.netAmountOut),
            priceImpact = args.calculatePriceImpact(amountIn, trade.grossAmountOut()),
            quotedPath = trade,
            executionEstimate = trade.path.executionEstimate(chainStateRepository),
            direction = args.swapDirection,
            requestedAmount = args.amount,
        )
    }

    override suspend fun defaultSlippageConfig(chainId: ChainId): SlippageConfig {
        return SlippageConfig.default()
    }

    override fun runSubscriptions(metaAccount: MetaAccount): Flow<ReQuoteTrigger> {
        return withFlowScope { scope ->
            val exchangeRegistry = exchangeRegistry(scope)

            exchangeRegistry.allExchanges()
                .map { it.runSubscriptions(metaAccount) }
                .mergeIfMultiple()
        }.debounce(500.milliseconds)
    }

    override suspend fun isDeepSwapAllowed(metaAccountId: Long?): Boolean {
        val account = metaAccountId?.let { accountRepository.getMetaAccount(it) } ?: accountRepository.getSelectedMetaAccount()
        val signer = signerProvider.rootSignerFor(account)
        return when (signer.callExecutionType()) {
            CallExecutionType.IMMEDIATE -> true
            CallExecutionType.DELAYED -> false
        }
    }

    private fun QuotedTrade.amountIn(): Balance {
        return when (direction) {
            SwapDirection.SPECIFIED_IN -> firstSegmentQuotedAmount
            SwapDirection.SPECIFIED_OUT -> firstSegmentQuote
        }
    }

    /** Apply the quoted exchange rates without the commission transfer when calculating price impact. */
    private fun QuotedTrade.grossAmountOut(): Balance {
        var gross = amountIn()
        val sell = direction == SwapDirection.SPECIFIED_IN
        for (step in path) {
            val input = if (sell) step.quotedAmount else step.quote
            val output = if (sell) step.quote else step.quotedAmount
            gross = if (gross == input || input == Balance.ZERO) output else gross * output / input
        }
        return gross
    }

    private fun QuotedTrade.finalQuote(): Balance {
        return when (direction) {
            SwapDirection.SPECIFIED_IN -> lastSegmentQuote
            SwapDirection.SPECIFIED_OUT -> firstSegmentQuote
        }
    }

    private suspend fun directionsGraph(computationScope: CoroutineScope): Flow<SwapGraph> =
        exchangeRegistry(computationScope).catalogue(computationScope).map { it.graph }

    private fun printGraphStats(graph: SwapGraph) {
        if (!BuildConfig.DEBUG) return

        val allEdges = graph.numberOfEdges()
        val edgesByType = graph.allEdges().groupBy { it::class.simpleName }
        val edgesByTypeStats = edgesByType.entries.joinToString { (type, typeEdges) ->
            "$type: ${typeEdges.size}"
        }

        val message = """
            === Swap Graph Stats ===
            All swap directions: $allEdges
            $edgesByTypeStats
            === Swap Graph Stats ===
        """.trimIndent()

        Log.d("SwapService", message)
    }

    private suspend fun exchangeRegistry(computationScope: CoroutineScope): ExchangeRegistry {
        return computationalCache.useCache(EXCHANGES_CACHE, computationScope) {
            createExchangeRegistry(this)
        }
    }

    private suspend fun nodeVisitFilter(computationScope: CoroutineScope, metaAccountId: Long? = null): NodeVisitFilter {
        val account = metaAccountId?.let { accountRepository.getMetaAccount(it) } ?: accountRepository.getSelectedMetaAccount()

        // ComputationalCache logs its keys. Keep the actual account IDs inside the scoped lookup.
        val namespaces = computationalCache.useCache(
            ROUTE_ACCOUNTS,
            computationScope
        ) {
            LazyAsyncCache<RouteAccounts, String>(this) { UUID.randomUUID().toString() }
        }
        val accounts = RouteAccounts(
            metaId = account.id,
            substrate = account.substrateAccountId?.intoKey(),
            ethereum = account.ethereumAddress?.intoKey(),
            chainAccounts = account.chainAccounts.mapValues { it.value.accountId.intoKey() },
        )
        val namespace = namespaces.getOrCompute(accounts)
        return computationalCache.useCache(
            "$NODE_VISIT_FILTER:$namespace",
            computationScope
        ) {
            NodeVisitFilter(
                computationScope = this,
                chainsById = chainRegistry.chainsById(),
                selectedAccount = account,
                namespace = namespace,
            )
        }
    }

    private suspend fun extrinsicService(computationScope: CoroutineScope): ExtrinsicService {
        return computationalCache.useCache(EXTRINSIC_SERVICE_CACHE, computationScope) {
            createExtrinsicService(this)
        }
    }

    private suspend fun createExchangeRegistry(coroutineScope: CoroutineScope): ExchangeRegistry {
        return ExchangeRegistry(
            scope = coroutineScope,
            singleChainExchanges = createIndividualChainExchanges(coroutineScope),
            multiChainExchanges = listOf(
                externalExchange,
                crossChainTransferFactory.create(createOnChainSwapHost(coroutineScope))
            )
        )
    }

    private suspend fun createExtrinsicService(coroutineScope: CoroutineScope): ExtrinsicService {
        val exchangeRegistry = exchangeRegistry(coroutineScope)
        val feePaymentRegistry = exchangeRegistry.getFeePaymentRegistry()

        return extrinsicServiceFactory.create(
            ExtrinsicService.FeePaymentConfig(
                coroutineScope = coroutineScope,
                customFeePaymentRegistry = feePaymentRegistry
            )
        )
    }

    private suspend fun createIndividualChainExchanges(coroutineScope: CoroutineScope): Map<ChainId, AssetExchange> {
        val host = createOnChainSwapHost(coroutineScope)

        return chainRegistry.enabledChainById().mapValues { (_, chain) ->
            createSingleExchange(chain, host)
        }
            .filterNotNull()
    }

    private suspend fun createSingleExchange(
        chain: Chain,
        host: AssetExchange.SwapHost
    ): AssetExchange? {
        val factory = when {
            chain.swap.assetConversionSupported() -> assetConversionFactory
            chain.swap.hydraDxSupported() -> hydraDxExchangeFactory
            else -> null
        }

        return factory?.create(chain, host)
    }

    private suspend fun createOnChainSwapHost(computationScope: CoroutineScope): OnChainSwapHost {
        val subscriptions = sharedSwapSubscriptions(computationScope)
        return OnChainSwapHost(computationScope, subscriptions)
    }

    private suspend fun sharedSwapSubscriptions(computationScope: CoroutineScope): SharedSwapSubscriptions {
        return computationalCache.useCache(SHARED_SUBSCRIPTIONS, computationScope) {
            RealSharedSwapSubscriptions(computationScope)
        }
    }

    private suspend fun quoteTrade(
        routeScope: RouteScope,
        chainAssetIn: Chain.Asset,
        chainAssetOut: Chain.Asset,
        amount: Balance,
        swapDirection: SwapDirection,
        computationSharingScope: CoroutineScope,
        logQuotes: Boolean = true,
        metaAccountId: Long? = null,
        includeServiceCommission: Boolean = true
    ): QuotedTrade {
        val visitFilter = nodeVisitFilter(computationSharingScope, metaAccountId)
        val pay = chainAssetIn.fullId
        val receive = chainAssetOut.fullId
        val session = computationSharingScope.coroutineContext[SwapFlowSession]?.id
        val key = "$QUOTER_CACHE:${visitFilter.namespace}:$session:$pay:$receive:$routeScope:$includeServiceCommission"
        val quoter = computationalCache.useCache(key, computationSharingScope) {
            val filter = visitFilter.forRoutes(routeScope)
            val graph = when (routeScope) {
                RouteScope.All -> exchangeRegistry(computationSharingScope).catalogue(computationSharingScope).graphsForPair(pay, receive, filter)
                RouteScope.OnChain -> exchangeRegistry(computationSharingScope).onChainCatalogue().graphsForPair(pay, receive, filter)
                is RouteScope.Selected -> exchangeRegistry(computationSharingScope).catalogue(computationSharingScope)
                    .mapNotNull { it.graphForSelectedRouteOrNull(routeScope.route) }
            }
            val feeEstimator = SwapPathFeeEstimator(includeServiceCommission = includeServiceCommission, metaAccountId = visitFilter.selectedAccount.id)
            quoterFactory.create(graph, this, feeEstimator, filter)
        }
        val bestPathQuote = quoter.findBestPath(chainAssetIn, chainAssetOut, amount, swapDirection)
        if (debug && logQuotes) {
            logQuotes(bestPathQuote.candidates)
        }

        return bestPathQuote.bestPath
    }

    internal inner class SwapPathFeeEstimator(
        private val includeServiceCommission: Boolean,
        private val metaAccountId: Long,
    ) : PathFeeEstimator<SwapGraphEdge> {

        override suspend fun outputCommission(path: Path<SwapGraphEdge>): IndexedValue<AtomicSwapOperationPrototype>? =
            if (includeServiceCommission) path.outputCommission() else null

        override suspend fun roughlyEstimateFee(
            path: Path<QuotedEdge<SwapGraphEdge>>,
            direction: SwapDirection
        ): PathRoughFeeEstimation {
            // USDT is used to determine usd to selected currency rate without making a separate request to price api
            val usdtOnAssetHub = chainRegistry.getUSDTOnAssetHub() ?: return PathRoughFeeEstimation.zero()

            val operationPrototypes = path.map { it.edge }.operationPrototypes().map { it.value }
            val depositFee = path.estimateDepositFee(direction)
            val feeAssets = operationPrototypes.allNativeAssets() + listOfNotNull(depositFee?.asset)
            val assetIn = chainRegistry.asset(path.first().edge.from)
            val assetOut = chainRegistry.asset(path.last().edge.to)

            val prices = getTokens(assetIn = assetIn, assetOut = assetOut, usdTiedAsset = usdtOnAssetHub, fees = feeAssets)
            val onChainFiat = operationPrototypes.estimateTotalFeeInFiat(prices, usdtOnAssetHub.fullId)
            val depositFiat = depositFee?.let { prices[it.asset.fullId]?.planksToFiat(it.displayAmount) }.orZero()
            val totalFiat = onChainFiat + depositFiat

            return PathRoughFeeEstimation(
                inAssetIn = prices.fiatToPlanks(totalFiat, assetIn),
                inAssetOut = prices.fiatToPlanks(totalFiat, assetOut)
            )
        }

        private suspend fun Path<QuotedEdge<SwapGraphEdge>>.estimateDepositFee(direction: SwapDirection): SubmissionFee? {
            val terminal = last()
            if (terminal.edge.exchangeType != externalExchange.exchangeType) return null

            // The fee picker is applied after routing. Use native fees for a direct deposit and the credited asset for a mixed route.
            val args = terminal.operationArgs(
                direction = direction,
                slippage = Fraction.ZERO,
                isFirstSegment = size == 1,
                firstSegmentFees = FeePaymentCurrency.Native,
                metaAccountId = metaAccountId
            )
            val deposit = terminal.edge.beginOperation(args)
            return deposit.estimateFee(isServiceCommissionOperation = false).submissionFee
        }

        private suspend fun ChainRegistry.getUSDTOnAssetHub(): Chain.Asset? {
            val assetHub = getChain(Chain.Geneses.POLKADOT_ASSET_HUB)
            return assetHub.assets.find { it.symbol.value == "USDT" }
        }

        private fun Map<FullChainAssetId, Token>.fiatToPlanks(fiat: BigDecimal, chainAsset: Chain.Asset): Balance {
            val token = get(chainAsset.fullId) ?: return Balance.ZERO

            return token.planksFromFiatOrZero(fiat)
        }

        private suspend fun getTokens(
            assetIn: Chain.Asset,
            assetOut: Chain.Asset,
            usdTiedAsset: Chain.Asset,
            fees: List<Chain.Asset>
        ): Map<FullChainAssetId, Token> {
            val allTokensToRequestPrices = buildList {
                addAll(fees)
                add(assetIn)
                add(usdTiedAsset)
                add(assetOut)
            }

            return tokenRepository.getTokens(allTokensToRequestPrices)
        }

        private suspend fun List<AtomicSwapOperationPrototype>.allNativeAssets(): List<Chain.Asset> {
            return map {
                val chain = chainRegistry.getChain(it.fromChain)
                chain.utilityAsset
            }
        }

        private suspend fun List<AtomicSwapOperationPrototype>.estimateTotalFeeInFiat(
            prices: Map<FullChainAssetId, Token>,
            usdTiedAsset: FullChainAssetId
        ): BigDecimal {
            return sumOf {
                val nativeAssetId = FullChainAssetId.utilityAssetOf(it.fromChain)
                val token = prices[nativeAssetId] ?: return@sumOf BigDecimal.ZERO

                val usdConverter = PriceBasedUsdConverter(prices, nativeAssetId, usdTiedAsset)

                val roughFee = it.roughlyEstimateNativeFee(usdConverter)
                token.amountToFiat(roughFee)
            }
        }

        private inner class PriceBasedUsdConverter(
            private val prices: Map<FullChainAssetId, Token>,
            private val nativeAsset: FullChainAssetId,
            private val usdTiedAsset: FullChainAssetId,
        ) : UsdConverter {

            val currencyToUsdRate = determineCurrencyToUsdRate()

            override suspend fun nativeAssetEquivalentOf(usdAmount: Double): BigDecimal {
                val priceInCurrency = prices[nativeAsset]?.coinRate?.rate ?: return BigDecimal.ZERO
                val priceInUsd = priceInCurrency * currencyToUsdRate
                return usdAmount.toBigDecimal() / priceInUsd
            }

            private fun determineCurrencyToUsdRate(): BigDecimal {
                val usdTiedAssetPrice = prices[usdTiedAsset] ?: return BigDecimal.ZERO
                val rate = usdTiedAssetPrice.coinRate?.rate.orZero()
                if (rate.isZero) return BigDecimal.ZERO

                return BigDecimal.ONE.divide(rate, MathContext.DECIMAL64)
            }
        }
    }

    private inner class OnChainSwapHost(
        override val scope: CoroutineScope,
        override val sharedSubscriptions: SharedSwapSubscriptions
    ) : AssetExchange.SwapHost {

        override suspend fun quote(quoteArgs: ParentQuoterArgs): Balance {
            return quoteTrade(
                routeScope = RouteScope.OnChain,
                chainAssetIn = quoteArgs.chainAssetIn,
                chainAssetOut = quoteArgs.chainAssetOut,
                amount = quoteArgs.amount,
                swapDirection = quoteArgs.swapDirection,
                computationSharingScope = scope,
                logQuotes = false,
                metaAccountId = quoteArgs.metaAccountId,
                includeServiceCommission = false
            ).finalQuote()
        }

        override suspend fun extrinsicService(): ExtrinsicService {
            return extrinsicService(scope)
        }
    }

    private fun logFee(fee: SwapFee, assetIn: Chain.Asset) {
        if (!debug) return

        val route = fee.segments.joinToString(separator = "\n") { segment ->
            val allFees = buildList {
                add(segment.fee.submissionFee)
                addAll(segment.fee.postSubmissionFees.paidByAccount)
                addAll(segment.fee.postSubmissionFees.paidFromAmount)
            }

            allFees.joinToString { "${it.amount.formatExactForLog(it.asset)} (${it.debugLabel})" }
        }

        Log.d("Swaps", "---- Fees -----")
        Log.d("Swaps", route)
        Log.d("Swaps", "Total in input asset: ${fee.totalFeeAmount(assetIn).formatExactForLog(assetIn)}")
        Log.d("Swaps", "Input reserve: ${fee.additionalMaxAmountDeduction.fromCountedTowardsEd.formatExactForLog(assetIn)}")
        Log.d("Swaps", "---- End Fees -----")
    }

    private suspend fun logQuotes(quotedTrades: List<QuotedTrade>) {
        val allCandidates = quotedTrades.sortedDescending()
            .map { trade -> formatTrade(trade) }
            .joinToString(separator = "\n")

        Log.d("RealSwapService", "-------- New quote ----------")
        Log.d("RealSwapService", allCandidates)
        Log.d("RealSwapService", "-------- Done quote ----------\n\n\n")
    }

    private suspend fun formatTrade(trade: QuotedTrade): String {
        return buildString {
            val weightBreakdown = WeightBreakdown.fromQuotedPath(trade)

            trade.path.zip(weightBreakdown.individualWeights).onEachIndexed { index, (quotedSwapEdge, weight) ->
                val amountIn: Balance
                val amountOut: Balance

                when (trade.direction) {
                    SwapDirection.SPECIFIED_IN -> {
                        amountIn = quotedSwapEdge.quotedAmount
                        amountOut = quotedSwapEdge.quote
                    }

                    SwapDirection.SPECIFIED_OUT -> {
                        amountIn = quotedSwapEdge.quote
                        amountOut = quotedSwapEdge.quotedAmount
                    }
                }

                if (index == 0) {
                    val assetIn = chainRegistry.asset(quotedSwapEdge.edge.from)
                    val initialAmount = amountIn.formatExactForLog(assetIn)
                    append(initialAmount)

                    if (trade.direction == SwapDirection.SPECIFIED_OUT) {
                        val roughFeesInAssetIn = trade.roughFeeEstimation.inAssetIn
                        val roughFeesInAssetInAmount = roughFeesInAssetIn.formatExactForLog(assetIn)

                        append(" (+$roughFeesInAssetInAmount fees) ")
                    }
                }

                append(" --- ${quotedSwapEdge.edge.debugLabel()} (w: $weight)---> ")

                val assetOut = chainRegistry.asset(quotedSwapEdge.edge.to)
                val outAmount = amountOut.formatExactForLog(assetOut)

                append(outAmount)

                if (index == trade.path.size - 1) {
                    if (trade.direction == SwapDirection.SPECIFIED_IN) {
                        val roughFeesInAssetOut = trade.roughFeeEstimation.inAssetOut
                        val roughFeesInAssetOutAmount = roughFeesInAssetOut.formatExactForLog(assetOut)

                        append(" (-$roughFeesInAssetOutAmount fees, w: ${weightBreakdown.total})")
                    }
                }
            }
        }
    }

    private fun Balance.formatExactForLog(asset: Chain.Asset): String {
        val amount = asset.amountFromPlanks(this).stripTrailingZeros().toPlainString()
        return "$amount ${asset.symbol.value}"
    }

    private inner class ExchangeRegistry(
        scope: CoroutineScope,
        private val singleChainExchanges: Map<ChainId, AssetExchange>,
        private val multiChainExchanges: List<AssetExchange>,
    ) {

        private val connections = buildList {
            singleChainExchanges.forEach { (chainId, exchange) -> add(exchange.directions(scope, chainId)) }
            multiChainExchanges.filterNot { it is AssetExchange.External }.forEach { add(it.directions(scope)) }
        }

        private val feePaymentRegistry = SwapFeePaymentRegistry()

        private fun AssetExchange.directions(scope: CoroutineScope, chainId: ChainId? = null): Flow<SwapExchangeDirections> {
            val cache = LazyAsyncCache<Unit, List<SwapGraphEdge>>(scope) { availableDirectSwapConnections() }
            return loadSwapDirections(chainId) { cache.getOrCompute(Unit) }
                .onEach { directions ->
                    directions.state.onError { failure ->
                        Log.w("Swaps", "Failed to load directions from ${this::class.simpleName}", failure)
                    }
                }
        }

        fun onChainCatalogue(): Flow<SwapRouteCatalogue> = combineSwapDirections(connections)

        suspend fun catalogue(scope: CoroutineScope): Flow<SwapRouteCatalogue> {
            val external = computationalCache.externalConnections(scope)
            val provider = loadSwapDirections { external.getOrCompute(externalExchange) }
            return combineSwapDirections(connections + provider)
                .onEach { printGraphStats(it.graph) }
        }

        fun getFeePaymentRegistry(): FeePaymentProviderRegistry {
            return feePaymentRegistry
        }

        fun allExchanges(): List<AssetExchange> {
            return buildList {
                addAll(singleChainExchanges.values)
                addAll(multiChainExchanges)
            }
        }

        private inner class SwapFeePaymentRegistry : FeePaymentProviderRegistry {

            private val paymentRegistryOverrides = createFeePaymentOverrides()

            override suspend fun providerFor(chainId: ChainId): FeePaymentProvider {
                return paymentRegistryOverrides.find { it.chain.id == chainId }?.provider
                    ?: defaultFeePaymentProviderRegistry.providerFor(chainId)
            }

            private fun createFeePaymentOverrides(): List<FeePaymentProviderOverride> {
                return buildList {
                    singleChainExchanges.values.onEach { singleChainExchange ->
                        addAll(singleChainExchange.feePaymentOverrides())
                    }

                    multiChainExchanges.onEach { multiChainExchange ->
                        addAll(multiChainExchange.feePaymentOverrides())
                    }
                }
            }
        }
    }

    private data class RouteAccounts(
        val metaId: Long,
        val substrate: AccountIdKey?,
        val ethereum: AccountIdKey?,
        val chainAccounts: Map<ChainId, AccountIdKey>,
    )

    private inner class NodeVisitFilter(
        val computationScope: CoroutineScope,
        val chainsById: ChainsById,
        val selectedAccount: MetaAccount,
        val namespace: String,
    ) : EdgeVisitFilter<SwapGraphEdge> {

        private val feePaymentCapabilityCache: MutableMap<ChainId, FastLookupCustomFeeCapability> = mutableMapOf()

        private val callExecutionType = lazyAsync {
            signerProvider.rootSignerFor(selectedAccount)
                .callExecutionType()
        }

        suspend fun warmUpChain(chainId: ChainId) {
            getFeeCustomFeeCapability(chainId)
        }

        fun forSelection(selectingPay: Boolean): EdgeVisitFilter<SwapGraphEdge> {
            val role = if (selectingPay) SwapAssetRole.PAY else SwapAssetRole.RECEIVE
            return EdgeVisitFilter { edge, previous -> canVisit(edge, previous, role) }
        }

        override suspend fun shouldVisit(edge: SwapGraphEdge, pathPredecessor: SwapGraphEdge?): Boolean {
            return canVisit(edge, pathPredecessor, selecting = null)
        }

        private suspend fun canVisit(edge: SwapGraphEdge, pathPredecessor: SwapGraphEdge?, selecting: SwapAssetRole?): Boolean {
            val chainAndAssetIn = chainsById.chainWithAssetOrNull(edge.from) ?: return false
            val chainAndAssetOut = chainsById.chainWithAssetOrNull(edge.to) ?: return false

            // The picker can add the selected endpoint. Continuing past it would require an existing intermediate account.
            val selectingOrigin = pathPredecessor == null && selecting == SwapAssetRole.PAY
            if (!canUseAccount(chainAndAssetIn.chain, selectingOrigin)) return false
            if (!canUseAccount(chainAndAssetOut.chain, selecting == SwapAssetRole.RECEIVE)) return false

            if (!edge.canExecuteWith(callExecutionType.get())) return false

            // First path segments don't have any extra restrictions
            if (pathPredecessor == null) return true

            // A pool modified by the previous hop can't be entered again in the same route
            if (edge.poolId != null && edge.poolId == pathPredecessor.poolId) return false

            // Second and subsequent edges are subject to checking whether we can execute them one by one immediately
            if (!canExecuteIntermediateEdgeSequentially(edge, pathPredecessor)) return false

            // We don't (yet) handle edges that doesn't allow to transfer whole account balance out
            if (!edge.canTransferOutWholeAccountBalance()) return false

            // Destination asset must be sufficient
            if (!isSufficient(chainAndAssetOut)) return false

            // Since we allow insufficient asset out in paths with length 1, we want to reject paths with length > 1
            // by checking sufficiency of assetIn (which was assetOut in the previous segment)
            if (!isSufficient(chainAndAssetIn)) return false

            // Besides checks above, utility assets don't have any other restrictions
            if (edge.from.isUtility) return true

            // Edge might request us to ignore the default requirement based on its direct predecessor
            if (edge.predecessorHandlesFees(pathPredecessor)) return true

            val feeCapability = getFeeCustomFeeCapability(edge.from.chainId)

            return feeCapability.canPayFeeInNonUtilityToken(edge.from.assetId) &&
                edge.canPayNonNativeFeesInIntermediatePosition()
        }

        private suspend fun canUseAccount(chain: Chain, selecting: Boolean): Boolean {
            return selectedAccount.hasAccountIn(chain) || selecting && selectedAccount.supportsAddingChainAccount(chain)
        }

        private suspend fun canExecuteIntermediateEdgeSequentially(edge: SwapGraphEdge, predecessor: SwapGraphEdge): Boolean {
            // If account can execute operations immediately - we can execute anything sequentially
            if (callExecutionType.get() == CallExecutionType.IMMEDIATE) return true

            // Otherwise it is only possible to do when the edges is merged with predecessor. If it does not - it will require a separate operation
            // And doing a separate operation is not possible since execution type is DELAYED
            return edge.canAppendToPredecessor(predecessor)
        }

        private fun isSufficient(chainAndAsset: ChainWithAsset): Boolean {
            val balance = assetSourceRegistry.sourceFor(chainAndAsset.asset).balance
            return balance.isSelfSufficient(chainAndAsset.asset)
        }

        private suspend fun getFeeCustomFeeCapability(chainId: ChainId): FastLookupCustomFeeCapability {
            return feePaymentCapabilityCache.getOrPut(chainId) {
                createFastLookupFeeCapability(chainId, computationScope)
            }
        }

        private suspend fun createFastLookupFeeCapability(chainId: ChainId, computationScope: CoroutineScope): FastLookupCustomFeeCapability {
            val feePaymentRegistry = exchangeRegistry(computationScope).getFeePaymentRegistry()
            return feePaymentRegistry.providerFor(chainId).fastLookupCustomFeeCapabilityOrDefault()
        }
    }

    private inner class RealSharedSwapSubscriptions(
        private val coroutineScope: CoroutineScope,
    ) : SharedSwapSubscriptions, CoroutineScope by coroutineScope {

        private val blockNumberCache = SharedFlowCache<ChainId, BlockNumber>(coroutineScope) { chainId ->
            chainStateRepository.currentRemoteBlockNumberFlow(chainId)
        }

        override suspend fun blockNumber(chainId: ChainId): Flow<BlockNumber> {
            return blockNumberCache.getOrCompute(chainId)
        }
    }

    companion object {

        internal suspend fun ComputationalCache.externalConnections(scope: CoroutineScope): LazyAsyncCache<AssetExchange.External, List<SwapGraphEdge>> {
            val sessionId = scope.coroutineContext[SwapFlowSession]?.id
            return useCache("SwapService.ExternalDirections:$sessionId", scope) {
                LazyAsyncCache(this) { exchange -> exchange.availableDirectSwapConnections() }
            }
        }
    }
}

internal suspend fun Path<QuotedEdge<SwapGraphEdge>>.executionEstimate(chainStateRepository: ChainStateRepository): SwapExecutionEstimate {
    val times = map { it.edge }.operationPrototypes().map { it.value.maximumExecutionTime() }
    val buffer = if (times.isEmpty()) Duration.ZERO else ADDITIONAL_ESTIMATE_BUFFER
    val terminal = last()
    if (terminal.edge is OnChainSwapEdge) {
        return SwapExecutionEstimate.OnChain(atomicOperationsEstimates = times, additionalBuffer = buffer)
    }

    // A direct deposit gets its own live timer when the order is created.
    val includeDeposit = times.isNotEmpty() && terminal.simulation == ChangeNowSimulation.DISABLED
    return SwapExecutionEstimate.External(
        atomicOperationsEstimates = times,
        additionalBuffer = buffer,
        depositTime = if (includeDeposit) chainStateRepository.estimatedDepositTime(terminal.edge.from.chainId) else null,
        providerTime = terminal.executionTime
    )
}

internal suspend fun ChainStateRepository.estimatedDepositTime(chainId: ChainId): Duration? {
    return runCatchingCancellable { expectedBlockTime(chainId) }
        .onFailure { Log.w("Swaps", "Deposit time estimate unavailable", it) }
        .getOrNull()
}

private typealias QuotedTrade = QuotedPath<SwapGraphEdge>

abstract class BaseSwapGraphEdge(
    val fromAsset: Chain.Asset,
    val toAsset: Chain.Asset
) : OnChainSwapEdge {

    final override val from: FullChainAssetId = fromAsset.fullId

    final override val to: FullChainAssetId = toAsset.fullId
}

internal fun SwapQuoteArgs.calculatePriceImpact(amountIn: Balance, amountOut: Balance): Fraction {
    val fiatIn = tokenIn.planksToFiat(amountIn)
    val fiatOut = tokenOut.planksToFiat(amountOut)
    if (fiatIn.isZero || fiatOut.isZero) return Fraction.ZERO

    return (BigDecimal.ONE - fiatOut / fiatIn).atLeastZero().fractions
}
