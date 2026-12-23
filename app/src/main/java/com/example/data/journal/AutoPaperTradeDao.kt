package com.example.data.journal

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AutoPaperTradeDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(trade: AutoPaperTradeEntity): Long

    @Query("SELECT * FROM auto_paper_trades ORDER BY signalTimeMs DESC")
    fun observeAll(): Flow<List<AutoPaperTradeEntity>>

    @Query("SELECT * FROM auto_paper_trades ORDER BY signalTimeMs DESC")
    suspend fun getAll(): List<AutoPaperTradeEntity>

    @Query("SELECT * FROM auto_paper_trades WHERE status IN (:statuses) ORDER BY signalTimeMs ASC")
    suspend fun getByStatuses(statuses: List<String>): List<AutoPaperTradeEntity>

    @Query("SELECT * FROM auto_paper_trades WHERE setupKey = :setupKey LIMIT 1")
    suspend fun getBySetupKey(setupKey: String): AutoPaperTradeEntity?

    /**
     * Explicit column update that guarantees immutable setup fields
     * (setupKey, symbol, direction, signalTimeMs, entryPrice, stopLoss, takeProfit, sourceEngine)
     * can NEVER be altered after creation.
     */
    @Query(
        """
        UPDATE auto_paper_trades
        SET status = :status,
            filledTimeMs = :filledTimeMs,
            filledPrice = :filledPrice,
            closedTimeMs = :closedTimeMs,
            closedPrice = :closedPrice,
            grossR = :grossR,
            netR = :netR,
            feesFraction = :feesFraction,
            slippageFraction = :slippageFraction,
            fundingFraction = :fundingFraction,
            lastEvaluatedCandleCloseMs = :lastEvaluatedCandleCloseMs,
            evaluationNote = :evaluationNote
        WHERE id = :id
        """
    )
    suspend fun updateTrackingResult(
        id: Long,
        status: String,
        filledTimeMs: Long?,
        filledPrice: Double?,
        closedTimeMs: Long?,
        closedPrice: Double?,
        grossR: Double?,
        netR: Double?,
        feesFraction: Double,
        slippageFraction: Double,
        fundingFraction: Double,
        lastEvaluatedCandleCloseMs: Long,
        evaluationNote: String
    )
}
