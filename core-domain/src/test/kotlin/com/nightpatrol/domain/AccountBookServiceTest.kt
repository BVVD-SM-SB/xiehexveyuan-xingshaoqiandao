package com.nightpatrol.domain

import com.nightpatrol.domain.model.AccountBookService
import com.nightpatrol.domain.model.AccountStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate

class AccountBookServiceTest {
    @Test
    fun `enforces max 50 accounts and supports multi-select default accounts`() {
        val repo = InMemoryAccountRepository()
        val vault = InMemoryCredentialVault()
        val service = AccountBookService(repo, vault, maxAccounts = 50)

        for (i in 1..50) {
            service.addOrUpdateAccount(
                id = "acc-$i",
                studentId = "2025000000${i.toString().padStart(2, '0')}",
                label = "Student $i",
                plaintextPassword = "TestPass!$i",
                setAsDefault = (i == 1),
            )
        }

        assertEquals(50, repo.listAccounts().size)
        assertEquals("acc-1", repo.getDefaultAccount()?.id)

        assertThrows(IllegalArgumentException::class.java) {
            service.addOrUpdateAccount("acc-51", "202500000051", "Extra", "TestPass!51", false)
        }

        service.setDefaultAccount("acc-10")
        assertTrue(repo.getAccount("acc-1")!!.isDefault)
        assertTrue(repo.getAccount("acc-10")!!.isDefault)
        assertEquals(2, repo.listAccounts().count { it.isDefault })

        service.deleteAccount("acc-10")
        assertNull(vault.loadPassword("acc-10"))
        assertEquals(1, repo.listAccounts().count { it.isDefault })
    }

    @Test
    fun `needs reentry and daily attempt cap prevent repeated login attempts`() {
        val repo = InMemoryAccountRepository()
        val vault = InMemoryCredentialVault()
        val service = AccountBookService(repo, vault)
        val today = LocalDate.of(2026, 11, 20)

        var acc = service.addOrUpdateAccount("acc-1", "202500000000", "主号", "TestPass!1", true)
        assertTrue(acc.canAttemptAutoLogin(today, maxDailyAttempts = 2))

        acc = acc.recordLoginAttempt(today).recordLoginAttempt(today)
        assertFalse(acc.canAttemptAutoLogin(today, maxDailyAttempts = 2))
        assertTrue(acc.canAttemptAutoLogin(today.plusDays(1), maxDailyAttempts = 2))

        repo.saveAccount(acc.copy(status = AccountStatus.NEEDS_REENTRY))
        val rejected = repo.getAccount("acc-1")!!
        assertFalse(rejected.canAttemptAutoLogin(today.plusDays(1), maxDailyAttempts = 2))

        // Re-entering password clears NEEDS_REENTRY
        val restored = service.addOrUpdateAccount("acc-1", "202500000000", "主号", "TestPass!2", true)
        assertEquals(AccountStatus.ACTIVE, restored.status)
        assertTrue(restored.canAttemptAutoLogin(today, maxDailyAttempts = 2))
    }
}
