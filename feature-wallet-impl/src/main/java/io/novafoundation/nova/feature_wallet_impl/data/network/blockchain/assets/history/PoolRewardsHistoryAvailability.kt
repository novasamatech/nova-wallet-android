package io.novafoundation.nova.feature_wallet_impl.data.network.blockchain.assets.history

import com.google.gson.Gson
import com.google.gson.JsonParseException
import io.novafoundation.nova.common.di.scope.FeatureScope
import io.novafoundation.nova.common.utils.Modules
import io.novafoundation.nova.common.utils.hasModule
import io.novafoundation.nova.feature_wallet_api.data.network.blockhain.assets.history.HISTORY_RUNTIME_WAIT_TIMEOUT
import io.novafoundation.nova.feature_wallet_impl.data.network.model.request.SUBQUERY_POOL_REWARD_SECTION
import io.novafoundation.nova.feature_wallet_impl.data.network.model.response.SubqueryErrorResponse
import io.novafoundation.nova.runtime.ext.isUtilityAsset
import io.novafoundation.nova.runtime.multiNetwork.ChainRegistry
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import io.novafoundation.nova.runtime.multiNetwork.getRuntime
import io.novasama.substrate_sdk_android.runtime.RuntimeSnapshot
import io.novasama.substrate_sdk_android.wsrpc.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import retrofit2.HttpException
import java.io.IOException
import java.net.HttpURLConnection
import javax.inject.Inject

private const val GRAPHQL_VALIDATION_FAILED = "GRAPHQL_VALIDATION_FAILED"

// What follows it only suggests similar names the schema does have; the refused field is named before it
private const val GRAPHQL_SUGGESTION_START = " Did you mean "

/**
 * Decides whether pool rewards and slashes are requested for a token's history.
 *
 * They belong to the history of the native token of every chain whose runtime has nomination pools.
 * The staking types of the chain config only drive the Staking section, so they are not read.
 */
@FeatureScope
class PoolRewardsHistoryAvailability @Inject constructor(
    private val chainRegistry: ChainRegistry,
    private val gson: Gson,
    private val logger: Logger,
) {

    /**
     * The history source does not depend on the chain node, so this never holds the history back for long
     * and never fails it: while the runtime is not known the answer is false, and pool rewards are listed
     * at the next refresh of the history.
     */
    suspend fun arePoolRewardsListed(chain: Chain, chainAsset: Chain.Asset): Boolean {
        // Only a Substrate runtime can carry the pallet, and only such a chain has metadata to look it up in
        if (!chainAsset.isUtilityAsset || !chain.hasSubstrateRuntime) return false

        val runtime = runtimeIfKnown(chain) ?: return false

        return runtime.metadata.hasModule(Modules.NOMINATION_POOLS)
    }

    /**
     * A history source whose schema has no pool operations refuses the whole request that names them.
     * Only that refusal is recognized here; any other failure of the request stays a failure.
     */
    fun arePoolRewardsRefused(chain: Chain, error: HttpException): Boolean {
        if (error.code() != HttpURLConnection.HTTP_BAD_REQUEST) return false

        val poolRewardsRefused = error.graphQlErrors().any { graphQlError ->
            val refusalWithoutSuggestion = graphQlError.message.orEmpty().substringBefore(GRAPHQL_SUGGESTION_START)
            val namesPoolRewards = refusalWithoutSuggestion.contains("\"$SUBQUERY_POOL_REWARD_SECTION\"")

            graphQlError.extensions?.code == GRAPHQL_VALIDATION_FAILED && namesPoolRewards
        }
        if (poolRewardsRefused) {
            logger.log("History source of ${chain.name} has no pool operations, its history is requested without pool rewards")
        }

        return poolRewardsRefused
    }

    private suspend fun runtimeIfKnown(chain: Chain): RuntimeSnapshot? {
        return try {
            val runtime = withTimeoutOrNull(HISTORY_RUNTIME_WAIT_TIMEOUT) { chainRegistry.getRuntime(chain.id) }
            if (runtime == null) {
                logger.log("Runtime of ${chain.name} is not known yet, its history is requested without pool rewards")
            }

            runtime
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.log("Runtime of ${chain.name} is not available, its history is requested without pool rewards")
            logger.log(e)

            null
        }
    }

    /**
     * A body that cannot be read as GraphQL errors is not a recognized refusal: the caller rethrows its exception.
     */
    private fun HttpException.graphQlErrors(): List<SubqueryErrorResponse.Error> {
        val errorResponse = try {
            val errorBody = response()?.errorBody()?.string()

            gson.fromJson(errorBody, SubqueryErrorResponse::class.java)
        } catch (e: IOException) {
            null
        } catch (e: JsonParseException) {
            null
        }

        return errorResponse?.errors.orEmpty().filterNotNull()
    }
}
