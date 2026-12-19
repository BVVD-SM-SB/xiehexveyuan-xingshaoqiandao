package com.nightpatrol.domain.model

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Injectable clock abstraction for deterministic scheduling and unit testing.
 */
interface PatrolClock {
    fun nowInstant(): Instant
    fun zoneId(): ZoneId

    fun nowDateTime(): LocalDateTime = LocalDateTime.ofInstant(nowInstant(), zoneId())
    fun today(): LocalDate = nowDateTime().toLocalDate()
    fun nowTime(): LocalTime = nowDateTime().toLocalTime()
    fun nowEpochMs(): Long = nowInstant().toEpochMilli()
}

/**
 * Injectable sleeper abstraction so backoff and window-wait tests execute instantaneously.
 */
fun interface PatrolSleeper {
    fun sleepMillis(millis: Long)
}

/**
 * Default system clock using Asia/Shanghai or system default zone.
 */
class SystemPatrolClock(
    private val zone: ZoneId = ZoneId.of("Asia/Shanghai"),
) : PatrolClock {
    override fun nowInstant(): Instant = Instant.now()
    override fun zoneId(): ZoneId = zone
}

class ThreadPatrolSleeper : PatrolSleeper {
    override fun sleepMillis(millis: Long) {
        if (millis > 0) {
            Thread.sleep(millis)
        }
    }
}
