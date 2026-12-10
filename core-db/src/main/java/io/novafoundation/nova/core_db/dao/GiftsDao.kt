package io.novafoundation.nova.core_db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import io.novafoundation.nova.core_db.model.GiftLocal
import kotlinx.coroutines.flow.Flow

@Dao
interface GiftsDao {

    @Query("SELECT * from gifts WHERE id = :id")
    suspend fun getGiftById(id: Long): GiftLocal

    @Query("SELECT * from gifts")
    suspend fun getAllGifts(): List<GiftLocal>

    @Query("SELECT * from gifts WHERE id = :id")
    fun observeGiftById(id: Long): Flow<GiftLocal>

    @Query("SELECT * from gifts")
    fun observeAllGifts(): Flow<List<GiftLocal>>

    @Query("SELECT * from gifts WHERE chainId = :chainId AND assetId = :assetId")
    fun observeGiftsByAsset(chainId: String, assetId: Int): Flow<List<GiftLocal>>

    @Insert
    suspend fun createNewGift(giftLocal: GiftLocal): Long

    @Query("UPDATE gifts SET status = :status WHERE id = :id")
    suspend fun setGiftState(id: Long, status: GiftLocal.Status)

    @Query("UPDATE gifts SET status = :updated WHERE id = :id AND status = :expected")
    suspend fun updateGiftState(id: Long, expected: GiftLocal.Status, updated: GiftLocal.Status): Int

    @Query("DELETE FROM gifts WHERE id = :id AND status = :status")
    suspend fun deleteGiftWithStatus(id: Long, status: GiftLocal.Status): Int
}
