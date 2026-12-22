package cn.nuist.pocket

import cn.nuist.pocket.data.Exam
import cn.nuist.pocket.data.ExamState
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.Duration

internal enum class ExamFilter(val title: String) {
    ALL("全部"), ACTIVE("待考试"), PENDING("待安排"), ENDED("已结束")
}

internal data class ExamAgenda(
    val ongoing: List<Exam>,
    val next: Exam?,
    val remaining: List<Exam>,
    val ended: List<Exam>,
)

private val byStart = compareBy<Exam> { it.date ?: LocalDate.MAX }.thenBy { it.start ?: LocalTime.MAX }

internal fun examAgenda(exams: List<Exam>, now: LocalDateTime, filter: ExamFilter): ExamAgenda {
    val groups = exams.sortedWith(byStart).groupBy { it.state(now) }
    val active = filter == ExamFilter.ALL || filter == ExamFilter.ACTIVE
    val upcoming = if (active) groups[ExamState.UPCOMING].orEmpty() else emptyList()
    val pending = if (filter == ExamFilter.ALL || filter == ExamFilter.PENDING) groups[ExamState.UNARRANGED].orEmpty() else emptyList()
    return ExamAgenda(
        ongoing = if (active) groups[ExamState.ONGOING].orEmpty() else emptyList(),
        next = upcoming.firstOrNull(),
        remaining = upcoming.drop(1) + pending,
        ended = if (filter == ExamFilter.ALL || filter == ExamFilter.ENDED) groups[ExamState.ENDED].orEmpty().asReversed() else emptyList(),
    )
}

internal fun Exam.todayCountdown(now: LocalDateTime): String? {
    if (date != now.toLocalDate()) return null
    val target = when (state(now)) {
        ExamState.UPCOMING -> start
        ExamState.ONGOING -> end
        else -> null
    } ?: return null
    val minutes = Duration.between(now.toLocalTime(), target).minusNanos(1).toMinutes() + 1
    val duration = when {
        minutes < 60L -> "$minutes 分钟"
        minutes % 60 == 0L -> "${minutes / 60} 小时"
        else -> "${minutes / 60} 小时 ${minutes % 60} 分钟"
    }
    return duration + if (target == start) "后开考" else "后结束"
}

internal fun tomorrowExam(exams: List<Exam>, today: LocalDate): Exam? {
    val tomorrow = today.plusDays(1)
    return exams.asSequence().filter { it.date == tomorrow }.minWithOrNull(byStart)
}
