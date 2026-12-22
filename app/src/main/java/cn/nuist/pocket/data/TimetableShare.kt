package cn.nuist.pocket.data

import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.Reader
import java.time.LocalDate
import java.time.LocalTime
import java.util.Base64
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

internal const val MAX_SHARE_PAYLOAD = 256 * 1024
internal const val MAX_SHARE_JSON_BYTES = 1024 * 1024
internal const val MAX_QR_PARTS = 32
private const val MAX_FRAME_LENGTH = MAX_SHARE_PAYLOAD + 128

/** Only timetable data travels in the code; school credentials and personal todos do not. */
internal fun encodeSharedTimetable(schedule: WidgetSchedule): String {
    require(schedule.courses.size <= 1024 && schedule.periods.size <= 64 && schedule.suspendedDates.size <= 1024)
    require(schedule.courses.all { course -> course.weeks.all { it in 1..64 } })
    val json = buildJsonObject {
        put("semester", schedule.semester.code)
        put("firstMonday", schedule.semester.firstMonday.toString())
        put("courses", Json.parseToJsonElement(SchoolParser.safeCourseJson(schedule.courses)))
        putJsonArray("periods") { schedule.periods.forEach { period -> addJsonObject {
            put("number", period.number); put("start", period.start.toString()); put("end", period.end.toString()); put("enabled", period.enabled)
        } } }
        putJsonArray("suspendedDates") { schedule.suspendedDates.sorted().forEach { add(it.toString()) } }
    }.toString()
    val output = ByteArrayOutputStream()
    val bytes = json.toByteArray(Charsets.UTF_8)
    require(bytes.size <= MAX_SHARE_JSON_BYTES)
    GZIPOutputStream(output).use { it.write(bytes) }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(output.toByteArray())
        .also { require(it.length <= MAX_SHARE_PAYLOAD) }
}

internal fun decodeSharedTimetable(payload: String): WidgetSchedule {
    require(payload.length in 1..MAX_SHARE_PAYLOAD)
    val bytes = Base64.getUrlDecoder().decode(payload)
    val output = ByteArrayOutputStream()
    GZIPInputStream(bytes.inputStream()).use { input ->
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            require(n > 0 && output.size() + n <= MAX_SHARE_JSON_BYTES)
            output.write(buffer, 0, n)
        }
    }
    val text = output.toByteArray().decodeToString(throwOnInvalidSequence = true)
    val json = Json.parseToJsonElement(text).jsonObject
    val semester = Semester(json.getValue("semester").jsonPrimitive.content, LocalDate.parse(json.getValue("firstMonday").jsonPrimitive.content))
    require(semester.firstMonday.year in 1900..2200)
    require(json.getValue("periods").jsonArray.size <= 64 && json.getValue("suspendedDates").jsonArray.size <= 1024)
    val periods = json.getValue("periods").jsonArray.map { item ->
        val p = item.jsonObject
        Period(p.getValue("number").jsonPrimitive.int, LocalTime.parse(p.getValue("start").jsonPrimitive.content),
            LocalTime.parse(p.getValue("end").jsonPrimitive.content), p.getValue("enabled").jsonPrimitive.boolean)
    }
    require(periods.all { it.number in 1..64 && it.start < it.end })
    val courseData = json.getValue("courses").jsonObject
    val rows = courseData.getValue("datas").jsonObject.getValue("cxxszhxqkb").jsonObject.getValue("rows").jsonArray
    require(rows.size <= 1024)
    val courses = SchoolParser.courses(courseData.toString())
    require(courses.all { (it.lastPeriod ?: 1) <= 64 && (it.firstPeriod ?: 1) <= 64 })
    return WidgetSchedule(semester, courses, periods, "收到的课表",
        suspendedDates = json.getValue("suspendedDates").jsonArray.map { LocalDate.parse(it.jsonPrimitive.content) }.toSet())
}

internal fun readSharedTimetable(payload: String): WidgetSchedule? =
    runCatching { decodeSharedTimetable(payload) }.getOrNull()

internal const val TIMETABLE_SHARE_LIFETIME_MS = 30 * 60_000L
internal const val TIMETABLE_QR_PART_SIZE = 2600
internal fun timetableShareFrames(payload: String, now: Long = System.currentTimeMillis()): List<String> {
    require(payload.length in 1..TIMETABLE_QR_PART_SIZE * MAX_QR_PARTS)
    val parts = payload.chunked(TIMETABLE_QR_PART_SIZE)
    val id = UUID.randomUUID().toString()
    val expiresAt = now + TIMETABLE_SHARE_LIFETIME_MS
    return parts.mapIndexed { index, part -> "NP1|$id|$expiresAt|${parts.size}|$index|$part" }
}

/** The same time-limited payload in one file, independent of QR capacity. */
internal fun timetableShareFile(payload: String, now: Long = System.currentTimeMillis()): String {
    require(payload.length in 1..MAX_SHARE_PAYLOAD)
    return "NP1|${UUID.randomUUID()}|${now + TIMETABLE_SHARE_LIFETIME_MS}|1|0|$payload"
}

internal fun readTimetableShareFrame(reader: Reader): String? {
    val prefix = "NP1|"
    if (!prefix.all { reader.read() == it.code }) return null
    val frame = StringBuilder(prefix)
    val buffer = CharArray(4096)
    while (true) {
        val count = reader.read(buffer)
        if (count < 0) return frame.toString()
        if (count == 0 || frame.length + count > MAX_FRAME_LENGTH) return null
        frame.append(buffer, 0, count)
    }
}

internal class TimetableShareCollector {
    private var id = ""
    private var count = 0
    private var expiresAt = 0L
    private val parts = mutableMapOf<Int, String>()
    val received: Int get() = parts.size
    val total: Int get() = count
    var expired: Boolean = false
        private set
    var invalid: Boolean = false
        private set
    fun accept(frame: String, now: Long = System.currentTimeMillis()): String? {
        expired = false
        invalid = false
        if (frame.length > MAX_FRAME_LENGTH) return rejectFrame()
        val fields = frame.split('|', limit = 6)
        if (fields.size != 6 || fields[0] != "NP1" || fields[1].isBlank() || fields[1].length > 64 ||
            fields[5].isBlank() || fields[5].length > MAX_SHARE_PAYLOAD) return rejectFrame()
        val expiry = fields[2].toLongOrNull() ?: return rejectFrame()
        val totalParts = fields[3].toIntOrNull() ?: return rejectFrame()
        val index = fields[4].toIntOrNull() ?: return rejectFrame()
        if (totalParts !in 1..MAX_QR_PARTS || index !in 0 until totalParts ||
            (totalParts > 1 && fields[5].length > TIMETABLE_QR_PART_SIZE)) return rejectFrame()
        expired = now >= expiry
        if (expired) { if (id == fields[1]) parts.clear(); return null }
        if (id != fields[1]) { id = fields[1]; count = totalParts; expiresAt = expiry; parts.clear() }
        if (totalParts != count || expiry != expiresAt) return rejectFrame()
        parts[index] = fields[5]
        return if (parts.size == count) (0 until count).joinToString("") { parts.getValue(it) } else null
    }

    private fun rejectFrame(): String? {
        invalid = true
        return null
    }
}
