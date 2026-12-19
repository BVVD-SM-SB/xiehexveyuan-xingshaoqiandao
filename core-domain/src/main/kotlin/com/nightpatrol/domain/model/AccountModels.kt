package com.nightpatrol.domain.model

import java.time.LocalDate

enum class AccountStatus {
    ACTIVE,
    NEEDS_REENTRY,
}

/**
 * Display-safe account metadata. Never holds plaintext passwords.
 */
data class Account(
    val id: String,
    val studentId: String,
    val label: String,
    val isDefault: Boolean,
    /** Whether this account joins the automatic nightly check-in. Missing in old data => true. */
    val autoCheckin: Boolean = true,
    val status: AccountStatus = AccountStatus.ACTIVE,
    val dailyAutoLoginAttempts: Int = 0,
    val lastLoginAttemptDate: LocalDate? = null,
) {
    /**
     * Returns true if auto-login is allowed for [today] under the daily cap and credential status.
     */
    fun canAttemptAutoLogin(today: LocalDate, maxDailyAttempts: Int): Boolean {
        if (status == AccountStatus.NEEDS_REENTRY) return false
        val attemptsToday = if (lastLoginAttemptDate == today) dailyAutoLoginAttempts else 0
        return attemptsToday < maxDailyAttempts
    }

    fun recordLoginAttempt(today: LocalDate): Account {
        val nextCount = if (lastLoginAttemptDate == today) dailyAutoLoginAttempts + 1 else 1
        return copy(
            dailyAutoLoginAttempts = nextCount,
            lastLoginAttemptDate = today,
        )
    }
}

/**
 * Encrypted credential store port; implemented by Android Keystore in :app.
 */
interface CredentialVault {
    fun savePassword(accountId: String, plaintextPassword: String)
    fun loadPassword(accountId: String): String?
    fun deletePassword(accountId: String)
}

interface AccountRepository {
    fun listAccounts(): List<Account>
    fun getAccount(id: String): Account?
    fun getDefaultAccount(): Account?
    fun saveAccount(account: Account)
    fun deleteAccount(id: String)
}

/**
 * Enforces the 50-account cap, single default account invariant, and credential protection.
 */
class AccountBookService(
    private val repository: AccountRepository,
    private val vault: CredentialVault,
    private val maxAccounts: Int = DEFAULT_MAX_ACCOUNTS,
) {
    fun addOrUpdateAccount(
        id: String,
        studentId: String,
        label: String,
        plaintextPassword: String?,
        setAsDefault: Boolean,
    ): Account {
        require(studentId.isNotBlank()) { "学号不能为空" }
        val existing = repository.getAccount(id)
        val currentList = repository.listAccounts()
        if (existing == null) {
            require(currentList.size < maxAccounts) { "最多保存 $maxAccounts 个账号" }
            require(!plaintextPassword.isNullOrEmpty()) { "新增账号必须提供密码" }
        }

        if (!plaintextPassword.isNullOrEmpty()) {
            vault.savePassword(id, plaintextPassword)
        }

        // isDefault is now multi-select (default == participates in auto check-in).
        // Editing an account keeps its current flag unless the caller sets it.
        val shouldBeDefault = setAsDefault || currentList.isEmpty() || (existing?.isDefault == true)

        val updated = Account(
            id = id,
            studentId = studentId.trim(),
            label = label.ifBlank { studentId.trim() },
            isDefault = shouldBeDefault,
            autoCheckin = existing?.autoCheckin ?: true,
            // Re-entering a password clears NEEDS_REENTRY so auto-login can resume.
            status = if (!plaintextPassword.isNullOrEmpty()) AccountStatus.ACTIVE else (existing?.status ?: AccountStatus.ACTIVE),
            dailyAutoLoginAttempts = if (!plaintextPassword.isNullOrEmpty()) 0 else (existing?.dailyAutoLoginAttempts ?: 0),
            lastLoginAttemptDate = if (!plaintextPassword.isNullOrEmpty()) null else existing?.lastLoginAttemptDate,
        )
        repository.saveAccount(updated)
        return updated
    }

    /** Updates only the display label; empty label falls back to the student id. */
    fun setLabel(id: String, label: String) {
        val account = repository.getAccount(id) ?: return
        val trimmed = label.trim().take(20)
        if (account.label == trimmed) return
        repository.saveAccount(account.copy(label = trimmed))
    }

    /** Multiple accounts may be "default" at the same time: that means they all auto check in. */
    fun setDefaultAccount(id: String, isDefault: Boolean = true) {
        val target = repository.getAccount(id) ?: error("账号不存在: $id")
        if (target.isDefault != isDefault) {
            repository.saveAccount(target.copy(isDefault = isDefault))
        }
    }

    fun deleteAccount(id: String) {
        val target = repository.getAccount(id) ?: return
        repository.deleteAccount(id)
        vault.deletePassword(id)
        val remaining = repository.listAccounts()
        if (target.isDefault && remaining.none { it.isDefault }) {
            val fallback = remaining.firstOrNull()
            if (fallback != null) {
                repository.saveAccount(fallback.copy(isDefault = true))
            }
        }
    }

    /** Kept for compatibility: "auto check-in" is the same thing as being "default". */
    fun setAutoCheckin(id: String, enabled: Boolean) {
        setDefaultAccount(id, enabled)
    }

    /** Accounts that should be processed automatically: ACTIVE and marked default. */
    fun activeAutoCheckinAccounts(): List<Account> {
        return repository.listAccounts()
            .filter { it.status == AccountStatus.ACTIVE && it.isDefault }
    }

    fun markNeedsReentry(id: String) {
        val account = repository.getAccount(id) ?: return
        repository.saveAccount(account.copy(status = AccountStatus.NEEDS_REENTRY))
    }

    companion object {
        const val DEFAULT_MAX_ACCOUNTS = 50
    }
}
