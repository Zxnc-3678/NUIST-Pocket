package cn.nuist.pocket.data

import java.time.LocalTime
import org.junit.Assert.*
import org.junit.Test

class CourseOverridesTest {
    private val course = CourseSlot("1", "CS", "编程", "甲", "A", 2, 1, 2,
        setOf(1, 2, 3), null, null, "term")
    private val suspended = SessionException(course.originFor(1)!!, SessionAction.SUSPEND)
    private val moved = SessionException(course.originFor(2)!!, SessionAction.RESCHEDULE, 5, 3, 4, 5,
        LocalTime.of(11, 0), LocalTime.of(12, 30), "B")
    private val rules = CourseOverrides(
        mapOf(course.courseKey to CourseAppearanceOverride("程序", "#123456")),
        listOf(suspended, moved).associateBy { it.origin },
        listOf(CustomCourse("manual", "实验", "", "", setOf(4, 2), 5, 7, 8)))

    @Test fun changesAreScopedToOriginalPlacementAndTerm() {
        val other = course.copy(id = "2", firstPeriod = 3, lastPeriod = 4)
        val raw = listOf(course, other, course.copy(semester = "older"))
        val effective = applyCourseOverrides(raw, "term", rules)
        val remaining = effective.single { it.id == "1" }
        assertEquals(setOf(3), remaining.weeks)
        assertFalse(remaining.visibleInTimetableWeek(1))
        assertFalse(remaining.visibleInTimetableWeek(2))
        assertEquals(other.weeks, effective.single { it.id == "2" }.weeks)
        val replacement = effective.single { it.isRescheduled }
        assertTrue(replacement.occurs(5, 3))
        assertFalse(replacement.visibleInTimetableWeek(4))
        assertEquals(moved.origin, replacement.originFor(5))
        assertEquals("B", replacement.room)
        assertEquals("程序", replacement.displayName)
        assertEquals(moved.targetStart, replacement.start)
        assertEquals(setOf(2, 4), effective.single { it.isCustom }.weeks)
        assertEquals(listOf(course, other), applyCourseOverrides(raw, "term", CourseOverrides()))
    }

    @Test fun fullDocumentRoundTripsAndRejectsDamagedSiblingTerms() {
        val terms = mapOf("term" to rules, "older" to CourseOverrides())
        val document = encodeOverrideTerms(terms)
        assertEquals(terms, decodeOverrideTerms(document))
        assertTrue(runCatching { decodeOverrideTerms(document.dropLast(1)) }.isFailure)
        val damaged = document.replace("\"older\":{", "\"older\":{\"unknown\":true,")
        assertTrue(runCatching { decodeOverrideTerms(damaged) }.isFailure)
        assertTrue(runCatching { decodeOverrideTerms(document.replace("\"targetWeekday\":3", "\"targetWeekday\":8")) }.isFailure)
    }

    @Test fun reschedulingOnlyOccurrenceLeavesNoPhantomSource() {
        val result = applyCourseOverrides(listOf(course.copy(weeks = setOf(2))), "term",
            rules.copy(customCourses = emptyList()))
        assertEquals(moved.origin, result.single().rescheduledFrom)
        assertEquals(setOf(5), result.single().weeks)
    }
}
