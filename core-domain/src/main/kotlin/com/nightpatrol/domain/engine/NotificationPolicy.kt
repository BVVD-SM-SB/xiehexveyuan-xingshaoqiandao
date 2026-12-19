package com.nightpatrol.domain.engine

import com.nightpatrol.domain.model.NotificationCategory
import com.nightpatrol.domain.model.NotificationPayload
import com.nightpatrol.domain.port.NotificationPort

/**
 * Ensures notifications are only sent for actionable failures, and at most once per category per day.
 */
class NotificationPolicy(
    private val port: NotificationPort,
) {
    fun notifyFailureIfAllowed(payload: NotificationPayload): Boolean {
        if (port.hasNotified(payload.date, payload.category)) {
            return false
        }
        port.send(payload)
        return true
    }

    /** 窗口内还有重试机会：不参与每日去重，由 port 用固定 id 原地更新。 */
    fun notifyRetry(payload: NotificationPayload) {
        port.send(payload)
    }

    fun notifySuccessIfAllowed(payload: NotificationPayload): Boolean {
        if (port.hasNotified(payload.date, payload.category)) {
            return false
        }
        port.sendSuccess(payload)
        return true
    }

    /** 每次复核槽位汇总通知：独立类别，不参与失败/成功通知的去重。 */
    fun notifyVerificationSummary(payload: NotificationPayload) {
        port.send(payload)
    }

    fun hasAnyFailureNotifiedToday(date: java.time.LocalDate): Boolean {
        return port.hasNotified(date, NotificationCategory.AUTH_FAILED) ||
            port.hasNotified(date, NotificationCategory.CHECKIN_FAILED)
    }
}
