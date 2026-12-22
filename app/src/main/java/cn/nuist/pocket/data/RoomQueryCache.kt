package cn.nuist.pocket.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.serialization.json.*
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

internal data class RoomQueryKey(val semester: Semester, val date: LocalDate, val building: StudyBuilding)

internal data class CachedRoomQuery(val key: RoomQueryKey, val result: RoomQueryResult, val fetchedAt: Instant) {
    fun isFresh(now: Instant): Boolean = Duration.between(fetchedAt, now) < Duration.ofMinutes(5)
    fun isRetained(now: Instant): Boolean = Duration.between(fetchedAt, now) < Duration.ofHours(24)
}

internal class RoomQueryCache(context: Context, track: StudentTrack) {
    private val prefs = context.getSharedPreferences("${track.cacheName}_rooms", Context.MODE_PRIVATE)

    fun load(now: Instant): List<CachedRoomQuery> {
        val data = try { prefs.getString("snapshots", null) } catch (_: ClassCastException) { null }
            ?: return emptyList()
        return decodeRoomQueries(data).filter { it.isRetained(now) }
    }

    fun save(result: CachedRoomQuery): List<CachedRoomQuery> {
        val updated = load(result.fetchedAt).updatedWith(result)
        prefs.edit { putString("snapshots", encodeRoomQueries(updated)) }
        return updated
    }

    fun clear() = prefs.edit { clear() }
}

internal fun List<CachedRoomQuery>.updatedWith(result: CachedRoomQuery): List<CachedRoomQuery> =
    (listOf(result) + filter { it.key != result.key && it.isRetained(result.fetchedAt) }).take(18)

internal fun encodeRoomQueries(results: List<CachedRoomQuery>): String = buildJsonArray {
    results.forEach { (key, result, fetchedAt) -> addJsonObject {
        put("semester", key.semester.code)
        put("firstMonday", key.semester.firstMonday.toString())
        put("date", key.date.toString())
        put("building", key.building.name)
        put("fetchedAt", fetchedAt.toEpochMilli())
        putJsonArray("rooms") { result.rooms.forEach { add(SchoolParser.safeClassroomRow(it)) } }
    } }
}.toString()

internal fun decodeRoomQueries(data: String): List<CachedRoomQuery> {
    val entries = try { Json.parseToJsonElement(data).jsonArray }
        catch (_: Exception) { return emptyList() }
        catch (_: StackOverflowError) { return emptyList() }
    return entries.mapNotNull { entry ->
        try { decodeRoomQuery(entry) } catch (_: Exception) { null }
    }.take(18)
}

private fun decodeRoomQuery(element: JsonElement): CachedRoomQuery {
    val entry = element.jsonObject
    val term = Semester(entry.getValue("semester").jsonPrimitive.content,
        LocalDate.parse(entry.getValue("firstMonday").jsonPrimitive.content))
    val date = LocalDate.parse(entry.getValue("date").jsonPrimitive.content)
    val building = StudyBuilding.valueOf(entry.getValue("building").jsonPrimitive.content)
    val rooms = entry.getValue("rooms").jsonArray.map { SchoolParser.classroom(it.jsonObject) }
    val time = Instant.ofEpochMilli(entry.getValue("fetchedAt").jsonPrimitive.long)
    return CachedRoomQuery(RoomQueryKey(term, date, building), RoomQueryResult(rooms, rooms.size, date, building), time)
}
