package com.example

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.journal.AutoPaperPerformanceFilter
import com.example.data.journal.AutoPaperTradeEntity
import com.example.data.journal.AutoPaperTradeEvaluator
import com.example.data.journal.AutoPaperTradeStatus
import com.example.data.journal.NexusLocalDatabase
import com.example.data.model.Candle
import com.example.data.model.CandleTimeframe
import com.example.data.model.MarketDataStatus
import com.example.data.remote.BinanceFuturesApiClient.HistoricalFundingEntry
import com.example.data.risk.BudgetConfig
import com.example.data.risk.BudgetManagerEngine
import com.example.data.risk.RiskManagerEngine
import com.example.data.scanner.BinanceFuturesScannerEngine
import com.example.data.scanner.HighRewardOpportunityDetector
import com.example.data.scanner.OpportunityPriorityTier
import com.example.data.signal.AiTradingSignalEngine
import com.example.data.signal.SignalDecision
import com.example.data.smc.SmcCalculationEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NexusRulesAndJournalTest {

    private fun makeSeries(
        count: Int,
        startMs: Long,
        intervalMs: Long,
        basePrice: Double,
        step: Double
    ): List<Candle> {
        return (0 until count).map { i ->
            val open = basePrice + i * step
            val close = open + step * 0.6
            val high = maxOf(open, close) + kotlin.math.abs(step) * 0.8 + basePrice * 0.002
            val low = minOf(open, close) - kotlin.math.abs(step) * 0.8 - basePrice * 0.002
            val ot = startMs + i * intervalMs
            Candle(
                openTime = ot,
                open = open,
                high = high,
                low = low,
                close = close,
                volume = 1000.0 + i * 5.0,
                closeTime = ot + intervalMs - 1L
            )
        }
    }

    @Test
    fun item1_and_item2_missingEmaReturnsWaitNeverSubstitutesCurrentPrice() = runBlocking {
        val now = 1_750_000_000_000L
        val c15 = makeSeries(50, now - 51 * 900_000L, 900_000L, 100.0, 0.2)
        val c1h = makeSeries(50, now - 51 * 3_600_000L, 3_600_000L, 100.0, 0.3)
        val c4h = makeSeries(30, now - 31 * 14_400_000L, 14_400_000L, 100.0, 0.5)

        val result = HighRewardOpportunityDetector.scanPair(
            symbol = "BTCUSDT",
            baseAsset = "BTC",
            currentPrice = c15.last().close,
            candles4h = c4h,
            candles1h = c1h,
            candles15m = c15,
            fundingRatePercent = 0.01,
            fundingDataTimestampMs = now,
            referenceTimeMs = now
        )

        assertTrue(result.qualifiedOpportunities.isEmpty())
        assertEquals(OpportunityPriorityTier.WAIT_INSUFFICIENT_STRUCTURE, result.bestDiagnostic.tier)
        assertTrue(
            "Expected missing EMA reason, got: ${result.bestDiagnostic.reason}",
            result.bestDiagnostic.reason.contains("1H EMA200") || result.bestDiagnostic.reason.contains("4H EMA50")
        )
    }

    @Test
    fun item1_requiredCandleCountsAreConfiguredCorrectly() {
        assertEquals(300, HighRewardOpportunityDetector.REQUIRED_FETCH_CANDLES_1H)
        assertEquals(150, HighRewardOpportunityDetector.REQUIRED_FETCH_CANDLES_4H)
        assertEquals(200, HighRewardOpportunityDetector.REQUIRED_FETCH_CANDLES_15M)
        assertEquals(2.0, HighRewardOpportunityDetector.MIN_QUALIFYING_NET_RR, 1e-9)
        assertEquals(4.0, HighRewardOpportunityDetector.PRIORITY_1_TO_4_NET_RR, 1e-9)
        assertEquals(5.0, HighRewardOpportunityDetector.HIGHEST_PRIORITY_NET_RR, 1e-9)
    }

    @Test
    fun item2_trendFilterRejectsLongWhenPriceBelowHtfEma() = runBlocking {
        val now = 1_750_000_000_000L
        // Clear downtrend across 1h=300 and 4h=150
        val c4h = makeSeries(150, now - 151 * 14_400_000L, 14_400_000L, 200.0, -0.5)
        val c1h = makeSeries(300, now - 301 * 3_600_000L, 3_600_000L, 180.0, -0.15)
        val c15 = makeSeries(200, now - 201 * 900_000L, 900_000L, 150.0, -0.05)

        val result = HighRewardOpportunityDetector.scanPair(
            symbol = "ETHUSDT",
            baseAsset = "ETH",
            currentPrice = c15.last().close,
            candles4h = c4h,
            candles1h = c1h,
            candles15m = c15,
            fundingRatePercent = 0.01,
            fundingDataTimestampMs = now,
            referenceTimeMs = now
        )
        assertTrue(result.qualifiedOpportunities.none { it.direction.name == "LONG" })
    }

    @Test
    fun item4_aiSignalNetRrHelperAppliesFeesSlippageAndFunding() {
        val grossOnly = 3.0
        val net = AiTradingSignalEngine.calculateNetRiskRewardAtTarget(
            isLong = true,
            entryPrice = 100.0,
            stopLoss = 99.0,
            takeProfit = 103.0
        )
        assertTrue("Net R:R ($net) must be strictly lower than gross ($grossOnly)", net < grossOnly)
        assertTrue("Net R:R ($net) must remain positive for 1:3 gross setup", net > 2.0)
        assertEquals(2.0, AiTradingSignalEngine.MIN_NET_RR_AT_TP2, 1e-9)
        assertEquals(1.0, AiTradingSignalEngine.MAX_ENTRY_ATR_DISTANCE, 1e-9)
        assertEquals(5, AiTradingSignalEngine.MAX_SUGGESTED_LEVERAGE)
    }

    @Test
    fun item4_aiSignalReturnsNoTradeWhenNoOpposingStructureExists() = runBlocking {
        val now = System.currentTimeMillis()
        // Strictly monotonic rally leaves no opposing swing highs above price
        val candles = makeSeries(120, now - 121 * 3_600_000L, 3_600_000L, 100.0, 1.0)
        val signal = AiTradingSignalEngine.generateSignal(
            symbol = "BTCUSDT",
            assetName = "Bitcoin",
            currentPrice = candles.last().close,
            dataStatus = MarketDataStatus.LIVE,
            dataSourceName = "UnitTest",
            lastUpdatedTime = now,
            primaryTimeframe = CandleTimeframe.H1,
            candles = candles,
            technicalAnalysis = null,
            smcAnalysis = SmcCalculationEngine.analyze("BTCUSDT", "BTC", CandleTimeframe.H1, candles)
        )
        assertEquals(SignalDecision.NO_TRADE, signal.decision)
    }

    @Test
    fun item5_leverageIsCappedAt5xEverywhere() {
        assertEquals(5, BinanceFuturesScannerEngine.MAX_ALLOWED_LEVERAGE)
        assertEquals(5, AiTradingSignalEngine.MAX_SUGGESTED_LEVERAGE)

        val budget = BudgetConfig(
            accountBalanceUsdt = 1000.0,
            maxRiskPerTradeAmount = 10.0,
            maxRiskPercent = 1.0,
            leverageLimit = 20 // user tries 20x
        )
        val calc = BudgetManagerEngine.calculatePlan(
            symbol = "BTCUSDT",
            direction = com.example.data.scanner.FuturesDirection.LONG,
            entryPrice = 100.0,
            stopLossPrice = 98.0,
            takeProfit1Price = 104.0,
            takeProfit2Price = 106.0,
            requestedLeverage = 20,
            budgetConfig = budget
        )
        assertTrue(calc.isValid)
        assertEquals(5, calc.leverageUsed)

        val dummySignal = com.example.data.scanner.FuturesScanSignal(
            symbol = "BTCUSDT",
            baseAsset = "BTC",
            direction = com.example.data.scanner.FuturesDirection.LONG,
            currentPrice = 100.0,
            entryZoneMin = 99.8,
            entryZoneMax = 100.2,
            entryPrice = 100.0,
            stopLoss = 98.0,
            takeProfit1 = 104.0,
            takeProfit2 = 106.0,
            takeProfit3 = 108.0,
            riskRewardRatio = 3.0,
            qualityScore = 95,
            qualityRating = "A+",
            timeframeConfirmations = emptyList(),
            reasonsForEntry = listOf("Test"),
            invalidationCondition = "Close below 98",
            lifecycle = com.example.data.scanner.FuturesSignalLifecycle.ENTRY_CONFIRMED,
            suggestedLeverage = 10
        )
        val eval = RiskManagerEngine.evaluate(
            signal = dummySignal,
            budgetConfig = budget,
            budgetPlan = calc,
            requestedLeverage = 10,
            dailyLedger = com.example.data.risk.DailyRiskLedger()
        )
        assertFalse(eval.canProceedToOrder)
    }

    @Test
    fun item7_evaluatorHandlesNotFilledWithin3Hours() {
        val t0 = 1_750_000_000_000L
        val trade = AutoPaperTradeEntity(
            setupKey = "BTC_LONG_TEST_NF",
            symbol = "BTCUSDT",
            direction = "LONG",
            signalTimeMs = t0,
            entryPrice = 95.0,
            stopLoss = 93.0,
            takeProfit = 101.0,
            sourceEngine = "Futures Scanner"
        )
        val bars = listOf(
            Candle(t0 + 60_000L, 100.0, 101.0, 98.0, 99.0, 10.0, t0 + 119_999L),
            Candle(t0 + 4 * 3_600_000L, 94.0, 96.0, 93.5, 95.0, 10.0, t0 + 4 * 3_600_000L + 59_999L)
        )
        val resolved = AutoPaperTradeEvaluator.evaluateTrade(trade, bars, nowMs = t0 + 5 * 3_600_000L)
        assertEquals(AutoPaperTradeStatus.NOT_FILLED.name, resolved.status)
    }

    @Test
    fun item7_evaluatorCountsSlWhenBothSlAndTpHitSameCandle() {
        val t0 = 1_750_000_000_000L
        val trade = AutoPaperTradeEntity(
            setupKey = "BTC_LONG_SLFIRST",
            symbol = "BTCUSDT",
            direction = "LONG",
            signalTimeMs = t0,
            entryPrice = 100.0,
            stopLoss = 98.0,
            takeProfit = 106.0,
            sourceEngine = "High Reward Detector"
        )
        val bars = listOf(
            Candle(t0 + 60_000L, 100.5, 107.0, 97.5, 105.0, 50.0, t0 + 119_999L)
        )
        val resolved = AutoPaperTradeEvaluator.evaluateTrade(trade, bars, nowMs = t0 + 300_000L)
        assertEquals(AutoPaperTradeStatus.LOSS.name, resolved.status)
        assertTrue((resolved.netR ?: 0.0) < -1.0)
    }

    @Test
    fun item7_evaluatorExpiresAfter3DaysAndComputesRealNetRWithFunding() {
        val t0 = 1_750_000_000_000L
        val trade = AutoPaperTradeEntity(
            setupKey = "SOL_LONG_EXPIRE",
            symbol = "SOLUSDT",
            direction = "LONG",
            signalTimeMs = t0,
            entryPrice = 100.0,
            stopLoss = 95.0,
            takeProfit = 120.0,
            sourceEngine = "AI Signal Engine"
        )
        val openBar = Candle(t0 + 60_000L, 100.0, 101.0, 99.5, 100.5, 20.0, t0 + 119_999L)
        val expiryCloseTime = t0 + AutoPaperTradeEvaluator.MAX_OPEN_DURATION_MS + 120_000L
        val expiryBar = Candle(expiryCloseTime - 59_999L, 103.0, 104.0, 102.0, 103.5, 20.0, expiryCloseTime)
        val funding = listOf(
            HistoricalFundingEntry("SOLUSDT", t0 + 8 * 3_600_000L, 0.0002),
            HistoricalFundingEntry("SOLUSDT", t0 + 16 * 3_600_000L, 0.0002)
        )
        val resolved = AutoPaperTradeEvaluator.evaluateTrade(
            trade = trade,
            candlesSinceSignal = listOf(openBar, expiryBar),
            fundingEvents = funding,
            nowMs = expiryCloseTime + 60_000L
        )
        assertEquals(AutoPaperTradeStatus.EXPIRED.name, resolved.status)
        assertNotNull(resolved.netR)
        assertTrue("Expected positive netR on +3.5% move, got ${resolved.netR}", (resolved.netR ?: -1.0) > 0.0)
        assertTrue("Expected grossR > netR due to fees/slippage/funding", (resolved.grossR ?: 0.0) > (resolved.netR ?: 0.0))

        val summary = AutoPaperTradeEvaluator.computePerformanceSummary(listOf(resolved), AutoPaperPerformanceFilter(), expiryCloseTime)
        assertEquals(1, summary.totalClosed)
        assertEquals(1, summary.expired)
        assertFalse(summary.hasEnoughData)
    }

    @Test
    fun item7_roomDaoDeduplicatesAndKeepsSetupColumnsImmutable() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            NexusLocalDatabase::class.java
        ).allowMainThreadQueries().build()
        try {
            val dao = db.autoPaperTradeDao()
            val t0 = 1_750_000_000_000L
            val key = AutoPaperTradeEvaluator.buildSetupKey("BTCUSDT", "LONG", t0, "Futures Scanner", 100.0, 98.0, 106.0)
            val entity = AutoPaperTradeEntity(
                setupKey = key,
                symbol = "BTCUSDT",
                direction = "LONG",
                signalTimeMs = t0,
                entryPrice = 100.0,
                stopLoss = 98.0,
                takeProfit = 106.0,
                sourceEngine = "Futures Scanner"
            )
            val id1 = dao.insertIgnore(entity)
            val id2 = dao.insertIgnore(entity.copy(entryPrice = 999.0))
            assertTrue(id1 > 0L)
            assertEquals(-1L, id2)

            dao.updateTrackingResult(
                id = id1,
                status = AutoPaperTradeStatus.WIN.name,
                filledTimeMs = t0 + 60_000L,
                filledPrice = 100.0,
                closedTimeMs = t0 + 180_000L,
                closedPrice = 106.0,
                grossR = 3.0,
                netR = 2.85,
                feesFraction = 0.001,
                slippageFraction = 0.0006,
                fundingFraction = 0.0,
                lastEvaluatedCandleCloseMs = t0 + 180_000L,
                evaluationNote = "TP2 hit"
            )

            val saved = dao.getBySetupKey(key)
            assertNotNull(saved)
            assertEquals(100.0, saved!!.entryPrice, 1e-9)
            assertEquals(98.0, saved.stopLoss, 1e-9)
            assertEquals(106.0, saved.takeProfit, 1e-9)
            assertEquals(AutoPaperTradeStatus.WIN.name, saved.status)
        } finally {
            db.close()
        }
    }
}
