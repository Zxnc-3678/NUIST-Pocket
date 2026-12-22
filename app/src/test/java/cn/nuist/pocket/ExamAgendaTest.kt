package cn.nuist.pocket

import cn.nuist.pocket.data.CourseSlot
import cn.nuist.pocket.data.Exam
import cn.nuist.pocket.data.Period
import cn.nuist.pocket.data.TodoItem
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class ExamAgendaTest {
    private val today = LocalDate.of(2026, 12, 21)
    private val now = today.atTime(10, 0)
    private fun at(hour: Int) = LocalTime.of(hour, 0)
    private val exam = Exam("a", "数学", "", today, at(10), at(12), "", null, null)

    @Test fun countdownSwitchesAtTheStartAndDoesNotInventAnEnd() {
        assertEquals("1 分钟后开考", exam.todayCountdown(now.minusSeconds(1)))
        assertEquals("2 小时后结束", exam.todayCountdown(now))
        assertNull(exam.todayCountdown(now.plusHours(2)))
        assertNull(exam.copy(end = null).todayCountdown(now))
    }

    @Test fun filtersRespectStartAndEndBoundariesAndOnlyFeatureNextOnce() {
        val ended = exam.copy(start = at(9), end = at(10))
        val pending = exam.copy(date = null)
        val next = exam.copy(date = today.plusDays(1))
        val later = exam.copy(date = today.plusDays(2))
        val exams = listOf(later, ended, pending, next, exam)
        assertEquals(ExamAgenda(listOf(exam), next, listOf(later, pending), listOf(ended)),
            examAgenda(exams, now, ExamFilter.ALL))
        assertEquals(ExamAgenda(listOf(exam), next, listOf(later), emptyList()),
            examAgenda(exams, now, ExamFilter.ACTIVE))
        assertEquals(ExamAgenda(emptyList(), null, listOf(pending), emptyList()),
            examAgenda(exams, now, ExamFilter.PENDING))
        assertEquals(ExamAgenda(emptyList(), null, emptyList(), listOf(ended)),
            examAgenda(exams, now, ExamFilter.ENDED))
    }

    @Test fun previewOnlyAppearsTheDayBeforeAndMovesToTimelineOnExamDay() {
        val exams = listOf(exam, exam.copy(date = null))
        assertNull(tomorrowExam(exams, today.minusDays(2)))
        assertEquals(exam, tomorrowExam(exams, today.minusDays(1)))
        assertNull(tomorrowExam(exams, today))
        assertNull(tomorrowExam(exams, today.plusDays(1)))
        assertTrue(dayTimeline(emptyList(), emptyList(), listOf(exam), emptyList()).single() is DayTimelineEntry.Examination)
    }

    @Test fun consecutiveExamDaysStillPreviewTheFirstExamTomorrow() {
        val tomorrow = exam.copy(date = today.plusDays(1))
        val pending = tomorrow.copy(start = null)
        assertEquals(tomorrow, tomorrowExam(listOf(exam, pending, tomorrow.copy(start = at(11)), tomorrow), today))
        assertEquals(pending, tomorrowExam(listOf(exam, pending), today))
    }

    @Test fun timelineUsesKnownStartsAndNeverInfersMissingEnds() {
        val missingEnd = exam.copy(end = null)
        val todo = TodoItem("1", "复习", today, at(9))
        val rows = dayTimeline(emptyList(), listOf(todo.copy(time = null), todo),
            listOf(exam.copy(start = null), missingEnd), emptyList())
        assertEquals(listOf(at(9), at(10)), rows.map { it.time })
        assertEquals(listOf(missingEnd), examAgenda(listOf(missingEnd), today.atTime(23, 0), ExamFilter.PENDING).remaining)
    }

    @Test fun conflictsUseEffectivePeriodsAndExcludeAdjacentOrIncompleteTimes() {
        val course = CourseSlot("1", "", "物理", "", "", 1, 1, 1, setOf(1), null, null, "")
        val periods = listOf(Period(1, at(9), at(11), true))
        val exams = listOf(exam, exam.copy(name = "英语", start = at(11)), exam.copy(end = null),
            exam.copy(start = at(12), end = at(14)))
        val rows = dayTimeline(listOf(course), emptyList(), exams, periods)
        assertEquals(listOf(at(9), at(10), at(10), at(11), at(12)), rows.map { it.time })
        val tests = rows.filterIsInstance<DayTimelineEntry.Examination>()
        assertEquals(listOf("课程「物理」", "考试「英语」"), tests.first().conflicts)
        assertTrue(tests[1].conflicts.isEmpty())
        assertTrue(tests.last().conflicts.isEmpty())
        val noCourses = dayTimeline(emptyList(), emptyList(), listOf(exam), periods).single()
        assertTrue((noCourses as DayTimelineEntry.Examination).conflicts.isEmpty())
    }
}
