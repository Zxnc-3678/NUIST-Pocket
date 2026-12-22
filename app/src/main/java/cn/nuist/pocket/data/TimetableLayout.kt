package cn.nuist.pocket.data

/** Overlapping alternatives share one tappable block instead of hiding one another. */
data class TimetableBlock(val first: Int, val last: Int, val groups: List<OverviewCourseGroup>)

fun timetableBlocks(courses: List<CourseSlot>, day: Int, week: Int, showInactive: Boolean): List<TimetableBlock> =
    timetableDays(courses, week, showInactive)[day].orEmpty()

internal fun timetableDays(courses: List<CourseSlot>, week: Int, showInactive: Boolean): Map<Int, List<TimetableBlock>> {
    // overviewGroups preserves overviewCourses' weekday / first / last ordering.
    val days = overviewGroups(courses).filter { showInactive || week in it.weeks }.groupBy { it.course.weekday }
    return (1..7).associateWith { sessionBlocks(days[it].orEmpty(), week) }
}

private fun sessionBlocks(groups: List<OverviewCourseGroup>, week: Int): List<TimetableBlock> {
    // Split the visual intervals before grouping overlaps so a morning alternative
    // cannot stretch into the afternoon or appear in its details.
    return listOf(1..4, 5..8, 9..Int.MAX_VALUE).flatMap { session ->
      val blocks = mutableListOf<TimetableBlock>()
      for (group in groups) {
        val first = maxOf(group.course.firstPeriod!!, session.first)
        val last = minOf(group.course.lastPeriod!!, session.last)
        if (first > last) continue
        val previous = blocks.lastOrNull()
        if (previous != null && first <= previous.last) {
            blocks[blocks.lastIndex] = previous.copy(last = maxOf(previous.last, last), groups = previous.groups + group)
        } else blocks += TimetableBlock(first, last, listOf(group))
      }
      blocks.map { block -> block.copy(groups = block.groups.sortedWith(
        compareBy<OverviewCourseGroup> { week !in it.weeks }.thenBy { it.course.firstPeriod }.thenBy { it.course.name })) }
    }
}

fun timetableTop(period: Int, periodHeight: Int = 68): Int =
    (period - 1) * periodHeight + (if (period > 4) 22 else 0) + (if (period > 8) 22 else 0)
fun timetableHeight(first: Int, last: Int, periodHeight: Int = 68): Int =
    timetableTop(last, periodHeight) - timetableTop(first, periodHeight) + periodHeight
