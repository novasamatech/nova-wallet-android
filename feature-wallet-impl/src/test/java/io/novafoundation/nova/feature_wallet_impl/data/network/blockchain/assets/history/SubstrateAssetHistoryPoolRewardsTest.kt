package io.novafoundation.nova.feature_wallet_impl.data.network.blockchain.assets.history

import com.google.gson.Gson
import io.novafoundation.nova.common.data.model.PageOffset
import io.novafoundation.nova.common.data.network.subquery.SubQueryResponse
import io.novafoundation.nova.common.utils.Modules
import io.novafoundation.nova.feature_currency_api.domain.model.Currency
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.AssetHistoryPage
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.HISTORY_RUNTIME_WAIT_TIMEOUT
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.realtime.substrate.SubstrateRealtimeOperationFetcher
import io.novafoundation.nova.feature_wallet_api.data.repository.CoinPriceRepository
import io.novafoundation.nova.feature_wallet_api.domain.interfaces.TransactionFilter
import io.novafoundation.nova.feature_wallet_impl.data.network.blockchain.assets.history.utility.NativeAssetHistory
import io.novafoundation.nova.feature_wallet_impl.data.network.model.request.SubqueryHistoryRequest
import io.novafoundation.nova.feature_wallet_impl.data.network.model.response.SubqueryHistoryElementResponse
import io.novafoundation.nova.feature_wallet_impl.data.network.model.response.SubqueryHistoryElementResponse.Query
import io.novafoundation.nova.feature_wallet_impl.data.network.model.response.SubqueryHistoryElementResponse.Query.HistoryElements
import io.novafoundation.nova.feature_wallet_impl.data.network.subquery.SubQueryOperationsApi
import io.novafoundation.nova.feature_wallet_impl.data.storage.TransferCursorStorage
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain.Asset.StakingType
import io.novafoundation.nova.runtime.multiNetwork.exception.DisabledChainException
import io.novafoundation.nova.runtime.multiNetwork.runtime.RuntimeProvider
import io.novafoundation.nova.test_shared.any
import io.novafoundation.nova.test_shared.argThat
import io.novafoundation.nova.test_shared.eq
import io.novafoundation.nova.test_shared.thenSuspendUntilCancelled
import io.novafoundation.nova.test_shared.thenThrowUnsafe
import io.novafoundation.nova.test_shared.whenever
import io.novasama.substrate_sdk_android.runtime.RuntimeSnapshot
import io.novasama.substrate_sdk_android.runtime.metadata.ExtrinsicMetadata
import io.novasama.substrate_sdk_android.runtime.metadata.RuntimeMetadata
import io.novasama.substrate_sdk_android.runtime.metadata.module.Module
import io.novasama.substrate_sdk_android.wsrpc.logging.Logger
import java.math.BigInteger
import java.net.HttpURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import retrofit2.HttpException
import retrofit2.Response

class SubstrateAssetHistoryPoolRewardsTest {

    private val chainRegistry = mock(ChainRegistry::class.java)

    private val runtimeProvider = mock(RuntimeProvider::class.java)

    private val runtime = mock(RuntimeSnapshot::class.java)

    private val realtimeOperationFetcherFactory = mock(SubstrateRealtimeOperationFetcher.Factory::class.java)

    private val subqueryApi = mock(SubQueryOperationsApi::class.java)

    private val cursorStorage = mock(TransferCursorStorage::class.java)

    private val coinPriceRepository = mock(CoinPriceRepository::class.java)

    private val chain = mock(Chain::class.java)

    private val asset = mock(Chain.Asset::class.java)

    private val currency = mock(Currency::class.java)

    private val gson = Gson()

    private val logger = mock(Logger::class.java)

    private val poolRewardsHistoryAvailability = PoolRewardsHistoryAvailability(
        chainRegistry = chainRegistry,
        gson = gson,
        logger = logger
    )

    private val history = NativeAssetHistory(
        chainRegistry = chainRegistry,
        poolRewardsHistoryAvailability = poolRewardsHistoryAvailability,
        realtimeOperationFetcherFactory = realtimeOperationFetcherFactory,
        walletOperationsApi = subqueryApi,
        cursorStorage = cursorStorage,
        coinPriceRepository = coinPriceRepository
    )

    @Before
    fun setup() = runBlocking<Unit> {
        whenever(chain.id).thenReturn(CHAIN_ID)
        whenever(chain.name).thenReturn(CHAIN_NAME)
        whenever(chain.hasSubstrateRuntime).thenReturn(true)
        whenever(chain.externalApis).thenReturn(listOf(Chain.ExternalApi.Transfers.Substrate(HISTORY_URL)))
        whenever(chain.assets).thenReturn(listOf(asset))
        whenever(chain.swap).thenReturn(emptyList())

        whenever(asset.id).thenReturn(UTILITY_ASSET_ID)
        whenever(asset.type).thenReturn(Chain.Asset.Type.Native)
        whenever(asset.staking).thenReturn(emptyList())

        whenever(chainRegistry.getRuntimeProvider(CHAIN_ID)).thenReturn(runtimeProvider)
        whenever(runtimeProvider.get()).thenReturn(runtime)
        runtimeHasModules(Modules.BALANCES, Modules.NOMINATION_POOLS)

        whenever(subqueryApi.getOperationsHistory(eq(HISTORY_URL), any())).thenReturn(emptyHistoryPage())
    }

    @Test
    fun `native token lists pool rewards by the pallet without staking types in the config`() = runTest {
        val page = loadFirstPage()

        verifyRequestedOnce(listOf(POOL_REWARD))
        assertTrue(page.requestedWithPoolRewards)
    }

    @Test
    fun `native token lists pool rewards once when the config also has nomination pools`() = runTest {
        whenever(asset.staking).thenReturn(listOf(StakingType.NOMINATION_POOLS))

        loadFirstPage()

        verifyRequestedOnce(listOf(POOL_REWARD))
    }

    @Test
    fun `runtime without the pallet requests no pool rewards whatever the config says`() = runTest {
        runtimeHasModules(Modules.BALANCES)
        whenever(asset.staking).thenReturn(listOf(StakingType.RELAYCHAIN, StakingType.NOMINATION_POOLS))

        val page = loadFirstPage()

        verifyRequestedOnce(listOf(DIRECT_REWARD))
        assertFalse(page.requestedWithPoolRewards)
    }

    @Test
    fun `other tokens of a network with the pallet request no pool rewards and do not ask for the runtime`() = runTest {
        whenever(asset.id).thenReturn(UTILITY_ASSET_ID + 1)

        val page = loadFirstPage()

        verifyRequestedOnce(emptyList())
        assertFalse(page.requestedWithPoolRewards)
        verify(chainRegistry, never()).getRuntimeProvider(any())
    }

    @Test
    fun `chain without a Substrate runtime is never asked for metadata`() = runTest {
        whenever(chain.hasSubstrateRuntime).thenReturn(false)

        loadFirstPage()

        verifyRequestedOnce(emptyList())
        verify(chainRegistry, never()).getRuntimeProvider(any())
    }

    @Test
    fun `wait for a runtime that is not ready is bounded and the request then goes without pool rewards`() = runTest {
        whenever(runtimeProvider.get()).thenSuspendUntilCancelled()

        val page = loadFirstPage()

        // The runtime never arrives, so the history spends the whole allowed wait and nothing beyond it
        assertEquals(HISTORY_RUNTIME_WAIT_TIMEOUT.inWholeMilliseconds, currentTime)
        verifyRequestedOnce(emptyList())
        assertFalse(page.requestedWithPoolRewards)
    }

    @Test
    fun `disabled chain does not fail the history and the request goes without pool rewards`() = runTest {
        whenever(chainRegistry.getRuntimeProvider(CHAIN_ID)).thenThrowUnsafe(DisabledChainException())

        val page = loadFirstPage()

        verifyRequestedOnce(emptyList())
        assertFalse(page.requestedWithPoolRewards)
    }

    @Test
    fun `cancellation while the runtime is awaited is not turned into a request`() = runTest {
        whenever(chainRegistry.getRuntimeProvider(CHAIN_ID)).thenThrowUnsafe(CancellationException("left the screen"))

        val result = runCatching { loadFirstPage() }

        assertTrue(result.exceptionOrNull() is CancellationException)
        verify(subqueryApi, never()).getOperationsHistory(any(), any())
    }

    @Test
    fun `history source without pool operations in its schema is requested once more without them`() = runTest {
        poolRewardsRequestFailsWith(badRequest(validationFailure(SELECTION_REFUSAL)))

        val page = loadFirstPage()

        verifyRequestedOnce(listOf(POOL_REWARD))
        verifyRequestedOnce(emptyList())
        // The answer came from the repeated request, so the page counts as requested without pool rewards
        assertFalse(page.requestedWithPoolRewards)
    }

    @Test
    fun `absent error next to the refusal is ignored`() = runTest {
        val refusal = mapOf("message" to SELECTION_REFUSAL, "extensions" to mapOf("code" to "GRAPHQL_VALIDATION_FAILED"))
        poolRewardsRequestFailsWith(badRequest(gson.toJson(mapOf("errors" to listOf(null, refusal)))))

        loadFirstPage()

        verifyRequestedOnce(emptyList())
    }

    @Test
    fun `refusal of the pool rewards filter is recognized as well`() = runTest {
        poolRewardsRequestFailsWith(badRequest(validationFailure(FILTER_REFUSAL)))

        loadFirstPage()

        verifyRequestedOnce(emptyList())
    }

    @Test
    fun `refusal followed by a suggestion of another field is recognized as well`() = runTest {
        poolRewardsRequestFailsWith(badRequest(validationFailure("$SELECTION_REFUSAL $SUGGESTION")))

        loadFirstPage()

        verifyRequestedOnce(emptyList())
    }

    @Test
    fun `refusal of the pool rewards filter followed by a suggestion is recognized as well`() = runTest {
        poolRewardsRequestFailsWith(badRequest(validationFailure("$FILTER_REFUSAL $SUGGESTION")))

        loadFirstPage()

        verifyRequestedOnce(emptyList())
    }

    @Test
    fun `repeating the request without pool rewards is logged with the chain and without the source address`() = runTest {
        poolRewardsRequestFailsWith(badRequest(validationFailure(SELECTION_REFUSAL)))

        loadFirstPage()

        verify(logger).log(argThat<String> { message -> CHAIN_NAME in message && HISTORY_URL !in message })
    }

    @Test
    fun `other failures of the history request are not retried`() = runTest {
        val poolRewardsRefusal = validationFailure(SELECTION_REFUSAL)
        val failures = listOf(
            // Another field is refused and pool rewards are only suggested: not a refusal of pool rewards
            badRequest(CAPTURED_SELECTION_REFUSAL_OF_ANOTHER_FIELD),
            badRequest(CAPTURED_FILTER_REFUSAL_OF_ANOTHER_FIELD),
            badRequest(validationFailure("Cannot query field \"swap\" on type \"HistoryElement\".")),
            badRequest(graphQlError("Syntax Error near \"poolReward\".", code = "GRAPHQL_PARSE_FAILED")),
            badRequest("poolReward is not json"),
            badRequest("""{"errors":[null]}"""),
            httpFailure(HttpURLConnection.HTTP_INTERNAL_ERROR, poolRewardsRefusal)
        )

        failures.forEachIndexed { index, failure ->
            poolRewardsRequestFailsWith(failure)

            val result = runCatching { loadFirstPage() }

            assertSame(failure, result.exceptionOrNull())
            // One more request with pool rewards per failure, and never one without them
            verify(subqueryApi, times(index + 1)).getOperationsHistory(
                eq(HISTORY_URL),
                argThat { request -> request.rewardSections() == listOf(POOL_REWARD) }
            )
            verify(subqueryApi, never()).getOperationsHistory(
                eq(HISTORY_URL),
                argThat { request -> request.rewardSections().isEmpty() }
            )
        }
        verify(logger, never()).log(any<String>())
    }

    private suspend fun loadFirstPage(): AssetHistoryPage {
        return history.getOperations(
            pageSize = PAGE_SIZE,
            pageOffset = PageOffset.Loadable.FirstPage,
            filters = TransactionFilter.values().toSet(),
            accountId = ByteArray(32),
            chain = chain,
            chainAsset = asset,
            currency = currency
        )
    }

    private suspend fun verifyRequestedOnce(rewardSections: List<String>) {
        verify(subqueryApi).getOperationsHistory(
            eq(HISTORY_URL),
            argThat { request -> request.rewardSections() == rewardSections }
        )
    }

    private suspend fun poolRewardsRequestFailsWith(failure: HttpException) {
        whenever(
            subqueryApi.getOperationsHistory(
                eq(HISTORY_URL),
                argThat { request -> POOL_REWARD in request.rewardSections() }
            )
        ).thenThrow(failure)
    }

    private fun SubqueryHistoryRequest.rewardSections(): List<String> {
        val requestedNodeFields = query.substringAfter("nodes {").lines().map(String::trim)

        return requestedNodeFields.filter { it == DIRECT_REWARD || it == POOL_REWARD }
    }

    private fun validationFailure(message: String) = graphQlError(message, code = "GRAPHQL_VALIDATION_FAILED")

    private fun graphQlError(message: String, code: String): String {
        val error = mapOf("message" to message, "extensions" to mapOf("code" to code))

        return gson.toJson(mapOf("errors" to listOf(error)))
    }

    private fun badRequest(body: String) = httpFailure(HttpURLConnection.HTTP_BAD_REQUEST, body)

    private fun httpFailure(code: Int, body: String): HttpException {
        val response = Response.error<Any>(code, body.toResponseBody("application/json".toMediaType()))

        return HttpException(response)
    }

    private fun runtimeHasModules(vararg names: String) {
        val modules = names.associateWith { name ->
            Module(name, null, null, null, emptyMap(), emptyMap(), BigInteger.ZERO)
        }
        val metadata = RuntimeMetadata(METADATA_VERSION, modules, ExtrinsicMetadata(EXTRINSIC_VERSION, emptyList()), emptyList())

        whenever(runtime.metadata).thenReturn(metadata)
    }

    private fun emptyHistoryPage(): SubQueryResponse<SubqueryHistoryElementResponse> {
        val pageInfo = HistoryElements.PageInfo(startCursor = "", endCursor = null)

        return SubQueryResponse(SubqueryHistoryElementResponse(Query(HistoryElements(emptyArray(), pageInfo))))
    }

    private companion object {

        const val CHAIN_ID = "chain"
        const val CHAIN_NAME = "Test network"
        const val HISTORY_URL = "https://history.test"
        const val UTILITY_ASSET_ID = 0
        const val PAGE_SIZE = 10
        const val METADATA_VERSION = 15

        const val DIRECT_REWARD = "reward"
        const val POOL_REWARD = "poolReward"

        // The refusal of a field the schema does not have, as a production history source (Polkadot) answered
        // on 2026-12-01 when asked for a deliberately missing field: HTTP 400, extensions.code
        // GRAPHQL_VALIDATION_FAILED, one sentence for the selection and one for the filter, each followed by
        // a suggestion when the schema has a similar name. Here the missing field is poolReward itself.
        const val SELECTION_REFUSAL = """Cannot query field "poolReward" on type "HistoryElement"."""
        const val FILTER_REFUSAL = """Field "poolReward" is not defined by type "HistoryElementFilter"."""
        const val SUGGESTION = """Did you mean "reward"?"""

        // The two answers of that source, verbatim: the missing field was poolRewardMissing
        const val CAPTURED_SELECTION_REFUSAL_OF_ANOTHER_FIELD =
            """{"errors":[{"message":"Cannot query field \"poolRewardMissing\" on type \"HistoryElement\". """ +
                """Did you mean \"poolReward\"?","extensions":{"code":"GRAPHQL_VALIDATION_FAILED"}}]}"""
        const val CAPTURED_FILTER_REFUSAL_OF_ANOTHER_FIELD =
            """{"errors":[{"message":"Field \"poolRewardMissing\" is not defined by type \"HistoryElementFilter\". """ +
                """Did you mean \"poolReward\"?","extensions":{"code":"GRAPHQL_VALIDATION_FAILED"}}]}"""

        val EXTRINSIC_VERSION: BigInteger = BigInteger.valueOf(4)
    }
}
