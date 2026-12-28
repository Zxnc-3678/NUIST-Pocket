package cn.nuist.pocket.data

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.time.*
import java.io.File
import java.net.URLDecoder

class SchoolDataTest {
    private fun asset(name: String) = File("src/main/assets/$name").readText()
    private fun courseResponse(row: String) = """{"code":"0","datas":{"cxxszhxqkb":{"rows":[$row]}}}"""

    @Test fun weekMaskPreservesLeadingZerosAndGaps() {
        assertEquals(setOf(1, 2, 3, 5, 6, 9, 10, 11, 13, 14, 15, 16),
            SchoolParser.parseWeeks("1110110011101111000000000"))
        assertEquals(setOf(6, 7), SchoolParser.parseWeeks("0000011"))
    }
    @Test(expected = SchoolDataException::class) fun corruptWeekMaskIsRejected() { SchoolParser.parseWeeks("01x1") }
    @Test fun weekBoundaryAndPreTermDoNotRoundTowardZero() {
        val term = Semester("2026-2027-1", LocalDate.of(2026, 8, 31))
        assertEquals(8, term.weekOn(LocalDate.of(2026, 10, 21)))
        assertEquals(0, term.weekOn(LocalDate.of(2026, 8, 30)))
        assertEquals(LocalDate.of(2026, 10, 22), term.dateOf(8, 4))
    }
    @Test fun nullCourseTimesUsePeriodDictionaryAndIncludeLastPeriod() {
        val course = SchoolParser.courses(asset("courses-demo.json")).first()
        assertEquals(LocalTime.of(8, 0) to LocalTime.of(9, 40), course.times(SchoolParser.periods(asset("periods.json"))))
    }
    @Test fun explicitCourseTimesArePreserved() {
        val course = SchoolParser.courses(asset("courses-demo.json")).first { it.id == "demo-6" }
        assertEquals(LocalTime.of(15, 55) to LocalTime.of(17, 35), course.times(emptyList()))
    }
    @Test fun sameCourseWithDifferentSlotsIsNotDeduplicated() {
        val rows = SchoolParser.courses(asset("courses-demo.json"))
        assertEquals(2, rows.count { it.code == "DEMO01" })
    }
    @Test fun unassignedCourseIsKeptButNeverScheduled() {
        val row = SchoolParser.courses(asset("courses-demo.json")).last()
        assertFalse(row.arranged)
        assertFalse(row.occurs(8, 1))
    }
    @Test(expected = SchoolDataException::class) fun reversedPeriodRangeIsRejected() {
        SchoolParser.courses(courseResponse("""{"KCM":"示例","KSJC":"4","JSJC":"2","SKZC":"1"}"""))
    }
    @Test fun persistedCoursesRemoveIdentityFields() {
        val input = courseResponse("""{"KCM":"示例","SKZC":"0001","XH":"IDENTITY_SENTINEL","XM":"PERSON_SENTINEL"}""")
        val saved = SchoolParser.safeCourseJson(SchoolParser.courses(input))
        assertFalse(saved.contains("IDENTITY_SENTINEL")); assertFalse(saved.contains("PERSON_SENTINEL"))
        assertEquals(setOf(4), SchoolParser.courses(saved).single().weeks)
    }
    @Test fun nullAndMalformedOccupancyAreNotFree() {
        listOf(null, "", "undefined", "2_01", "0_01,broken", "0_01,").forEach {
            assertEquals(Occupancy.UNKNOWN, decodeOccupancy(it))
        }
    }
    @Test fun occupancyIncludesAllSources() {
        assertEquals(Occupancy.OCCUPIED, decodeOccupancy("0_01,1_04"))
        assertEquals(Occupancy.NO_MARK, decodeOccupancy("0_01,0_04"))
    }
    @Test fun incompleteOrCorruptRoomRowsCannotBecomeAllDayFree() {
        fun parse(fields: String) = SchoolParser.classrooms(
            """{"code":0,"datas":{"cxjsqk":{"rows":[{"JASDM":"A01",$fields}]}}}"""
        ).rows.single()
        val partial = (1..10).joinToString(",") { "\"JC$it\":null" }
        for (suffix in listOf("", ",\"JC11\":\"\"", ",\"JC11\":\"unexpected\"", ",\"JC11\":{}")) {
            assertEquals(Occupancy.UNKNOWN, parse(partial + suffix).status(1..11))
        }
        val mixed = parse(partial + ""","JC11":"1_01" """)
        assertEquals(Occupancy.UNKNOWN, mixed.status(1..10))
        assertEquals(Occupancy.OCCUPIED, mixed.status(1..11))
    }
    @Test fun explicitEmptyDaySurvivesCachingButMissingCacheFieldsStayUnknown() {
        val fields = (1..11).joinToString(",") { "\"JC$it\":null" }
        val room = SchoolParser.classrooms(
            """{"code":0,"datas":{"cxjsqk":{"rows":[{"JASDM":"A01",$fields}]}}}"""
        ).rows.single()
        val cached = SchoolParser.classroom(SchoolParser.safeClassroomRow(room))
        for (r in listOf(room, cached)) {
            assertEquals(Occupancy.NO_MARK, r.status(1..11))
            assertEquals(Occupancy.UNKNOWN, r.status(12))
            assertEquals("", r.dayOccupancySummary())
        }
        assertEquals(Occupancy.UNKNOWN, SchoolParser.classroom(buildJsonObject {
            put("JASDM", "A01")
            (1..11).forEach { put("JC$it", JsonNull) }
        }).status(1..11))
    }

    @Test fun occupiedSourcesGroupByConsecutivePeriodAndSurviveCache() {
        val room = Classroom("A02", "示例", "A", "", 1, 50, (1..11).associateWith {
            when (it) {
                in 6..8 -> "1_02,0_04"
                in 9..11 -> "0_02,1_04"
                else -> "0_02,0_04"
            }
        })
        for (r in listOf(room, SchoolParser.classroom(SchoolParser.safeClassroomRow(room)))) {
            assertEquals("第6–8节 考试　第9–11节 借用", r.dayOccupancySummary())
            assertEquals(Occupancy.NO_MARK, r.status(1..5))
            assertEquals(Occupancy.OCCUPIED, r.status(5..6))
        }
        val multiple = room.copy(cells = mapOf(1 to "1_07,1_06,0_02,1_05,1_03,1_01,1_01", 3 to "1_99"))
        val restored = SchoolParser.classroom(SchoolParser.safeClassroomRow(multiple))
        assertEquals("教学、调课（待审核）、屏蔽、实验教学、实验借用", restored.occupiedLabels(1))
        assertEquals("其他占用", restored.occupiedLabels(3))
        assertEquals(Occupancy.UNKNOWN, restored.status(2))
    }
    @Test fun syntheticRoomSamplesLoadAndCombineStatusAcrossPeriods() {
        val page = SchoolParser.classrooms(asset("rooms-demo.json"))
        assertEquals(6, page.total); assertEquals(6, page.rows.size)
        val room = page.rows.single { it.code == "DEMO-002" }
        assertEquals(Occupancy.OCCUPIED, room.status(7))
        assertEquals(Occupancy.NO_MARK, room.status(8))
        assertEquals(Occupancy.OCCUPIED, room.status(7..8))
        assertEquals(Occupancy.UNKNOWN, page.rows.single { it.code == "DEMO-001" }.status(1..2))
    }
    @Test fun negativeTotalSizeDoesNotHideExamRows() {
        assertEquals(4, SchoolParser.exams(asset("exams-demo.json")).size)
    }
    @Test fun examsUseOwnTimesAndDifferentiateEndedFromUnarranged() {
        val exams = SchoolParser.exams(asset("exams-demo.json"))
        val now = LocalDateTime.of(2026, 10, 21, 12, 0)
        assertEquals(LocalTime.of(13, 30), exams.first().start)
        assertEquals(ExamState.UPCOMING, exams.first().state(now))
        assertEquals(ExamState.UNARRANGED, exams[2].state(now))
        assertEquals(ExamState.ENDED, exams[3].state(now))
    }
    @Test fun examStartIsInclusiveAndEndIsExclusive() {
        val exam = SchoolParser.exams(asset("exams-demo.json")).first()
        assertEquals(ExamState.ONGOING, exam.state(LocalDateTime.of(2026, 11, 20, 13, 30)))
        assertEquals(ExamState.ENDED, exam.state(LocalDateTime.of(2026, 11, 20, 15, 30)))
    }
    @Test(expected = SchoolDataException::class) fun failedQueryIsNotEmptySuccess() {
        SchoolParser.exams("""{"code":"0","datas":{"cxxsksap":{"extParams":{"code":-1},"rows":[]}}}""")
    }
    @Test(expected = SchoolDataException::class) fun loginHtmlIsNotEmptySuccess() { SchoolParser.exams("<html>Login</html>") }
    @Test fun twelfthPeriodIsPreservedAsDisabled() {
        val periods = SchoolParser.periods(asset("periods.json"))
        assertEquals(12, periods.size); assertFalse(periods.last().enabled)
    }
    @Test fun roomRequestKeepsDateWeekAndQuerySettingConsistent() {
        val request = SchoolRequests.rooms(Semester("2026-2027-1", LocalDate.of(2026, 8, 31)),
            LocalDate.of(2026, 10, 22), "1-202", 2)
        assertEquals("8", request.fields["ZC"]); assertEquals("4", request.fields["XQ"])
        assertEquals("2", request.fields["pageNumber"])
        val query = Json.parseToJsonElement(request.fields.getValue("querySetting")).jsonArray.associate {
            val item = it.jsonObject; item.getValue("name").jsonPrimitive.content to item.getValue("value").jsonPrimitive.content
        }
        for (key in listOf("ZC", "XQ", "RQ", "XNXQDM", "*order")) assertEquals(request.fields[key], query[key])
        assertEquals("1-202", query["JXLDM"])
    }
    @Test fun formEncodingDoesNotTurnSortPlusIntoSpace() {
        val request = SchoolRequests.rooms(Semester("2026-2027-1", LocalDate.of(2026, 8, 31)),
            LocalDate.of(2026, 10, 22), "1-202", 1)
        val fields = request.encodedForm().split('&').associate {
            val (key, value) = it.split('=', limit = 2)
            URLDecoder.decode(key, "UTF-8") to URLDecoder.decode(value, "UTF-8")
        }
        assertEquals("+LC,+JASMC", fields["*order"])
    }
    @Test fun examsKeepNestedFormParameter() {
        val request = SchoolRequests.exams("2026-2027-1")
        assertEquals(setOf("requestParamStr"), request.fields.keys)
        assertEquals("-KSRQ,-KSSJMS", Json.parseToJsonElement(request.fields.getValue("requestParamStr"))
            .jsonObject.getValue("*order").jsonPrimitive.content)
    }
}
