package io.novafoundation.nova.core_db.dao

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.novafoundation.nova.core_db.model.AssetAndChainId
import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal
import io.novafoundation.nova.core_db.model.operation.OperationLocal
import io.novafoundation.nova.core_db.model.operation.OperationTypeLocal.OperationForeignKey
import io.novafoundation.nova.core_db.model.operation.SwapTypeLocal
import io.novafoundation.nova.core_db.model.operation.TransferTypeLocal
import java.math.BigInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OperationDaoTest : DaoTest<OperationDao>({ it.operationDao() }) {

    @Test
    fun blockchainBatchReplacesPendingByHashAndPreservesRemoteFacts() = runBlocking {
        dao.insert(transfer("hash", OperationBaseLocal.Source.APP))
        val transfers = listOf("hash:transfer:0", "hash:transfer:1").map { transfer(it, OperationBaseLocal.Source.BLOCKCHAIN) }
        dao.insertFromBlockchain("wallet", "chain", 0, transfers)
        assertEquals(transfers.map { it.base.id }.toSet(), dao.observe("wallet", "chain", 0).first().map { it.base.id }.toSet())

        val remote = transfer("remote-id", OperationBaseLocal.Source.REMOTE)
        dao.insertFromRemote("wallet", "chain", 0, listOf(remote))
        dao.insertFromBlockchain("wallet", "chain", 0, transfers)
        assertEquals(listOf("remote-id"), dao.observe("wallet", "chain", 0).first().map { it.base.id })
    }

    @Test
    fun remoteRefreshPreservesOlderPendingSwapUntilItsHashAppears() = runBlocking {
        val input = AssetAndChainId(chainId = "chain", assetId = 0)
        val output = AssetAndChainId(chainId = "chain", assetId = 1)
        val pending = OperationLocal.manualSwap(
            hash = "swap",
            originAddress = "wallet",
            assetId = input,
            fee = SwapTypeLocal.AssetWithAmount(assetId = input, amount = BigInteger.ONE),
            amountIn = SwapTypeLocal.AssetWithAmount(assetId = input, amount = BigInteger.TEN),
            amountOut = SwapTypeLocal.AssetWithAmount(assetId = output, amount = BigInteger.TWO),
            status = OperationBaseLocal.Status.PENDING,
            source = OperationBaseLocal.Source.APP,
        )
        dao.insert(pending)
        dao.insert(transfer("older", OperationBaseLocal.Source.BLOCKCHAIN, hash = "other", time = 1L))
        val newer = transfer("newer", OperationBaseLocal.Source.REMOTE, time = pending.base.time + 1)

        dao.insertFromRemote("wallet", "chain", 0, listOf(newer))

        assertEquals(listOf("swap", "newer"), dao.observe("wallet", "chain", 0).first().map { it.base.id })
        val indexed = transfer("indexed", OperationBaseLocal.Source.REMOTE, hash = "swap", time = pending.base.time)
        dao.insertFromRemote("wallet", "chain", 0, listOf(newer, indexed))
        assertEquals(listOf("newer", "indexed"), dao.observe("wallet", "chain", 0).first().map { it.base.id })
    }

    @Test
    fun lateSubmissionResponseDoesNotDuplicateNetworkOperations() = runBlocking {
        val pending = transfer("hash", OperationBaseLocal.Source.APP)
        val included = transfer("included", OperationBaseLocal.Source.BLOCKCHAIN)
        dao.insertFromBlockchain("wallet", "chain", 0, listOf(included))
        dao.insertPending(pending)
        assertEquals(listOf("included"), dao.observe("wallet", "chain", 0).first().map { it.base.id })

        val indexed = transfer("indexed", OperationBaseLocal.Source.REMOTE)
        dao.insertFromRemote("wallet", "chain", 0, listOf(indexed))
        dao.insertPending(pending)
        assertEquals(listOf("indexed"), dao.observe("wallet", "chain", 0).first().map { it.base.id })
    }

    private fun transfer(id: String, source: OperationBaseLocal.Source, hash: String = "hash", time: Long = 1L): OperationLocal {
        val pending = OperationLocal.manualTransfer(
            hash = hash,
            address = "wallet",
            chainId = "chain",
            chainAssetId = 0,
            amount = BigInteger.TEN,
            senderAddress = "wallet",
            receiverAddress = "destination",
            fee = BigInteger.ONE,
            status = if (source == OperationBaseLocal.Source.APP) OperationBaseLocal.Status.PENDING else OperationBaseLocal.Status.COMPLETED,
            source = source,
        )
        val base = pending.base.copy(id = id, time = time)
        val type = pending.type as TransferTypeLocal
        return OperationLocal(
            base = base,
            type = TransferTypeLocal(
                foreignKey = OperationForeignKey(operationId = id, address = base.address, assetId = base.assetId),
                amount = type.amount,
                sender = type.sender,
                receiver = type.receiver,
                fee = type.fee,
            ),
        )
    }
}
