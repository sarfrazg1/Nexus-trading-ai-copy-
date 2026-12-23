package com.example.data.journal

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

enum class AutoPaperTradeStatus(val label: String) {
    PENDING("Pending"),
    OPEN("Open"),
    WIN("Win"),
    LOSS("Loss"),
    NOT_FILLED("Not Filled"),
    EXPIRED("Expired");

    val isClosedResult: Boolean
        get() = this == WIN || this == LOSS || this == EXPIRED

    val isTerminal: Boolean
        get() = this == WIN || this == LOSS || this == NOT_FILLED || this == EXPIRED
}

enum class AutoPaperTimeRange(val label: String, val durationMs: Long?) {
    D7("7D", 7L * 24L * 60L * 60L * 1000L),
    D30("30D", 30L * 24L * 60L * 60L * 1000L),
    ALL("All", null)
}

/**
 * Immutable setup columns (setupKey, symbol, direction, signalTimeMs, entryPrice, stopLoss, takeProfit, sourceEngine)
 * are written ONCE via INSERT IGNORE and never updated afterward.
 */
@Entity(
    tableName = "auto_paper_trades",
    indices = [
        Index(value = ["setupKey"], unique = true),
        Index(value = ["status"]),
        Index(value = ["symbol"]),
        Index(value = ["signalTimeMs"])
    ]
)
data class AutoPaperTradeEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val setupKey: String,
    val symbol: String,
    val direction: String, // "LONG" or "SHORT"
    val signalTimeMs: Long,
    val entryPrice: Double,
    val stopLoss: Double,
    val takeProfit: Double, // TP2 for signals with TP1/TP2/TP3
    val sourceEngine: String,
    val status: String = AutoPaperTradeStatus.PENDING.name,
    val filledTimeMs: Long? = null,
    val filledPrice: Double? = null,
    val closedTimeMs: Long? = null,
    val closedPrice: Double? = null,
    val grossR: Double? = null,
    val netR: Double? = null,
    val feesFraction: Double = 0.0,
    val slippageFraction: Double = 0.0,
    val fundingFraction: Double = 0.0,
    val lastEvaluatedCandleCloseMs: Long = 0L,
    val evaluationNote: String = "Awaiting entry fill within 3h window"
)

data class AutoPaperPerformanceFilter(
    val engine: String? = null,
    val symbol: String? = null,
    val direction: String? = null, // "LONG" or "SHORT" or null for all
    val timeRange: AutoPaperTimeRange = AutoPaperTimeRange.ALL
)

data class AutoPaperPerformanceSummary(
    val totalClosed: Int = 0,
    val wins: Int = 0,
    val losses: Int = 0,
    val expired: Int = 0,
    val pendingCount: Int = 0,
    val openCount: Int = 0,
    val notFilledCount: Int = 0,
    val winRatePercent: Double = 0.0,
    val avgNetR: Double = 0.0,
    val totalNetR: Double = 0.0,
    val profitFactor: Double = 0.0,
    val maxDrawdownR: Double = 0.0,
    val hasEnoughData: Boolean = false
) {
    companion object {
        const val MIN_TRADES_FOR_SIGNIFICANCE = 100
    }
}
