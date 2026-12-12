package com.lynk.uwb.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lynk.uwb.data.EventSource
import com.lynk.uwb.data.KeyAction
import com.lynk.uwb.data.KeyEventRecord
import com.lynk.uwb.ui.theme.ChipButton
import com.lynk.uwb.ui.theme.DividerLine
import com.lynk.uwb.ui.theme.EmptyPanel
import com.lynk.uwb.ui.theme.GlassCard
import com.lynk.uwb.ui.theme.IconChip
import com.lynk.uwb.ui.theme.LynkColors
import com.lynk.uwb.ui.theme.MetricTile
import com.lynk.uwb.ui.theme.NumericStyle
import com.lynk.uwb.ui.theme.PageHeader
import com.lynk.uwb.ui.theme.SourceBadge
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HistoryScreen(
    state: MainUiState,
    onRefresh: () -> Unit,
    bottomPadding: PaddingValues
) {
    var selectedFilter by remember { mutableStateOf<EventSource?>(null) }
    val allEvents = state.snapshot.events
    val filtered = remember(allEvents, selectedFilter) {
        if (selectedFilter == null) allEvents else allEvents.filter { it.source == selectedFilter }
    }

    val todayPrefix = remember { SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date()) }
    val todayEvents = remember(allEvents) { allEvents.filter { it.timeText.startsWith(todayPrefix) } }
    val uwbCount = remember(allEvents) { allEvents.count { it.source == EventSource.UWB } }
    val volKeyCount = remember(allEvents) { allEvents.count { it.source == EventSource.VOLKEY } }
    val manualCount = remember(allEvents) { allEvents.count { it.source == EventSource.MANUAL } }

    val grouped = remember(filtered) {
        filtered.groupBy { rec ->
            val datePart = rec.timeText.take(10)
            when {
                datePart == todayPrefix -> "今天"
                datePart.length == 10 -> datePart
                else -> "较早记录"
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 12.dp,
            bottom = bottomPadding.calculateBottomPadding() + 96.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            PageHeader(
                title = "解闭锁历史",
                subtitle = "共 ${allEvents.size} 次 · 今日 ${todayEvents.size} 次",
                trailing = {
                    IconChip(
                        icon = Icons.Outlined.Refresh,
                        tint = LynkColors.TextPrimary,
                        loading = state.isLoading,
                        onClick = onRefresh
                    )
                }
            )
        }

        // 来源分布
        item {
            GlassCard {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricTile(
                        label = "今日",
                        value = todayEvents.size.toString(),
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = "伪UWB",
                        value = uwbCount.toString(),
                        valueColor = LynkColors.BadgeUwb,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = "音量键",
                        value = volKeyCount.toString(),
                        valueColor = LynkColors.BadgeVolKey,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = "手动",
                        value = manualCount.toString(),
                        valueColor = LynkColors.BadgeManual,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChipButton(
                        text = "全部 ${allEvents.size}",
                        selected = selectedFilter == null,
                        onClick = { selectedFilter = null }
                    )
                    ChipButton(
                        text = "伪UWB",
                        selected = selectedFilter == EventSource.UWB,
                        onClick = { selectedFilter = EventSource.UWB }
                    )
                    ChipButton(
                        text = "音量键",
                        selected = selectedFilter == EventSource.VOLKEY,
                        onClick = { selectedFilter = EventSource.VOLKEY }
                    )
                    ChipButton(
                        text = "手动",
                        selected = selectedFilter == EventSource.MANUAL,
                        onClick = { selectedFilter = EventSource.MANUAL }
                    )
                }
            }
        }

        if (filtered.isEmpty()) {
            item {
                GlassCard {
                    EmptyPanel(
                        icon = Icons.Outlined.History,
                        title = "暂无解闭锁记录",
                        message = "触发伪 UWB、息屏音量键或 App 手动控制后，会自动记入这里"
                    )
                }
            }
        } else {
            grouped.forEach { (dateLabel, list) ->
                item(key = "header_$dateLabel") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = dateLabel,
                            color = LynkColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(text = "${list.size} 次", color = LynkColors.TextMuted, fontSize = 11.sp)
                    }
                }
                item(key = "card_$dateLabel") {
                    GlassCard(contentPadding = 12.dp) {
                        list.forEachIndexed { index, record ->
                            if (index > 0) {
                                DividerLine(Modifier.padding(horizontal = 2.dp))
                            }
                            EventRow(record)
                        }
                    }
                }
            }
        }

        if (allEvents.isNotEmpty()) {
            item {
                Text(
                    text = "记录来自守护脚本 events.jsonl，与声道日志交叉合并去重",
                    color = LynkColors.TextMuted,
                    fontSize = 10.5.sp,
                    modifier = Modifier.padding(start = 4.dp, top = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun EventRow(record: KeyEventRecord) {
    val isUnlock = record.action == KeyAction.UNLOCK
    val actionColor = if (isUnlock) LynkColors.Blue else LynkColors.Violet
    val sourceColor = when (record.source) {
        EventSource.UWB -> LynkColors.BadgeUwb
        EventSource.VOLKEY -> LynkColors.BadgeVolKey
        EventSource.MANUAL -> LynkColors.BadgeManual
        EventSource.UNKNOWN -> LynkColors.TextMuted
    }

    val meta = buildList {
        if (record.rssi != null) add("${record.rssi} dBm")
        record.posture?.let {
            val p = when (it) {
                "screenoff", "screen_off" -> "熄屏秒开"
                "early_approach" -> "逼近预判秒开"
                "cold_near" -> "冷连近距秒开"
                "instant" -> "贴门秒开"
                "hand", "close" -> "亮屏靠近"
                "pocket" -> "口袋"
                "leave_screenoff" -> "熄屏离车秒锁"
                "leave" -> "离车闭锁"
                else -> it
            }
            add(p)
        }
        if (record.hansWoke) add("Hans 冷唤醒")
        record.note?.let { add(it) }
    }.joinToString(" · ")

    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 9.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            Modifier
                .padding(top = 6.dp)
                .size(7.dp)
                .clip(CircleShape)
                .background(actionColor)
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = record.action.label,
                    color = LynkColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.width(7.dp))
                SourceBadge(label = record.source.label, color = sourceColor)
                if (record.coldRetry) {
                    Spacer(Modifier.width(5.dp))
                    SourceBadge(label = "冷补发", color = LynkColors.Warn)
                }
            }
            Spacer(Modifier.height(3.dp))
            Text(
                text = meta.ifBlank { "直连 :dkservice 广播执行" },
                color = LynkColors.TextMuted,
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = record.timeText.takeLast(8),
            style = NumericStyle,
            color = LynkColors.TextSecondary,
            fontSize = 11.5.sp
        )
    }
}
