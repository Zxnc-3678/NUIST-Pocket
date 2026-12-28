package cn.nuist.pocket.data

import org.junit.Assert.*
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

class RoomQueryCacheTest {
    private val now = Instant.parse("2026-12-06T05:00:00Z")
    private val term = Semester("2026-2027-1", LocalDate.of(2026, 8, 31))
    private val date = LocalDate.of(2026, 12, 6)

    private fun snapshot(date: LocalDate, time: Instant = now, building: StudyBuilding = StudyBuilding.MINGDE): CachedRoomQuery {
        val room = Classroom("N101", "示例教室", building.code, "普通教室", 1, 60,
            mapOf(1 to "0_01", 2 to "0_01,1_04", 3 to "UNKNOWN_DETAIL"))
        return CachedRoomQuery(RoomQueryKey(term, date, building), RoomQueryResult(listOf(room), 1, date, building), time)
    }

    @Test fun savedResultsRestoreSelectionAndOccupancyWithoutRawCellText() {
        val saved = snapshot(date, building = StudyBuilding.WENDE)
        val json = encodeRoomQueries(listOf(saved))
        val restored = decodeRoomQueries(json).single()
        assertEquals(saved.key, restored.key)
        assertEquals(now, restored.fetchedAt)
        assertEquals(1, restored.result.reportedTotal)
        val room = restored.result.rooms.single()
        assertEquals(60, room.seats)
        assertEquals(Occupancy.NO_MARK, room.status(1))
        assertEquals(Occupancy.OCCUPIED, room.status(2))
        assertEquals(Occupancy.UNKNOWN, room.status(3))
        assertFalse(json.contains("UNKNOWN_DETAIL"))
    }

    @Test fun damagedCacheDropsOnlyUnreadableQueriesAndAllowsRefresh() {
        val saved = snapshot(date)
        val mixed = encodeRoomQueries(listOf(saved)).replaceFirst("[", "[null,{},")
        assertEquals(saved.key, decodeRoomQueries(mixed).single().key)
        assertTrue(decodeRoomQueries(mixed.dropLast(1)).isEmpty())
        assertEquals(listOf(saved), decodeRoomQueries("invalid").updatedWith(saved))
    }

    @Test fun oldCacheWithoutPeriodFieldsIsNotEvidenceOfAvailability() {
        val legacy = encodeRoomQueries(listOf(snapshot(date)))
            .replace(Regex(""","JC\d+":"[01]_\d+""""), "")
        assertFalse(legacy.contains("\"JC"))
        val room = decodeRoomQueries(legacy).single().result.rooms.single()
        assertEquals(Occupancy.UNKNOWN, room.status(1..11))
    }

    @Test fun oldResultsAreMarkedBeforeTheyExpire() {
        val saved = snapshot(date)
        assertTrue(saved.isFresh(now.plusSeconds(299)))
        assertFalse(saved.isFresh(now.plusSeconds(300)))
        assertTrue(saved.isRetained(now.plusSeconds(301)))
        assertFalse(saved.isRetained(now.plus(Duration.ofHours(24))))
    }

    @Test fun refreshReplacesSameKeyRetainsOtherBuildingsAndDropsExpiredRecords() {
        val earlier = snapshot(date, now.minusSeconds(100))
        val otherBuilding = snapshot(date, now.minusSeconds(50), StudyBuilding.WENDE)
        val expired = snapshot(date.minusDays(1), now.minus(Duration.ofHours(25)))
        val latest = snapshot(date)
        assertEquals(listOf(latest, otherBuilding), listOf(earlier, otherBuilding, expired).updatedWith(latest))
        val history = (1L..20).map { snapshot(date.plusDays(it)) }
        assertEquals(listOf(latest) + history.take(17), history.updatedWith(latest))
    }
}
