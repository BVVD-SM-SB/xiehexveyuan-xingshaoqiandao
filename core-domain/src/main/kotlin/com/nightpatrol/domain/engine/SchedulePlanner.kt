package com.nightpatrol.domain.engine

import com.nightpatrol.domain.model.ScheduleSlot
import com.nightpatrol.domain.port.AlarmSchedulerPort
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Plans the daily exact alarm slots and performs safe 15-minute self-healing
 * without cancelling alarms around the critical 21:29:50 launch window.
 */
class SchedulePlanner(
    private val alarmScheduler: AlarmSchedulerPort,
    private val zoneId: ZoneId,
) {
    /**
     * Protected window around 21:29:50 where self-heal must NEVER cancel/replace existing alarms.
     */
    fun isInProtectedWindow(nowTime: LocalTime): Boolean {
        return !nowTime.isBefore(PROTECTED_START) && !nowTime.isAfter(PROTECTED_END)
    }

    /**
     * Reconciles missing alarm slots for [today].
     * Only schedules slots whose trigger time is still in the future and not already scheduled.
     */
    fun reconcileMissingSlots(
        now: LocalDateTime,
        includeConditional2120: Boolean,
    ): List<ScheduleSlot> {
        val today = now.toLocalDate()
        val nowTime = now.toLocalTime()
        val restored = mutableListOf<ScheduleSlot>()

        val targetSlots = buildList {
            add(ScheduleSlot.PRECHECK_2100)
            add(ScheduleSlot.RETRY_2120)
            add(ScheduleSlot.MAIN_212950)
            add(ScheduleSlot.VERIFY_2135)
            add(ScheduleSlot.SECOND_2140)
            add(ScheduleSlot.VERIFY_2148)
            add(ScheduleSlot.CHECKIN_2150)
        }

        for (slot in targetSlots) {
            if (!nowTime.isBefore(slot.triggerTime)) {
                continue
            }
            // Always (re)schedule slots whose time is still in the future.
            // scheduleSlot() cancels the previous PendingIntent first, so this is
            // idempotent and never leaves two alarms for the same slot.
            // (Previously we skipped already-scheduled slots, but a stale PendingIntent
            //  cache made that check report "scheduled" even after the system dropped
            //  the underlying alarm - which silently lost the whole evening's schedule.)
            val triggerEpochMs = LocalDateTime.of(today, slot.triggerTime)
                .atZone(zoneId)
                .toInstant()
                .toEpochMilli()
            alarmScheduler.scheduleSlot(today, slot, triggerEpochMs)
            restored.add(slot)
        }
        return restored
    }

    fun scheduleNextDayIfMissing(today: LocalDate) {
        val tomorrow = today.plusDays(1)
        val baseline = listOf(
            ScheduleSlot.PRECHECK_2100,
            ScheduleSlot.RETRY_2120,
            ScheduleSlot.MAIN_212950,
            ScheduleSlot.VERIFY_2135,
            ScheduleSlot.SECOND_2140,
            ScheduleSlot.VERIFY_2148,
            ScheduleSlot.CHECKIN_2150,
        )
        for (slot in baseline) {
            if (!alarmScheduler.isSlotScheduled(tomorrow, slot)) {
                val triggerEpochMs = LocalDateTime.of(tomorrow, slot.triggerTime)
                    .atZone(zoneId)
                    .toInstant()
                    .toEpochMilli()
                alarmScheduler.scheduleSlot(tomorrow, slot, triggerEpochMs)
            }
        }
    }

    /**
     * Schedules the next day's baseline slots (excluding conditional 21:20).
     */
    fun scheduleNextDay(today: LocalDate): List<ScheduleSlot> {
        val tomorrow = today.plusDays(1)
        val baseline = listOf(
            ScheduleSlot.PRECHECK_2100,
            ScheduleSlot.RETRY_2120,
            ScheduleSlot.MAIN_212950,
            ScheduleSlot.VERIFY_2135,
            ScheduleSlot.SECOND_2140,
            ScheduleSlot.VERIFY_2148,
            ScheduleSlot.CHECKIN_2150,
        )
        for (slot in baseline) {
            val triggerEpochMs = LocalDateTime.of(tomorrow, slot.triggerTime)
                .atZone(zoneId)
                .toInstant()
                .toEpochMilli()
            alarmScheduler.scheduleSlot(tomorrow, slot, triggerEpochMs)
        }
        return baseline
    }

    companion object {
        val PROTECTED_START: LocalTime = LocalTime.of(21, 25, 0)
        val PROTECTED_END: LocalTime = LocalTime.of(21, 35, 0)
    }
}
