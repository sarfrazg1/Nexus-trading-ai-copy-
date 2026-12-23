package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.journal.AutoPaperPerformanceFilter
import com.example.data.journal.AutoPaperPerformanceSummary
import com.example.data.journal.AutoPaperTimeRange
import com.example.data.journal.AutoPaperTradeEntity
import com.example.data.journal.AutoPaperTradeEvaluator
import com.example.data.journal.AutoPaperTradeStatus
import com.example.data.timemachine.ExactDetectorBacktestReport
import com.example.ui.theme.NexusTheme
import com.example.util.TimeZoneUtils
import java.util.Locale

@Composable
fun PerformanceScreen(
    trades: List<AutoPaperTradeEntity>,
    isRefreshingTrades: Boolean,
    exactBacktestReport: ExactDetectorBacktestReport?,
    isRunningExactBacktest: Boolean,
    exactBacktestProgress: String?,
    onRefreshTrades: () -> Unit,
    onRun12MonthBacktest: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = NexusTheme.colors
    var selectedEngine by remember { mutableStateOf("All") }
    var selectedSymbol by remember { mutableStateOf("All") }
    var selectedDirection by remember { mutableStateOf("All") }
    var selectedRange by remember { mutableStateOf(AutoPaperTimeRange.ALL) }

    val availableEngines = remember(trades) {
        listOf("All") + trades.map { it.sourceEngine }.filter { it.isNotBlank() }.distinct().sorted()
    }
    val availableSymbols = remember(trades) {
        listOf("All") + trades.map { it.symbol }.filter { it.isNotBlank() }.distinct().sorted()
    }

    val filter = remember(selectedEngine, selectedSymbol, selectedDirection, selectedRange) {
        AutoPaperPerformanceFilter(
            engine = selectedEngine,
            symbol = selectedSymbol,
            direction = selectedDirection,
            timeRange = selectedRange
        )
    }

    val filteredTrades = remember(trades, filter) {
        AutoPaperTradeEvaluator.filterTrades(trades, filter)
    }
    val summary = remember(trades, filter) {
        AutoPaperTradeEvaluator.computePerformanceSummary(trades, filter)
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .testTag("performance_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Analytics,
                        contentDescription = "Performance Analytics",
                        tint = colors.gold,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "Performance Journal",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = colors.textPrimary
                        )
                        Text(
                            text = "Immutable auto paper trades • Fees, slippage & funding included",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textMuted
                        )
                    }
                }
                IconButton(
                    onClick = onRefreshTrades,
                    enabled = !isRefreshingTrades,
                    modifier = Modifier.testTag("performance_refresh_btn")
                ) {
                    if (isRefreshingTrades) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = colors.gold
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh trade outcomes from 1m candles",
                            tint = colors.gold
                        )
                    }
                }
            }
        }

        // Significance Banner (< 100 closed trades)
        if (!summary.hasEnoughData) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.warningOrange.copy(alpha = 0.14f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, colors.warningOrange.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .testTag("not_enough_data_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = "Insufficient sample size warning",
                            tint = colors.warningOrange,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "Not enough data",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = colors.warningOrange
                            )
                            Text(
                                text = "${summary.totalClosed} / ${AutoPaperPerformanceSummary.MIN_TRADES_FOR_SIGNIFICANCE} closed trades recorded (includes Expired). Statistics require 100+ closed trades for reliability.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textPrimary
                            )
                        }
                    }
                }
            }
        }

        // Filters
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChipRow(
                    label = "Timeframe",
                    options = AutoPaperTimeRange.entries.map { it.label },
                    selected = selectedRange.label,
                    onSelect = { lbl ->
                        selectedRange = AutoPaperTimeRange.entries.first { it.label == lbl }
                    },
                    tagPrefix = "perf_range"
                )
                FilterChipRow(
                    label = "Direction",
                    options = listOf("All", "LONG", "SHORT"),
                    selected = selectedDirection,
                    onSelect = { selectedDirection = it },
                    tagPrefix = "perf_dir"
                )
                FilterChipRow(
                    label = "Engine",
                    options = availableEngines,
                    selected = selectedEngine,
                    onSelect = { selectedEngine = it },
                    tagPrefix = "perf_engine"
                )
                FilterChipRow(
                    label = "Symbol",
                    options = availableSymbols,
                    selected = selectedSymbol,
                    onSelect = { selectedSymbol = it },
                    tagPrefix = "perf_symbol"
                )
            }
        }

        // Core Metrics Grid
        item {
            MetricsSummaryCard(
                title = "Auto Paper Results (Closed incl. Expired)",
                summary = summary
            )
        }

        // 12-Month Exact Backtest Card (Full Period vs Last 3 Months Holdout)
        item {
            ExactBacktestSectionCard(
                report = exactBacktestReport,
                isRunning = isRunningExactBacktest,
                progressText = exactBacktestProgress,
                onRunBacktest = onRun12MonthBacktest
            )
        }

        // Trade Ledger Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Recorded Trades (${filteredTrades.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary
                )
                Text(
                    text = "Pending: ${summary.pendingCount} • Open: ${summary.openCount} • No Fill: ${summary.notFilledCount}",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted
                )
            }
        }

        if (filteredTrades.isEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.surface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "No auto paper trades match the current filters yet. Every qualifying signal from the scanner, background alerts, and AI signal engine will be saved here automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            items(filteredTrades, key = { it.id }) { trade ->
                AutoPaperTradeRow(trade = trade)
            }
        }
    }
}

@Composable
private fun FilterChipRow(
    label: String,
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
    tagPrefix: String
) {
    val colors = NexusTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = "$label:",
            style = MaterialTheme.typography.labelSmall,
            color = colors.textMuted,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(end = 2.dp)
        )
        options.forEach { option ->
            val isSelected = option.equals(selected, ignoreCase = true)
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isSelected) colors.gold else colors.surface)
                    .border(
                        width = 1.dp,
                        color = if (isSelected) colors.gold else colors.border,
                        shape = RoundedCornerShape(10.dp)
                    )
                    .clickable { onSelect(option) }
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .testTag("${tagPrefix}_${option.lowercase().replace(" ", "_")}"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = option,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    color = if (isSelected) colors.onGold else colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun MetricsSummaryCard(
    title: String,
    summary: AutoPaperPerformanceSummary
) {
    val colors = NexusTheme.colors
    val pfText = when {
        summary.profitFactor.isInfinite() -> "∞"
        else -> String.format(Locale.US, "%.2f", summary.profitFactor)
    }
    val totalRColor = if (summary.totalNetR >= 0.0) colors.bullishGreen else colors.bearishRed
    val avgRColor = if (summary.avgNetR >= 0.0) colors.bullishGreen else colors.bearishRed

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.surface,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, colors.border.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricTile("Closed Trades", "${summary.totalClosed}", colors.textPrimary, Modifier.weight(1f))
                MetricTile("Wins", "${summary.wins}", colors.bullishGreen, Modifier.weight(1f))
                MetricTile("Losses", "${summary.losses}", colors.bearishRed, Modifier.weight(1f))
                MetricTile("Expired", "${summary.expired}", colors.warningOrange, Modifier.weight(1f))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricTile(
                    "Win Rate",
                    String.format(Locale.US, "%.1f%%", summary.winRatePercent),
                    colors.neutralCyan,
                    Modifier.weight(1f)
                )
                MetricTile(
                    "Avg Net R",
                    String.format(Locale.US, "%+.2fR", summary.avgNetR),
                    avgRColor,
                    Modifier.weight(1f)
                )
                MetricTile(
                    "Total Net R",
                    String.format(Locale.US, "%+.2fR", summary.totalNetR),
                    totalRColor,
                    Modifier.weight(1f)
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricTile("Profit Factor", pfText, colors.gold, Modifier.weight(1f))
                MetricTile(
                    "Max Drawdown",
                    String.format(Locale.US, "-%.2fR", summary.maxDrawdownR),
                    colors.bearishRed,
                    Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun MetricTile(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    val colors = NexusTheme.colors
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(colors.background)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            color = colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ExactBacktestSectionCard(
    report: ExactDetectorBacktestReport?,
    isRunning: Boolean,
    progressText: String?,
    onRunBacktest: () -> Unit
) {
    val colors = NexusTheme.colors
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.surface,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, colors.border.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
            .testTag("exact_backtest_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "12-Month Exact Detector Replay",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary
                    )
                    Text(
                        text = "Uses HighRewardOpportunityDetector + Item 7 rules (zero look-ahead)",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = onRunBacktest,
                    enabled = !isRunning,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.gold),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("run_12m_exact_backtest_btn")
                ) {
                    Text(
                        text = if (isRunning) "Running..." else "Run 12M",
                        color = colors.onGold,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (isRunning && !progressText.isNullOrBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = colors.gold
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = progressText,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted
                    )
                }
            }

            if (report != null) {
                Text(
                    text = "Candle resolution note: ${report.resolutionNote}",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.warningOrange
                )
                MetricsSummaryCard(
                    title = "Full 12-Month Period (${report.symbolsTested.joinToString(", ")})",
                    summary = report.fullPeriodSummary
                )
                MetricsSummaryCard(
                    title = "Last 3 Months Holdout (Untuned)",
                    summary = report.lastThreeMonthsSummary
                )
            }
        }
    }
}

@Composable
private fun AutoPaperTradeRow(trade: AutoPaperTradeEntity) {
    val colors = NexusTheme.colors
    val status = runCatching { AutoPaperTradeStatus.valueOf(trade.status) }.getOrDefault(AutoPaperTradeStatus.PENDING)
    val statusColor = when (status) {
        AutoPaperTradeStatus.WIN -> colors.bullishGreen
        AutoPaperTradeStatus.LOSS -> colors.bearishRed
        AutoPaperTradeStatus.EXPIRED -> colors.warningOrange
        AutoPaperTradeStatus.OPEN -> colors.neutralCyan
        AutoPaperTradeStatus.PENDING -> colors.gold
        AutoPaperTradeStatus.NOT_FILLED -> colors.textMuted
    }
    val dirColor = if (trade.direction.equals("LONG", ignoreCase = true)) colors.bullishGreen else colors.bearishRed
    val netRText = trade.netR?.let { String.format(Locale.US, "%+.2fR", it) } ?: "—"

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.surface,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, colors.border.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = trade.symbol,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary
                    )
                    Text(
                        text = trade.direction,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = dirColor
                    )
                }
                Text(
                    text = "${status.label} • $netRText",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = statusColor
                )
            }
            Text(
                text = String.format(
                    Locale.US,
                    "Entry %.4f | SL %.4f | TP2 %.4f",
                    trade.entryPrice,
                    trade.stopLoss,
                    trade.takeProfit
                ),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textPrimary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = trade.sourceEngine,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted
                )
                Text(
                    text = TimeZoneUtils.formatKarachiTimestamp(trade.signalTimeMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted
                )
            }
            if (trade.evaluationNote.isNotBlank()) {
                Text(
                    text = trade.evaluationNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted
                )
            }
        }
    }
}
