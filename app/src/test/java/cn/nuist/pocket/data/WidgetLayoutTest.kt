package cn.nuist.pocket.data

import org.junit.Assert.*
import org.junit.Test

class WidgetLayoutTest {
    @Test fun narrowThreeCellWidgetUsesCompactTimeRow() {
        val policy = widgetLayoutPolicy(203, 337, 1f)
        assertTrue(policy.compact)
        assertTrue(policy.capacity >= 1)
    }
    @Test fun fourAndFiveCellWidgetsKeepCourseRowsCompact() {
        val four = widgetLayoutPolicy(276, 455, 1f)
        val five = widgetLayoutPolicy(349, 455, 1f)
        assertFalse(four.compact); assertFalse(five.compact)
        assertTrue(four.capacity >= 4)
        assertTrue(five.capacity >= 4)
    }
    @Test fun shortWideLandscapeWidgetUsesDenseRows() {
        val policy = widgetLayoutPolicy(554, 184, 1f)
        assertTrue(policy.compact)
        assertEquals(2, policy.capacity)
    }
    @Test fun actualXiaomiFourByFourDimensionsAllowFourCourseRows() {
        // AppWidgetManager reported 346.73526 × 374.73526 dp on the user's launcher.
        assertEquals(4, widgetLayoutPolicy(346, 374, 1f).capacity)
    }
    @Test fun increasingTextSizeReducesCapacityWithinTheSameAllocatedHeight() {
        assertTrue(widgetLayoutPolicy(349, 455, 1.5f).capacity < widgetLayoutPolicy(349, 455, 1f).capacity)
        assertEquals(0, widgetLayoutPolicy(180, 130, 1.5f).capacity)
    }

    @Test fun twoByTwoThroughFiveByFiveKeepSpaceForClasses() {
        val widths = listOf(130, 203, 276, 349)
        val heights = listOf(220, 337, 455, 574)
        for (width in widths) for (height in heights) {
            val layout = widgetTodoLayout(width, height, 1f, courses = 4, todos = 2)
            assertTrue("$width × $height", layout.courseCapacity >= 1)
            assertEquals(height != 220, layout.showSummary)
        }
        assertEquals(1, widgetLayoutPolicy(112, 116, 1f).capacity)
    }
}
