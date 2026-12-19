package com.nightpatrol.app.storage

import android.content.Context
import com.nightpatrol.domain.model.Account
import com.nightpatrol.domain.model.AccountRepository
import com.nightpatrol.domain.model.AccountStatus
import com.nightpatrol.domain.model.CheckInFailureStage
import com.nightpatrol.domain.model.DailyRunOutcome
import com.nightpatrol.domain.model.DailyRunRecord
import com.nightpatrol.domain.model.RunEvent
import com.nightpatrol.domain.model.ScheduleSlot
import com.nightpatrol.domain.model.SessionState
import com.nightpatrol.domain.port.EventQueueStore
import com.nightpatrol.domain.port.RunHistoryStore
import com.nightpatrol.protocol.session.CookiePersistencePort
import okhttp3.Cookie
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class SharedPrefsAccountRepository(context: Context) : AccountRepository {
    private val prefs = context.getSharedPreferences("nightpatrol_accounts", Context.MODE_PRIVATE)

    @Synchronized
    override fun listAccounts(): List<Account> {
        val raw = prefs.getString(KEY_ACCOUNTS, "[]") ?: "[]"
        val arr = JSONArray(raw)
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                add(
                    Account(
                        id = obj.getString("id"),
                        studentId = obj.getString("studentId"),
                        label = obj.optString("label", obj.getString("studentId")),
                        // "default" now means "auto check-in" and may be multi-select.
                        // Migration: legacy records (no autoCheckin key) fall back to true =>
                        // every old account participates. The write side mirrors isDefault into
                        // autoCheckin so this OR can never resurrect a default the user turned off.
                        isDefault = obj.optBoolean("isDefault", false) || obj.optBoolean("autoCheckin", true),
                        autoCheckin = obj.optBoolean("isDefault", false) || obj.optBoolean("autoCheckin", true),
                        status = AccountStatus.valueOf(obj.optString("status", AccountStatus.ACTIVE.name)),
                        dailyAutoLoginAttempts = obj.optInt("dailyAutoLoginAttempts", 0),
                        lastLoginAttemptDate = obj.optString("lastLoginAttemptDate").ifBlank { null }?.let(LocalDate::parse),
                    ),
                )
            }
        }
    }

    override fun getAccount(id: String): Account? = listAccounts().firstOrNull { it.id == id }

    override fun getDefaultAccount(): Account? = listAccounts().firstOrNull { it.isDefault }

    @Synchronized
    override fun saveAccount(account: Account) {
        val list = listAccounts().toMutableList()
        val idx = list.indexOfFirst { it.id == account.id }
        if (idx >= 0) list[idx] = account else list.add(account)
        persist(list)
    }

    @Synchronized
    override fun deleteAccount(id: String) {
        persist(listAccounts().filterNot { it.id == id })
    }

    private fun persist(accounts: List<Account>) {
        val arr = JSONArray()
        for (a in accounts) {
            arr.put(
                JSONObject().apply {
                    put("id", a.id)
                    put("studentId", a.studentId)
                    put("label", a.label)
                    put("isDefault", a.isDefault)
                    // Kept in sync with isDefault so the read-side migration OR cannot
                    // resurrect a default that the user just turned off.
                    put("autoCheckin", a.isDefault)
                    put("status", a.status.name)
                    put("dailyAutoLoginAttempts", a.dailyAutoLoginAttempts)
                    put("lastLoginAttemptDate", a.lastLoginAttemptDate?.toString() ?: "")
                },
            )
        }
        prefs.edit().putString(KEY_ACCOUNTS, arr.toString()).apply()
    }

    companion object {
        private const val KEY_ACCOUNTS = "accounts_json"
    }
}

/**
 * Persists daily run logs and structured RunEvents with automatic size rotation.
 */
class PatrolLogAndQueueStorage(context: Context) : RunHistoryStore, EventQueueStore {
    private val dir = File(context.filesDir, "nightpatrol_logs").apply { mkdirs() }
    private val historyFile = File(dir, "run_history.jsonl")
    private val queueFile = File(dir, "event_queue.jsonl")
    private val prefs = context.getSharedPreferences("nightpatrol_config", Context.MODE_PRIVATE)

    var reportEndpointUrl: String
        get() = prefs.getString("report_endpoint_url", "") ?: ""
        set(value) = prefs.edit().putString("report_endpoint_url", value.trim()).apply()

    @Synchronized
    override fun record(entry: DailyRunRecord) {
        val obj = JSONObject().apply {
            put("date", entry.date.toString())
            put("slot", entry.slot.name)
            put("accountId", entry.accountId)
            put("studentId", entry.studentId)
            put("outcome", entry.outcome.name)
            put("failureStage", entry.failureStage?.name ?: "")
            put("message", entry.message)
            put("checkedInAtEpochMs", entry.checkedInAtEpochMs ?: -1L)
            put("locationFallback", entry.locationFallback)
            put("recordedAtEpochMs", entry.recordedAtEpochMs)
        }
        historyFile.appendText(obj.toString() + "\n")
        pruneFileByDate(historyFile, LocalDate.now().minusDays(RETENTION_DAYS))
        rotateIfNeeded(historyFile)
    }

    @Synchronized
    override fun findForDate(date: LocalDate): List<DailyRunRecord> =
        readAllHistory().filter { it.date == date }

    @Synchronized
    override fun hasSucceededToday(date: LocalDate): Boolean =
        findForDate(date).any { it.outcome == DailyRunOutcome.SUCCESS_SILENT }

    @Synchronized
    override fun hasSucceededToday(date: LocalDate, accountId: String): Boolean =
        findForDate(date).any { it.accountId == accountId && it.outcome == DailyRunOutcome.SUCCESS_SILENT }

    @Synchronized
    override fun did2100LoginFailToday(date: LocalDate): Boolean =
        findForDate(date).any {
            it.slot == ScheduleSlot.PRECHECK_2100 && it.outcome == DailyRunOutcome.FAILED
        }

    @Synchronized
    fun readRecentDays(days: Int = 7): List<DailyRunRecord> {
        val cutoff = LocalDate.now().minusDays(days.toLong())
        return readAllHistory()
            .filter { !it.date.isBefore(cutoff) }
            // Filter on read too: entries written by older builds (before the
            // write-side gate existed) must not show up as a red day either.
            .filterNot { isOutOfWindowFailure(it) }
            .reversed()
    }

    /** Out-of-window failures are informational, never a real "missed check-in". */
    private fun isOutOfWindowFailure(record: DailyRunRecord): Boolean {
        if (record.outcome != DailyRunOutcome.FAILED) return false
        if (record.failureStage?.name == "WINDOW_CLOSED") return true
        val message = record.message ?: return false
        return message.contains("不在考勤时段") ||
            message.contains("不在时段") ||
            message.contains("E101080000000") ||
            message.contains("签到窗口已关闭") ||
            message.contains("窗口已关闭")
    }

    @Synchronized
    fun formatHumanReadableLogs(days: Int = 7): String {
        val records = readRecentDays(days)
        if (records.isEmpty()) return "暂无运行记录"
        val fmt = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())
        return records.joinToString("\n") { r ->
            val time = fmt.format(Instant.ofEpochMilli(r.recordedAtEpochMs))
            val stage = r.failureStage?.let { " [卡点:${it.code}]" } ?: ""
            val fb = if (r.locationFallback) " [LOCATION_FALLBACK]" else ""
            "[$time] ${r.date} ${r.slot.id} ${r.studentId} -> ${r.outcome.name}$stage$fb: ${r.message}"
        }
    }

    @Synchronized
    override fun enqueue(event: RunEvent) {
        val obj = JSONObject().apply {
            put("eventId", event.eventId)
            put("date", event.date.toString())
            put("slot", event.slot)
            put("studentId", event.studentId)
            put("outcome", event.outcome)
            put("stage", event.stage ?: "")
            put("message", event.message)
            put("locationFallback", event.locationFallback)
            put("timestampEpochMs", event.timestampEpochMs)
        }
        queueFile.appendText(obj.toString() + "\n")
        pruneFileByDate(queueFile, LocalDate.now().minusDays(RETENTION_DAYS))
        rotateIfNeeded(queueFile)
    }

    @Synchronized
    override fun listPending(): List<RunEvent> {
        if (!queueFile.exists()) return emptyList()
        return queueFile.readLines().mapNotNull { line ->
            runCatching {
                val obj = JSONObject(line)
                RunEvent(
                    eventId = obj.getString("eventId"),
                    date = LocalDate.parse(obj.getString("date")),
                    slot = obj.getString("slot"),
                    studentId = obj.getString("studentId"),
                    outcome = obj.getString("outcome"),
                    stage = obj.optString("stage").ifBlank { null },
                    message = obj.getString("message"),
                    locationFallback = obj.optBoolean("locationFallback", false),
                    timestampEpochMs = obj.getLong("timestampEpochMs"),
                )
            }.getOrNull()
        }
    }

    @Synchronized
    fun totalStorageBytes(): Long =
        (if (historyFile.exists()) historyFile.length() else 0L) +
            (if (queueFile.exists()) queueFile.length() else 0L)

    @Synchronized
    fun clearLogsAndQueue() {
        if (historyFile.exists()) historyFile.delete()
        if (queueFile.exists()) queueFile.delete()
    }

    private fun readAllHistory(): List<DailyRunRecord> {
        if (!historyFile.exists()) return emptyList()
        return historyFile.readLines().mapNotNull { line ->
            runCatching {
                val o = JSONObject(line)
                val checkedIn = o.optLong("checkedInAtEpochMs", -1L).takeIf { it >= 0L }
                val stageStr = o.optString("failureStage")
                DailyRunRecord(
                    date = LocalDate.parse(o.getString("date")),
                    slot = ScheduleSlot.valueOf(o.getString("slot")),
                    accountId = o.getString("accountId"),
                    studentId = o.getString("studentId"),
                    outcome = DailyRunOutcome.valueOf(o.getString("outcome")),
                    failureStage = stageStr.ifBlank { null }?.let(CheckInFailureStage::valueOf),
                    message = o.getString("message"),
                    checkedInAtEpochMs = checkedIn,
                    locationFallback = o.optBoolean("locationFallback", false),
                    recordedAtEpochMs = o.getLong("recordedAtEpochMs"),
                )
            }.getOrNull()
        }
    }

    @Synchronized
    fun pruneExpiredLogs(today: LocalDate = LocalDate.now()) {
        val cutoff = today.minusDays(RETENTION_DAYS)
        pruneFileByDate(historyFile, cutoff)
        pruneFileByDate(queueFile, cutoff)
    }

    private fun pruneFileByDate(file: File, cutoffDate: LocalDate) {
        if (!file.exists()) return
        val kept = file.readLines().filter { line ->
            runCatching {
                val date = LocalDate.parse(JSONObject(line).getString("date"))
                !date.isBefore(cutoffDate)
            }.getOrDefault(false)
        }
        if (kept.isEmpty()) {
            file.delete()
        } else {
            file.writeText(kept.joinToString("\n", postfix = "\n"))
        }
    }

    private fun rotateIfNeeded(file: File) {
        if (!file.exists() || file.length() <= MAX_FILE_BYTES) return
        val lines = file.readLines()
        val kept = lines.takeLast(lines.size / 2)
        file.writeText(kept.joinToString("\n", postfix = "\n"))
    }

    companion object {
        private const val MAX_FILE_BYTES = 512L * 1024L
        const val RETENTION_DAYS = 10L
    }
}

data class AccountSessionStatus(
    val accountId: String,
    val state: SessionState,
    val hasQd: Boolean,
    val detail: String,
    val checkedAtEpochMs: Long,
)

class SessionStatusStore(context: Context) {
    private val prefs = context.getSharedPreferences("nightpatrol_session_status", Context.MODE_PRIVATE)

    fun save(status: AccountSessionStatus) {
        val obj = JSONObject().apply {
            put("accountId", status.accountId)
            put("state", status.state.name)
            put("hasQd", status.hasQd)
            put("detail", status.detail)
            put("checkedAtEpochMs", status.checkedAtEpochMs)
        }
        prefs.edit().putString("status_${status.accountId}", obj.toString()).apply()
    }

    fun get(accountId: String): AccountSessionStatus? {
        val raw = prefs.getString("status_$accountId", null) ?: return null
        return runCatching {
            val obj = JSONObject(raw)
            AccountSessionStatus(
                accountId = obj.getString("accountId"),
                state = SessionState.valueOf(obj.getString("state")),
                hasQd = obj.optBoolean("hasQd", false),
                detail = obj.optString("detail", ""),
                checkedAtEpochMs = obj.getLong("checkedAtEpochMs"),
            )
        }.getOrNull()
    }
}

class SharedPrefsCookiePersistence(context: Context) : CookiePersistencePort {
    private val prefs = context.getSharedPreferences("nightpatrol_http_cookies", Context.MODE_PRIVATE)

    @Synchronized
    override fun loadCookies(accountId: String): List<Cookie> {
        return loadAndPruneKey("cookies_$accountId", System.currentTimeMillis())
    }

    @Synchronized
    override fun saveCookies(accountId: String, cookies: List<Cookie>) {
        val now = System.currentTimeMillis()
        val key = "cookies_$accountId"
        val existingSavedAt = readSavedAtMap(key, now)
        val arr = JSONArray()
        for (c in cookies) {
            if (c.expiresAt <= now) continue
            val sig = cookieSignature(c.name, c.domain, c.path, c.value)
            val savedAt = existingSavedAt[sig] ?: now
            if (now - savedAt > MAX_COOKIE_AGE_MS) continue
            arr.put(
                JSONObject().apply {
                    put("name", c.name)
                    put("value", c.value)
                    put("domain", c.domain)
                    put("path", c.path)
                    put("expiresAt", c.expiresAt)
                    put("secure", c.secure)
                    put("httpOnly", c.httpOnly)
                    put("hostOnly", c.hostOnly)
                    put("savedAt", savedAt)
                },
            )
        }
        if (arr.length() == 0) {
            prefs.edit().remove(key).apply()
        } else {
            prefs.edit().putString(key, arr.toString()).apply()
        }
    }

    @Synchronized
    fun pruneExpiredAll(nowMs: Long = System.currentTimeMillis()) {
        val keys = prefs.all.keys.filter { it.startsWith("cookies_") }
        for (key in keys) {
            loadAndPruneKey(key, nowMs)
        }
    }

    private fun loadAndPruneKey(key: String, now: Long): List<Cookie> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val keptJson = JSONArray()
            val result = buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val expiresAt = o.getLong("expiresAt")
                    val savedAt = o.optLong("savedAt", now)
                    if (expiresAt <= now || now - savedAt > MAX_COOKIE_AGE_MS) continue
                    val builder = Cookie.Builder()
                        .name(o.getString("name"))
                        .value(o.getString("value"))
                        .domain(o.getString("domain"))
                        .path(o.getString("path"))
                        .expiresAt(expiresAt)
                    if (o.optBoolean("secure", false)) builder.secure()
                    if (o.optBoolean("httpOnly", false)) builder.httpOnly()
                    if (o.optBoolean("hostOnly", false)) builder.hostOnlyDomain(o.getString("domain"))
                    add(builder.build())
                    keptJson.put(o.apply { if (!has("savedAt")) put("savedAt", savedAt) })
                }
            }
            if (keptJson.length() != arr.length()) {
                if (keptJson.length() == 0) {
                    prefs.edit().remove(key).apply()
                } else {
                    prefs.edit().putString(key, keptJson.toString()).apply()
                }
            }
            result
        }.getOrDefault(emptyList())
    }

    private fun readSavedAtMap(key: String, fallbackNow: Long): Map<String, Long> {
        val raw = prefs.getString(key, null) ?: return emptyMap()
        return runCatching {
            val arr = JSONArray(raw)
            buildMap {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val sig = cookieSignature(
                        o.getString("name"),
                        o.getString("domain"),
                        o.getString("path"),
                        o.getString("value"),
                    )
                    put(sig, o.optLong("savedAt", fallbackNow))
                }
            }
        }.getOrDefault(emptyMap())
    }

    private fun cookieSignature(name: String, domain: String, path: String, value: String): String =
        "$name|$domain|$path|$value"

    companion object {
        const val MAX_COOKIE_AGE_MS = 10L * 24L * 60L * 60L * 1000L
    }
}
