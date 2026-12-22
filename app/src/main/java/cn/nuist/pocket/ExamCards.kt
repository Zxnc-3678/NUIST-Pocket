package cn.nuist.pocket

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.nuist.pocket.data.Exam
import cn.nuist.pocket.data.ExamState
import cn.nuist.pocket.data.examTimeLabel
import java.time.LocalDateTime

internal data class ExamSelection(val exam: Exam, val conflicts: List<String> = emptyList())

internal fun Exam.place() = "${room.ifBlank { "考场待定" }} · 座位 ${seat?.takeIf { it.isNotBlank() } ?: "未提供"}"

@Composable
internal fun ExamCard(
    exam: Exam, now: LocalDateTime, modifier: Modifier = Modifier, timeline: Boolean = false,
    conflicts: List<String> = emptyList(), heading: String? = null, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val state = exam.state(now)
    val ongoing = state == ExamState.ONGOING
    val ended = state == ExamState.ENDED
    val accent = when {
        ongoing -> colors.onPrimaryContainer
        ended -> colors.onSurfaceVariant
        timeline -> colors.tertiary
        else -> colors.primary
    }
    val fill = when {
        ongoing -> colors.primaryContainer
        ended -> colors.surfaceContainerHigh
        heading != null -> colors.surfaceContainerLow
        else -> colors.surface
    }
    val countdown = exam.todayCountdown(now)
    val title = heading ?: when (state) {
        ExamState.ONGOING -> "考试进行中 · $countdown"
        ExamState.ENDED -> "考试已结束"
        ExamState.UPCOMING -> countdown?.let { "考试 · $it" } ?: "待考试"
        ExamState.UNARRANGED -> if (exam.start == null || exam.date == null) "考试时间待安排" else "考试 · 结束时间待定"
    }
    PocketCard(onClick = onClick, modifier = modifier, color = fill,
        border = if (ongoing) BorderStroke(1.dp, colors.primary) else pocketCardBorder()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (ended) 11.dp else 16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (timeline) {
                Column(Modifier.width(62.dp)) {
                    Text(exam.start?.toString() ?: "待定", color = accent, fontWeight = FontWeight.Bold,
                        fontSize = 17.sp, style = tabularTextStyle())
                    Text(exam.end?.toString() ?: "待定", color = accent, fontSize = 12.sp, style = tabularTextStyle())
                }
                Box(Modifier.width(3.dp).height(62.dp).background(accent, CircleShape))
                Spacer(Modifier.width(14.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (ended) 2.dp else 5.dp)) {
                if (ongoing) {
                    Text(title, Modifier.background(colors.primary, CircleShape).padding(horizontal = 9.dp, vertical = 3.dp),
                        color = colors.onPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                } else Text(title, color = accent, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Text(exam.name, color = if (ended || ongoing) accent else colors.onSurface,
                    fontSize = 16.sp, lineHeight = 22.sp, fontWeight = if (ended) FontWeight.Medium else FontWeight.SemiBold)
                if (!timeline) Text(examTimeLabel(exam), color = if (ended || ongoing) accent else colors.onSurface,
                    fontSize = 14.sp, style = tabularTextStyle())
                Text(exam.place(), color = if (ongoing) accent else colors.onSurfaceVariant, fontSize = 13.sp, style = tabularTextStyle())
                if (conflicts.isNotEmpty() && !ended) Text("与${conflicts.joinToString("、")}时间冲突",
                    color = colors.error, fontSize = 12.sp, lineHeight = 17.sp)
            }
        }
    }
}

@Composable
internal fun ExamDetails(selection: ExamSelection, dismiss: () -> Unit) {
    val exam = selection.exam
    AlertDialog(onDismissRequest = dismiss, title = { Text(exam.name) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (exam.batch.isNotBlank()) Text(exam.batch, style = tabularTextStyle())
            Text(examTimeLabel(exam), style = tabularTextStyle())
            Text("考场：${exam.room.ifBlank { "待定" }}")
            Text("座位：${exam.seat?.takeIf { it.isNotBlank() } ?: "未提供"}", style = tabularTextStyle())
            if (selection.conflicts.isNotEmpty()) Text("与${selection.conflicts.joinToString("、")}时间冲突", color = MaterialTheme.colorScheme.error)
            exam.note?.takeIf { it.isNotBlank() }?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text("完成") } })
}
