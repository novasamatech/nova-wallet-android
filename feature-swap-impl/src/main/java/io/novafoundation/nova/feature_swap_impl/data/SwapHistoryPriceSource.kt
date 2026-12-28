package io.novafoundation.nova.feature_swap_impl.data

import android.util.Log
import io.novafoundation.nova.common.di.scope.ScreenScope
import io.novafoundation.nova.common.utils.runCatchingCancellable
import io.novafoundation.nova.feature_currency_api.domain.interfaces.CurrencyRepository
import io.novafoundation.nova.feature_currency_api.domain.model.Currency
import io.novafoundation.nova.feature_wallet_api.domain.ArbitraryTokenUseCase
import io.novafoundation.nova.feature_wallet_api.domain.model.HistoricalToken
import io.novafoundation.nova.runtime.ext.fullId
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@ScreenScope
class SwapHistoryPriceSource @Inject constructor(
    private val arbitraryTokenUseCase: ArbitraryTokenUseCase,
    private val currencyRepository: CurrencyRepository,
) {

    private val tokens = mutableMapOf<Key, HistoricalToken>()

    private val mutex = Mutex()

    fun observe(requests: List<Request>): Flow<Map<Request, HistoricalToken>> = observe(requests, emitPartial = true)

    // Route and fee sheets need a final price or a token fallback before laying out each fee.
    fun observeResolved(requests: List<Request>): Flow<Map<Request, HistoricalToken>> = observe(requests, emitPartial = false)

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observe(requests: List<Request>, emitPartial: Boolean): Flow<Map<Request, HistoricalToken>> = currencyRepository.observeSelectCurrency()
        .distinctUntilChangedBy { it.id }
        .flatMapLatest { currency -> observe(requests.distinct(), currency, emitPartial) }
        .catch { error ->
            Log.w("Swaps", "Could not read the currency for historical prices", error)
            emit(emptyMap())
        }

    private fun observe(requests: List<Request>, currency: Currency, emitPartial: Boolean): Flow<Map<Request, HistoricalToken>> = flow {
        val available = mutex.withLock {
            requests.mapNotNull { request -> tokens[request.key(currency)]?.let { request to it } }
                .toMap().toMutableMap()
        }
        if (emitPartial) emit(available.toMap())

        for (request in requests) {
            if (request in available) continue
            val token = load(request, currency) ?: continue
            if (token.coinRate == null) continue
            available[request] = token
            if (emitPartial) emit(available.toMap())
        }
        if (!emitPartial) emit(available.toMap())
    }

    private suspend fun load(request: Request, currency: Currency): HistoricalToken? = mutex.withLock {
        val key = request.key(currency)
        tokens[key]?.let { return@withLock it }

        val token = runCatchingCancellable {
            arbitraryTokenUseCase.historicalToken(chainAsset = request.asset, at = key.timestampSeconds.seconds)
        }.onFailure { error ->
            Log.w("Swaps", "Could not load historical swap price", error)
        }.getOrNull() ?: return@withLock null

        // The shared token use case can swallow cancellation while reading an optional coin rate.
        currentCoroutineContext().ensureActive()
        if (token.currency.id != currency.id || currencyRepository.getSelectedCurrency().id != currency.id) return@withLock null

        if (token.coinRate != null) tokens[key] = token
        token
    }

    private fun Request.key(currency: Currency) = Key(
        asset = asset.fullId,
        currencyId = currency.id,
        timestampSeconds = timestampMillis.milliseconds.inWholeSeconds,
    )

    data class Request(val asset: Chain.Asset, val timestampMillis: Long)

    private data class Key(val asset: FullChainAssetId, val currencyId: Int, val timestampSeconds: Long)
}
