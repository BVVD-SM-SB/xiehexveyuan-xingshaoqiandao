package com.nightpatrol.domain

import com.nightpatrol.domain.engine.SchedulePlanner
import com.nightpatrol.domain.model.ScheduleSlot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class SchedulePlannerTest {
    private val zone = ZoneId.of("Asia/Shanghai")

    @Test
    fun `15-min self-heal restores only missing slots and preserves existing ones`() {
        val scheduler = InMemoryAlarmScheduler()
        val planner = SchedulePlanner(scheduler, zone)
        val now = LocalDateTime.of(2026, 11, 20, 18, 0, 0)
        val today = now.toLocalDate()

        scheduler.scheduleSlot(today, ScheduleSlot.MAIN_212950, 123456L)

        val restored = planner.reconcileMissingSlots(now, includeConditional2120 = false)
        assertEquals(
            listOf(
                ScheduleSlot.PRECHECK_2100,
                ScheduleSlot.RETRY_2120,
                ScheduleSlot.MAIN_212950,
                ScheduleSlot.VERIFY_2135,
                ScheduleSlot.SECOND_2140,
                ScheduleSlot.VERIFY_2148,
                ScheduleSlot.CHECKIN_2150,
            ),
            restored,
        )
        // Reconciling is intentionally idempotent and re-arms future slots.
        assertEquals(
            LocalDateTime.of(today, ScheduleSlot.MAIN_212950.triggerTime)
                .atZone(zone)
                .toInstant()
                .toEpochMilli(),
            scheduler.scheduled[today to ScheduleSlot.MAIN_212950],
        )
        assertTrue(scheduler.isSlotScheduled(today, ScheduleSlot.RETRY_2120))
        assertTrue(scheduler.isSlotScheduled(today, ScheduleSlot.CHECKIN_2150))
    }

    @Test
    fun `protected window detection covers 21-25 through 21-35`() {
        val planner = SchedulePlanner(InMemoryAlarmScheduler(), zone)
        assertFalse(planner.isInProtectedWindow(LocalTime.of(21, 24, 59)))
        assertTrue(planner.isInProtectedWindow(LocalTime.of(21, 25, 0)))
        assertTrue(planner.isInProtectedWindow(LocalTime.of(21, 29, 50)))
        assertTrue(planner.isInProtectedWindow(LocalTime.of(21, 35, 0)))
        assertFalse(planner.isInProtectedWindow(LocalTime.of(21, 35, 1)))
    }
}
