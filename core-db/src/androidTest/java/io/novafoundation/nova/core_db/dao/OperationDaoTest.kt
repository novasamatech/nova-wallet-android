package io.novafoundation.nova.core_db.dao

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.novafoundation.nova.core_db.model.operation.OperationBaseLocal
import io.novafoundation.nova.core_db.model.operation.OperationLocal
import io.novafoundation.nova.core_db.model.operation.OperationTypeLocal.OperationForeignKey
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

    private fun transfer(id: String, source: OperationBaseLocal.Source): OperationLocal {
        val pending = OperationLocal.manualTransfer(
            hash = "hash",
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
        val base = pending.base.copy(id = id)
        val type = pending.type as TransferTypeLocal
        return OperationLocal(
            base,
            TransferTypeLocal(OperationForeignKey(id, base.address, base.assetId), type.amount, type.sender, type.receiver, type.fee)
        )
    }
}
