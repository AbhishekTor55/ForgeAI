package com.androidjarvis.assistant.data

import com.google.gson.JsonObject
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Device-local clock snapshots shared by the home UI and assistant answers. */
object LocalClock {
    fun now(): ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault())

    fun timeText(value: ZonedDateTime = now()): String =
        value.format(DateTimeFormatter.ofPattern("h:mm:ss a", Locale.getDefault()))

    fun dateText(value: ZonedDateTime = now()): String =
        value.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.getDefault()))

    fun promptContext(value: ZonedDateTime = now()): String =
        "${dateText(value)}; ${timeText(value)}; time zone ${value.zone.id}; UTC offset ${value.offset}"

    fun toolResult(): JsonObject {
        val current = now()
        return JsonObject().apply {
            addProperty("ok", true)
            addProperty("local_date", dateText(current))
            addProperty("local_time", timeText(current))
            addProperty("time_zone", current.zone.id)
            addProperty("utc_offset", current.offset.toString())
            addProperty("iso_datetime", current.format(DateTimeFormatter.ISO_ZONED_DATE_TIME))
            addProperty("epoch_millis", current.toInstant().toEpochMilli())
            addProperty("source", "Android device system clock")
        }
    }
}
