package io.novafoundation.nova.feature_assets.data.mappers

import io.novafoundation.nova.core_db.model.operation.ExtrinsicTypeJoin
import io.novafoundation.nova.core_db.model.operation.ExtrinsicTypeLocal
import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal
import io.novafoundation.nova.core_db.model.operation.OperationJoin
import io.novafoundation.nova.feature_wallet_api.domain.model.Operation
import io.novafoundation.nova.runtime.ext.ChainIds
import io.novafoundation.nova.runtime.multiNetwork.chain.model.Chain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.math.BigInteger

class ContractFeeMappingTest {

    @Test
    fun `contract history distinguishes an unknown total from zero after storage`() {
        val asset = mock(Chain.Asset::class.java)
        `when`(asset.chainId).thenReturn(ChainIds.BASE)
        val chain = mock(Chain::class.java)
        for (fee in listOf(null, BigInteger.ZERO, BigInteger.TEN)) {
            val content = Operation.Type.Extrinsic.Content.ContractCall(contractAddress = "contract", function = null)
            val type = Operation.Type.Extrinsic(content = content, fee = fee, fiatFee = null)
            val operation = Operation(
                id = "id",
                address = "sender",
                type = type,
                time = 1,
                chainAsset = asset,
                extrinsicHash = "hash",
                status = Operation.Status.COMPLETED
            )
            val stored = mapOperationToOperationLocalDb(operation, OperationBaseLocal.Source.REMOTE)
            val local = stored.type as ExtrinsicTypeLocal
            val extrinsic = ExtrinsicTypeJoin(contentType = local.contentType, module = local.module, call = local.call, fee = local.fee)
            val row = OperationJoin(base = stored.base, transfer = null, directReward = null, poolReward = null, swap = null, extrinsic = extrinsic)
            val restored = mapOperationLocalToOperation(row, asset, chain, coinRate = null)?.type as Operation.Type.Extrinsic

            assertEquals(fee, restored.fee)
            assertNull(restored.fiatFee)
        }
    }
}
