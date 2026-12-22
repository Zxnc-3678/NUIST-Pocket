package cn.nuist.pocket

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import cn.nuist.pocket.data.*
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.delay

internal data class PocketStartup(
    val periods: List<Period>, val school: LiveSchoolData?, val imported: List<CourseSlot>?,
    val monday: LocalDate, val adjustments: Result<CourseOverrides>,
)

internal fun readStartup(store: PocketStore, cache: SchoolCache, overrides: CourseOverrideStore): PocketStartup {
    val school = cache.load()
    val imported = store.savedCourses()
    val term = school?.semester?.code ?: imported?.firstOrNull()?.semester ?: DEFAULT_LOCAL_SEMESTER
    return PocketStartup(store.periods, school, imported, store.firstMonday(), overrides.loadResult(term))
}

internal data class DemoData(val courses: List<CourseSlot>, val rooms: ClassroomPage, val exams: List<Exam>)

@Composable
internal fun LoadingSchedule() {
    Surface(Modifier.fillMaxSize()) {
        Box(contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    }
}

@Composable
internal fun rememberScheduleClock(
    zone: ZoneId, lifecycle: Lifecycle, periods: List<Period>, courses: List<CourseSlot>, exams: List<Exam>,
): LocalDateTime {
    // Most events are minute-aligned. Keep second-precision boundaries for imported schedules.
    val boundaries = remember(periods, courses, exams) {
        (periods.flatMap { listOf(it.start, it.end) } +
            courses.flatMap { listOfNotNull(it.start, it.end) } +
            exams.flatMap { listOfNotNull(it.start, it.end) })
            .filter { it.second != 0 || it.nano != 0 }.distinct().sorted()
    }
    return produceState(LocalDateTime.now(zone), lifecycle, boundaries) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val current = LocalDateTime.now(zone)
                value = current
                delay(nextScheduleTickMillis(current, boundaries))
            }
        }
    }.value
}
