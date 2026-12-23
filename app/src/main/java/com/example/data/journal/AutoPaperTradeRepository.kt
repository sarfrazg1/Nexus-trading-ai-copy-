package com.example.data.journal

import android.content.Context
import android.util.Log
import com.example.data.model.CandleTimeframe
import com.example.data.remote.BinanceFuturesApiClient
import com.example.data.scanner.FuturesScanSignal
import com.example.data.scanner.HighRewardOpportunity
import com.example.data.signal.AiTradingSignal
import com.example.data.signal.CentralSignalVerdict
import com.example.data.signal.SignalDecision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Coordinates automatic immutable recording of signals from the scanner, background alerts,
 * and main AI signal engine into Room, and refreshes PENDING/OPEN trades using real 1m candles
 * and historical funding rates.
 */
class AutoPaperTradeRepository(
    private val dao: AutoPaperTradeDao
) {
    private val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    fun observeAllTrades(): Flow<List<AutoPaperTradeEntity>> = dao.observeAll()

    suspend fun getAllTrades(): List<AutoPaperTradeEntity> = dao.getAll()

    suspend fun recordTrade(
        symbol: String,
        direction: String,
        signalTimeMs: Long,
        entryPrice: Double,
        stopLoss: Double,
        takeProfit: Double,
        sourceEngine: String
    ): Long {
        if (!entryPrice.isFinite() || !stopLoss.isFinite() || !takeProfit.isFinite() ||
            entryPrice <= 0.0 || stopLoss <= 0.0 || takeProfit <= 0.0
        ) {
            return -1L
        }
        val normDir = direction.uppercase().trim()
        if (normDir != "LONG" && normDir != "SHORT") return -1L
        val normSym = symbol.uppercase().trim().let { if (it.endsWith("USDT")) it else "${it}USDT" }
        val setupKey = AutoPaperTradeEvaluator.buildSetupKey(
            symbol = normSym,
            direction = normDir,
            signalTimeMs = signalTimeMs,
            sourceEngine = sourceEngine,
            entryPrice = entryPrice,
            stopLoss = stopLoss,
            takeProfit = takeProfit
        )
        return dao.insertIgnore(
            AutoPaperTradeEntity(
                setupKey = setupKey,
                symbol = normSym,
                direction = normDir,
                signalTimeMs = signalTimeMs,
                entryPrice = entryPrice,
                stopLoss = stopLoss,
                takeProfit = takeProfit,
                sourceEngine = sourceEngine.trim()
            )
        )
    }

    fun recordTradeAsync(
        symbol: String,
        direction: String,
        signalTimeMs: Long,
        entryPrice: Double,
        stopLoss: Double,
        takeProfit: Double,
        sourceEngine: String
    ) {
        ioScope.launch {
            try {
                recordTrade(symbol, direction, signalTimeMs, entryPrice, stopLoss, takeProfit, sourceEngine)
            } catch (e: Exception) {
                Log.w(TAG, "Auto paper trade insert skipped for $symbol: ${e.message}")
            }
        }
    }

    fun recordFromFuturesSignal(signal: FuturesScanSignal, sourceEngine: String = "Futures Scanner") {
        if (signal.entryPrice <= 0.0 || signal.stopLoss <= 0.0 || signal.takeProfit2 <= 0.0) return
        // Always exit fully at TP2 for TP1/TP2/TP3 signals
        recordTradeAsync(
            symbol = signal.symbol,
            direction = signal.direction.name,
            signalTimeMs = signal.timestamp,
            entryPrice = signal.entryPrice,
            stopLoss = signal.stopLoss,
            takeProfit = signal.takeProfit2,
            sourceEngine = sourceEngine
        )
    }

    fun recordFromHighReward(opp: HighRewardOpportunity, sourceEngine: String = "High Reward Detector") {
        if (!opp.isQualified || opp.entryPrice <= 0.0 || opp.stopLoss <= 0.0 || opp.takeProfit <= 0.0) return
        recordTradeAsync(
            symbol = opp.symbol,
            direction = opp.direction.name,
            signalTimeMs = opp.detectedAtTimestampMs,
            entryPrice = opp.entryPrice,
            stopLoss = opp.stopLoss,
            takeProfit = opp.takeProfit,
            sourceEngine = sourceEngine
        )
    }

    fun recordFromAiSignal(signal: AiTradingSignal, sourceEngine: String = "AI Signal Engine") {
        val plan = signal.riskPlan ?: return
        if (signal.decision != SignalDecision.LONG && signal.decision != SignalDecision.SHORT) return
        // Always exit fully at TP2 for TP1/TP2/TP3 signals
        recordTradeAsync(
            symbol = signal.symbol,
            direction = signal.decision.name,
            signalTimeMs = signal.timestamp,
            entryPrice = plan.entryPrice,
            stopLoss = plan.stopLoss,
            takeProfit = plan.takeProfit2,
            sourceEngine = sourceEngine
        )
    }

    fun recordFromCentralVerdict(verdict: CentralSignalVerdict, sourceEngine: String = "Central Authority") {
        val dir = verdict.approvedDirection ?: return
        val entry = verdict.entryPrice
        val sl = verdict.stopLoss
        val tp = verdict.takeProfit2.takeIf { it > 0.0 } ?: verdict.takeProfit1
        if (entry <= 0.0 || sl <= 0.0 || tp <= 0.0) return
        val providerLabel = verdict.contributingProviders.firstOrNull()?.displayName ?: sourceEngine
        recordTradeAsync(
            symbol = verdict.symbol,
            direction = dir.name,
            signalTimeMs = verdict.evaluatedAtMs,
            entryPrice = entry,
            stopLoss = sl,
            takeProfit = tp,
            sourceEngine = providerLabel
        )
    }

    suspend fun refreshPendingAndOpenTrades(
        apiClient: BinanceFuturesApiClient,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        val active = dao.getByStatuses(
            listOf(AutoPaperTradeStatus.PENDING.name, AutoPaperTradeStatus.OPEN.name)
        )
        if (active.isEmpty()) return 0

        var updatedCount = 0
        for (trade in active) {
            try {
                val endMs = minOf(nowMs, trade.signalTimeMs + AutoPaperTradeEvaluator.FILL_WINDOW_MS + AutoPaperTradeEvaluator.MAX_OPEN_DURATION_MS + 60_000L)
                val fetchStartMs = if (trade.lastEvaluatedCandleCloseMs > 0L) {
                    maxOf(trade.signalTimeMs, trade.lastEvaluatedCandleCloseMs - 60_000L)
                } else {
                    trade.signalTimeMs
                }
                val candles1m = apiClient.fetchHistoricalCandlesPaginated(
                    symbol = trade.symbol,
                    timeframe = CandleTimeframe.M1,
                    startTimeMs = fetchStartMs,
                    endTimeMs = endMs,
                    maxBars = 5_000
                )
                val funding = if (trade.status == AutoPaperTradeStatus.OPEN.name || candles1m.isNotEmpty()) {
                    apiClient.fetchHistoricalFundingRatesPaginated(
                        symbol = trade.symbol,
                        startTimeMs = trade.signalTimeMs,
                        endTimeMs = endMs
                    )
                } else emptyList()

                val next = AutoPaperTradeEvaluator.evaluateTrade(
                    trade = trade,
                    candlesSinceSignal = candles1m,
                    fundingEvents = funding,
                    nowMs = nowMs
                )
                if (next != trade) {
                    dao.updateTrackingResult(
                        id = next.id,
                        status = next.status,
                        filledTimeMs = next.filledTimeMs,
                        filledPrice = next.filledPrice,
                        closedTimeMs = next.closedTimeMs,
                        closedPrice = next.closedPrice,
                        grossR = next.grossR,
                        netR = next.netR,
                        feesFraction = next.feesFraction,
                        slippageFraction = next.slippageFraction,
                        fundingFraction = next.fundingFraction,
                        lastEvaluatedCandleCloseMs = next.lastEvaluatedCandleCloseMs,
                        evaluationNote = next.evaluationNote
                    )
                    updatedCount++
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to refresh trade #${trade.id} (${trade.symbol}): ${e.message}")
            }
        }
        return updatedCount
    }

    companion object {
        private const val TAG = "AutoPaperTradeRepo"

        @Volatile
        private var instance: AutoPaperTradeRepository? = null

        fun getInstance(context: Context): AutoPaperTradeRepository {
            return instance ?: synchronized(this) {
                instance ?: AutoPaperTradeRepository(
                    NexusLocalDatabase.getInstance(context).autoPaperTradeDao()
                ).also { instance = it }
            }
        }
    }
}
