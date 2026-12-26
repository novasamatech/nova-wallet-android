package io.novafoundation.nova.feature_gift_impl.data

import io.novafoundation.nova.common.address.AccountIdKey
import io.novafoundation.nova.common.utils.mapList
import io.novafoundation.nova.core_db.dao.GiftsDao
import io.novafoundation.nova.core_db.model.GiftLocal
import io.novafoundation.nova.feature_gift_impl.domain.models.Gift
import io.novafoundation.nova.runtime.multiNetwork.chain.model.FullChainAssetId
import java.math.BigInteger
import java.util.Date
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

interface GiftsRepository {

    suspend fun getGift(giftId: Long): Gift

    suspend fun getGifts(): List<Gift>

    fun observeGift(giftId: Long): Flow<Gift>

    fun observeGifts(): Flow<List<Gift>>

    suspend fun saveNewGift(
        accountIdKey: AccountIdKey,
        amount: BigInteger,
        creatorMetaId: Long,
        fullChainAssetId: FullChainAssetId,
        status: Gift.Status = Gift.Status.PENDING,
        expectedFundingAmount: BigInteger? = null
    ): Long

    suspend fun setGiftState(id: Long, status: Gift.Status)

    suspend fun updateGiftState(id: Long, expected: Gift.Status, updated: Gift.Status)

    suspend fun removeUnfundedGift(id: Long): Boolean
}

class RealGiftsRepository(
    private val giftsDao: GiftsDao
) : GiftsRepository {

    override suspend fun getGift(giftId: Long): Gift {
        return giftsDao.getGiftById(giftId).toDomain()
    }

    override suspend fun getGifts(): List<Gift> {
        return giftsDao.getAllGifts().map { it.toDomain() }
    }

    override fun observeGift(giftId: Long): Flow<Gift> {
        return giftsDao.observeGiftById(giftId)
            .map { it.toDomain() }
    }

    override fun observeGifts(): Flow<List<Gift>> {
        return giftsDao.observeAllGifts()
            .mapList { it.toDomain() }
    }

    override suspend fun saveNewGift(
        accountIdKey: AccountIdKey,
        amount: BigInteger,
        creatorMetaId: Long,
        fullChainAssetId: FullChainAssetId,
        status: Gift.Status,
        expectedFundingAmount: BigInteger?
    ): Long {
        return giftsDao.createNewGift(
            GiftLocal(
                amount = amount,
                expectedFundingAmount = expectedFundingAmount,
                giftAccountId = accountIdKey.value,
                creatorMetaId = creatorMetaId,
                chainId = fullChainAssetId.chainId,
                assetId = fullChainAssetId.assetId,
                status = status.toLocal(),
                creationDate = Date().time
            )
        )
    }

    override suspend fun setGiftState(id: Long, status: Gift.Status) {
        giftsDao.setGiftState(id, status.toLocal())
    }

    override suspend fun updateGiftState(id: Long, expected: Gift.Status, updated: Gift.Status) {
        giftsDao.updateGiftState(id, expected.toLocal(), updated.toLocal())
    }

    override suspend fun removeUnfundedGift(id: Long): Boolean {
        return giftsDao.deleteGiftWithStatus(id, GiftLocal.Status.AWAITING_FUNDING) != 0
    }

    private fun GiftLocal.toDomain() = Gift(
        id = id,
        creatorMetaId = creatorMetaId,
        chainId = chainId,
        giftAccountId = giftAccountId,
        assetId = assetId,
        amount = amount,
        expectedFundingAmount = expectedFundingAmount ?: amount,
        status = when (status) {
            GiftLocal.Status.PENDING -> Gift.Status.PENDING
            GiftLocal.Status.CLAIMED -> Gift.Status.CLAIMED
            GiftLocal.Status.RECLAIMED -> Gift.Status.RECLAIMED
            GiftLocal.Status.AWAITING_FUNDING -> Gift.Status.AWAITING_FUNDING
        },
        creationDate = Date(this.creationDate)
    )

    private fun Gift.Status.toLocal(): GiftLocal.Status {
        return when (this) {
            Gift.Status.PENDING -> GiftLocal.Status.PENDING
            Gift.Status.CLAIMED -> GiftLocal.Status.CLAIMED
            Gift.Status.RECLAIMED -> GiftLocal.Status.RECLAIMED
            Gift.Status.AWAITING_FUNDING -> GiftLocal.Status.AWAITING_FUNDING
        }
    }
}
