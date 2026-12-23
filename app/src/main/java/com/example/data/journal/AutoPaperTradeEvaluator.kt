package com.example.data.journal

import com.example.data.model.Candle
import com.example.data.remote.BinanceFuturesApiClient.HistoricalFundingEntry
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Pure deterministic trade outcome evaluator for Auto Paper Trading (Item 7) and
 * the 12-Month Exact Backtest (Item 9).
 *
 * Rules:
 * - Entry must be hit within 3 hours of signalTimeMs; otherwise NOT_FILLED.
 * - Evaluated chronologically from closed candles only (1m in live tracking).
 * - If BOTH SL and TP are hit inside the same candle, count SL (conservative worst-case).
 * - If still OPEN after 3 days (72h), mark EXPIRED, close at market price, and compute real net R.
 * - Applies round-trip fees (0.05%/side), slippage (0.03%/side), and funding carry.
 */
object AutoPaperTradeEvaluator {

    const val FILL_WINDOW_MS = 3L * 60L * 60L * 1000L // 3 hours
    const val MAX_OPEN_DURATION_MS = 3L * 24L * 60L * 60L * 1000L // 3 days
    const val FEE_RATE_PER_SIDE = 0.0005 // 0.05%
    const val SLIPPAGE_RATE_PER_SIDE = 0.0003 // 0.03%
    const val DEFAULT_FUNDING_RATE_8H = 0.0001 // 0.01% fallback when historical event unavailable

    fun buildSetupKey(
        symbol: String,
        direction: String,
        signalTimeMs: Long,
        sourceEngine: String,
        entryPrice: Double,
        stopLoss: Double,
        takeProfit: Double
    ): String {
        val normSym = symbol.uppercase().trim().let { if (it.endsWith("USDT")) it else "${it}USDT" }
        val normDir = direction.uppercase().trim()
        val bucket15m = signalTimeMs / (15L * 60L * 1000L)
        val entryBucket = (entryPrice * 10_000.0).roundToLong()
        val slBucket = (stopLoss * 10_000.0).roundToLong()
        val tpBucket = (takeProfit * 10_000.0).roundToLong()
        return "${normSym}_${normDir}_${bucket15m}_${entryBucket}_${slBucket}_${tpBucket}_${sourceEngine.uppercase().trim().replace(" ", "_")}"
    }

    fun evaluateTrade(
        trade: AutoPaperTradeEntity,
        candlesSinceSignal: List<Candle>,
        fundingEvents: List<HistoricalFundingEntry> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        feeRatePerSide: Double = FEE_RATE_PER_SIDE,
        slippageRatePerSide: Double = SLIPPAGE_RATE_PER_SIDE
    ): AutoPaperTradeEntity {
        val currentStatus = runCatching { AutoPaperTradeStatus.valueOf(trade.status) }
            .getOrDefault(AutoPaperTradeStatus.PENDING)
        if (currentStatus.isTerminal) return trade

        val isLong = trade.direction.equals("LONG", ignoreCase = true)
        val slDist = abs(trade.entryPrice - trade.stopLoss)
        if (!trade.entryPrice.isFinite() || !trade.stopLoss.isFinite() || !trade.takeProfit.isFinite() ||
            trade.entryPrice <= 0.0 || slDist <= 0.0
        ) {
            return trade.copy(
                status = AutoPaperTradeStatus.NOT_FILLED.name,
                closedTimeMs = nowMs,
                evaluationNote = "Invalid entry/SL/TP prices — marked NOT FILLED."
            )
        }

        val sortedCandles = candlesSinceSignal
            .filter { it.closeTime <= nowMs && it.closeTime >= trade.signalTimeMs }
            .sortedBy { it.openTime }

        var status = currentStatus
        var filledTimeMs = trade.filledTimeMs
        var filledPrice = trade.filledPrice
        var lastCloseMs = trade.lastEvaluatedCandleCloseMs
        val fillDeadlineMs = trade.signalTimeMs + FILL_WINDOW_MS

        for (candle in sortedCandles) {
            if (candle.closeTime <= trade.lastEvaluatedCandleCloseMs && status == AutoPaperTradeStatus.OPEN) {
                continue
            }
            lastCloseMs = maxOf(lastCloseMs, candle.closeTime)

            if (status == AutoPaperTradeStatus.PENDING) {
                if (candle.openTime > fillDeadlineMs) {
                    return trade.copy(
                        status = AutoPaperTradeStatus.NOT_FILLED.name,
                        closedTimeMs = fillDeadlineMs,
                        lastEvaluatedCandleCloseMs = lastCloseMs,
                        evaluationNote = "Price did not reach entry within 3h fill window."
                    )
                }
                val touchedEntry = candle.low <= trade.entryPrice && candle.high >= trade.entryPrice
                if (!touchedEntry) continue

                status = AutoPaperTradeStatus.OPEN
                filledTimeMs = candle.openTime
                filledPrice = trade.entryPrice
            }

            if (status == AutoPaperTradeStatus.OPEN) {
                val openStart = filledTimeMs ?: candle.openTime
                val expiryDeadlineMs = openStart + MAX_OPEN_DURATION_MS

                val slHit = if (isLong) candle.low <= trade.stopLoss else candle.high >= trade.stopLoss
                val tpHit = if (isLong) candle.high >= trade.takeProfit else candle.low <= trade.takeProfit

                // Conservative rule: if both SL and TP occur in the same candle, count SL
                if (slHit) {
                    return finalizeClosedTrade(
                        trade = trade,
                        finalStatus = AutoPaperTradeStatus.LOSS,
                        filledTimeMs = openStart,
                        filledPrice = filledPrice ?: trade.entryPrice,
                        closedTimeMs = candle.closeTime,
                        closedPrice = trade.stopLoss,
                        lastCloseMs = lastCloseMs,
                        fundingEvents = fundingEvents,
                        feeRatePerSide = feeRatePerSide,
                        slippageRatePerSide = slippageRatePerSide,
                        note = if (tpHit) "Both SL and TP hit in same candle — counted as SL." else "Stop Loss hit."
                    )
                }
                if (tpHit) {
                    return finalizeClosedTrade(
                        trade = trade,
                        finalStatus = AutoPaperTradeStatus.WIN,
                        filledTimeMs = openStart,
                        filledPrice = filledPrice ?: trade.entryPrice,
                        closedTimeMs = candle.closeTime,
                        closedPrice = trade.takeProfit,
                        lastCloseMs = lastCloseMs,
                        fundingEvents = fundingEvents,
                        feeRatePerSide = feeRatePerSide,
                        slippageRatePerSide = slippageRatePerSide,
                        note = "Take Profit (TP2) hit."
                    )
                }
                if (candle.closeTime >= expiryDeadlineMs) {
                    return finalizeClosedTrade(
                        trade = trade,
                        finalStatus = AutoPaperTradeStatus.EXPIRED,
                        filledTimeMs = openStart,
                        filledPrice = filledPrice ?: trade.entryPrice,
                        closedTimeMs = candle.closeTime,
                        closedPrice = candle.close,
                        lastCloseMs = lastCloseMs,
                        fundingEvents = fundingEvents,
                        feeRatePerSide = feeRatePerSide,
                        slippageRatePerSide = slippageRatePerSide,
                        note = "Expired after 3 days open — closed at market price."
                    )
                }
            }
        }

        // If still PENDING past the 3-hour window with no fill
        if (status == AutoPaperTradeStatus.PENDING && nowMs >= fillDeadlineMs) {
            return trade.copy(
                status = AutoPaperTradeStatus.NOT_FILLED.name,
                closedTimeMs = fillDeadlineMs,
                lastEvaluatedCandleCloseMs = lastCloseMs,
                evaluationNote = "Entry not reached within 3h window — marked NOT FILLED."
            )
        }

        // If still OPEN past the 3-day window and we have a latest closed candle
        if (status == AutoPaperTradeStatus.OPEN && filledTimeMs != null && nowMs >= filledTimeMs + MAX_OPEN_DURATION_MS) {
            val latestCandle = sortedCandles.lastOrNull()
            if (latestCandle != null && latestCandle.close > 0.0) {
                return finalizeClosedTrade(
                    trade = trade,
                    finalStatus = AutoPaperTradeStatus.EXPIRED,
                    filledTimeMs = filledTimeMs,
                    filledPrice = filledPrice ?: trade.entryPrice,
                    closedTimeMs = latestCandle.closeTime,
                    closedPrice = latestCandle.close,
                    lastCloseMs = lastCloseMs,
                    fundingEvents = fundingEvents,
                    feeRatePerSide = feeRatePerSide,
                    slippageRatePerSide = slippageRatePerSide,
                    note = "Expired after 3 days open — closed at latest market candle close."
                )
            }
        }

        return trade.copy(
            status = status.name,
            filledTimeMs = filledTimeMs,
            filledPrice = filledPrice,
            lastEvaluatedCandleCloseMs = lastCloseMs,
            evaluationNote = if (status == AutoPaperTradeStatus.OPEN) {
                "Open — monitoring 1m candles for SL/TP/3d expiry."
            } else {
                "Awaiting entry fill within 3h window."
            }
        )
    }

    private fun finalizeClosedTrade(
        trade: AutoPaperTradeEntity,
        finalStatus: AutoPaperTradeStatus,
        filledTimeMs: Long,
        filledPrice: Double,
        closedTimeMs: Long,
        closedPrice: Double,
        lastCloseMs: Long,
        fundingEvents: List<HistoricalFundingEntry>,
        feeRatePerSide: Double,
        slippageRatePerSide: Double,
        note: String
    ): AutoPaperTradeEntity {
        val isLong = trade.direction.equals("LONG", ignoreCase = true)
        val slDist = abs(filledPrice - trade.stopLoss).coerceAtLeast(1e-12)
        val grossPnlMove = if (isLong) closedPrice - filledPrice else filledPrice - closedPrice
        val grossR = grossPnlMove / slDist

        val feesCostPrice = (filledPrice + closedPrice) * feeRatePerSide
        val slippageCostPrice = (filledPrice + closedPrice) * slippageRatePerSide

        val relevantFunding = fundingEvents.filter { it.fundingTimeMs in filledTimeMs..closedTimeMs }
        val signedFundingFraction = if (relevantFunding.isNotEmpty()) {
            relevantFunding.sumOf { ev ->
                if (isLong) ev.fundingRateFraction else -ev.fundingRateFraction
            }
        } else {
            val intervals8h = ((closedTimeMs - filledTimeMs).coerceAtLeast(0L) / (8L * 60L * 60L * 1000L)).toInt()
            if (isLong) intervals8h * DEFAULT_FUNDING_RATE_8H else 0.0
        }
        val fundingCostPrice = filledPrice * signedFundingFraction

        val netPnlMove = grossPnlMove - feesCostPrice - slippageCostPrice - fundingCostPrice
        val netR = netPnlMove / slDist

        return trade.copy(
            status = finalStatus.name,
            filledTimeMs = filledTimeMs,
            filledPrice = filledPrice,
            closedTimeMs = closedTimeMs,
            closedPrice = closedPrice,
            grossR = grossR,
            netR = netR,
            feesFraction = (feesCostPrice / filledPrice),
            slippageFraction = (slippageCostPrice / filledPrice),
            fundingFraction = signedFundingFraction,
            lastEvaluatedCandleCloseMs = lastCloseMs,
            evaluationNote = note
        )
    }

    fun filterTrades(
        trades: List<AutoPaperTradeEntity>,
        filter: AutoPaperPerformanceFilter,
        nowMs: Long = System.currentTimeMillis()
    ): List<AutoPaperTradeEntity> {
        val cutoff = filter.timeRange.durationMs?.let { nowMs - it }
        return trades.filter { t ->
            val engineOk = filter.engine.isNullOrBlank() || filter.engine.equals("All", ignoreCase = true) ||
                t.sourceEngine.equals(filter.engine, ignoreCase = true)
            val symbolOk = filter.symbol.isNullOrBlank() || filter.symbol.equals("All", ignoreCase = true) ||
                t.symbol.equals(filter.symbol, ignoreCase = true)
            val dirOk = filter.direction.isNullOrBlank() || filter.direction.equals("All", ignoreCase = true) ||
                t.direction.equals(filter.direction, ignoreCase = true)
            val ts = t.closedTimeMs ?: t.signalTimeMs
            val timeOk = cutoff == null || ts >= cutoff
            engineOk && symbolOk && dirOk && timeOk
        }
    }

    fun computePerformanceSummary(
        trades: List<AutoPaperTradeEntity>,
        filter: AutoPaperPerformanceFilter = AutoPaperPerformanceFilter(),
        nowMs: Long = System.currentTimeMillis()
    ): AutoPaperPerformanceSummary {
        val filtered = filterTrades(trades, filter, nowMs)
        var wins = 0
        var losses = 0
        var expired = 0
        var pending = 0
        var open = 0
        var notFilled = 0

        val closedTrades = mutableListOf<AutoPaperTradeEntity>()
        for (t in filtered) {
            when (runCatching { AutoPaperTradeStatus.valueOf(t.status) }.getOrNull()) {
                AutoPaperTradeStatus.WIN -> {
                    wins++
                    closedTrades.add(t)
                }
                AutoPaperTradeStatus.LOSS -> {
                    losses++
                    closedTrades.add(t)
                }
                AutoPaperTradeStatus.EXPIRED -> {
                    expired++
                    closedTrades.add(t)
                }
                AutoPaperTradeStatus.PENDING -> pending++
                AutoPaperTradeStatus.OPEN -> open++
                AutoPaperTradeStatus.NOT_FILLED -> notFilled++
                null -> Unit
            }
        }

        val totalClosed = closedTrades.size
        val orderedClosed = closedTrades.sortedBy { it.closedTimeMs ?: it.signalTimeMs }
        val netRList = orderedClosed.map { it.netR ?: 0.0 }
        val totalNetR = netRList.sum()
        val avgNetR = if (totalClosed > 0) totalNetR / totalClosed else 0.0
        val winRate = if (totalClosed > 0) (wins.toDouble() / totalClosed.toDouble()) * 100.0 else 0.0

        val grossWinsR = netRList.filter { it > 0.0 }.sum()
        val grossLossR = abs(netRList.filter { it < 0.0 }.sum())
        val profitFactor = when {
            grossLossR > 1e-9 -> grossWinsR / grossLossR
            grossWinsR > 0.0 -> Double.POSITIVE_INFINITY
            else -> 0.0
        }

        var equity = 0.0
        var peak = 0.0
        var maxDd = 0.0
        for (r in netRList) {
            equity += r
            if (equity > peak) peak = equity
            val dd = peak - equity
            if (dd > maxDd) maxDd = dd
        }

        return AutoPaperPerformanceSummary(
            totalClosed = totalClosed,
            wins = wins,
            losses = losses,
            expired = expired,
            pendingCount = pending,
            openCount = open,
            notFilledCount = notFilled,
            winRatePercent = winRate,
            avgNetR = avgNetR,
            totalNetR = totalNetR,
            profitFactor = profitFactor,
            maxDrawdownR = maxDd,
            hasEnoughData = totalClosed >= AutoPaperPerformanceSummary.MIN_TRADES_FOR_SIGNIFICANCE
        )
    }
}
