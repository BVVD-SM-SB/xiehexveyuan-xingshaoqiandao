package com.nightpatrol.domain.engine

import com.nightpatrol.domain.model.Account
import com.nightpatrol.domain.model.AccountRepository
import com.nightpatrol.domain.model.AccountStatus
import com.nightpatrol.domain.model.AuthResult
import com.nightpatrol.domain.model.AuthStage
import com.nightpatrol.domain.model.CredentialVault
import com.nightpatrol.domain.model.PatrolClock
import com.nightpatrol.domain.model.SessionEvaluation
import com.nightpatrol.domain.model.SessionState
import com.nightpatrol.domain.port.ProtocolClient
import java.time.LocalDate

sealed interface EnsureSessionOutcome {
    data class Ready(val evaluation: SessionEvaluation, val loggedInNow: Boolean) : EnsureSessionOutcome
    data class AuthFailed(val stage: AuthStage, val reason: String, val credentialsRejected: Boolean) : EnsureSessionOutcome
    data class UnknownState(val reason: String) : EnsureSessionOutcome
}

class AutoLoginUseCase(
    private val accountRepository: AccountRepository,
    private val credentialVault: CredentialVault,
    private val protocolClient: ProtocolClient,
    private val sessionEvaluator: SessionEvaluator,
    private val clock: PatrolClock,
    private val maxDailyAttempts: Int = DEFAULT_MAX_DAILY_ATTEMPTS,
) {
    /**
     * Checks server session via getKqInfo first; only runs CAS login when SessionState is EXPIRED.
     */
    fun ensureValidSession(account: Account, bypassDailyCap: Boolean = false): EnsureSessionOutcome {
        val initialProbe = protocolClient.probeKqInfo(account.id)
        val initialEval = sessionEvaluator.evaluate(initialProbe)

        when (initialEval.state) {
            SessionState.VALID -> return EnsureSessionOutcome.Ready(initialEval, loggedInNow = false)
            SessionState.UNKNOWN -> return EnsureSessionOutcome.UnknownState(initialEval.reason)
            SessionState.EXPIRED -> Unit
        }

        val today: LocalDate = clock.today()
        if (!bypassDailyCap && account.status == AccountStatus.NEEDS_REENTRY) {
            return EnsureSessionOutcome.AuthFailed(
                stage = AuthStage.LOGIN,
                reason = "账号密码曾被拒绝，已标记需重填，当日不再自动重试",
                credentialsRejected = true,
            )
        }
        if (!bypassDailyCap && !account.canAttemptAutoLogin(today, maxDailyAttempts)) {
            return EnsureSessionOutcome.AuthFailed(
                stage = AuthStage.LOGIN,
                reason = "今日自动登录次数已达上限 ($maxDailyAttempts 次)",
                credentialsRejected = false,
            )
        }

        val password = credentialVault.loadPassword(account.id)
            ?: return EnsureSessionOutcome.AuthFailed(
                stage = AuthStage.LOGIN,
                reason = "本地加密库未找到密码，请重新录入",
                credentialsRejected = true,
            )

        val updatedAccount = if (bypassDailyCap) {
            account
        } else {
            account.recordLoginAttempt(today).also { accountRepository.saveAccount(it) }
        }

        return when (val loginResult = protocolClient.loginWithCas(account.id, account.studentId, password)) {
            is AuthResult.Success -> {
                // Always verify with getKqInfo readback; never trust 3xx alone.
                val verifyProbe = protocolClient.probeKqInfo(account.id)
                val verifyEval = sessionEvaluator.evaluate(verifyProbe)
                if (verifyEval.state == SessionState.VALID) {
                    if (bypassDailyCap) {
                        accountRepository.saveAccount(
                            updatedAccount.copy(
                                status = AccountStatus.ACTIVE,
                                dailyAutoLoginAttempts = 0,
                                lastLoginAttemptDate = null,
                            ),
                        )
                    }
                    EnsureSessionOutcome.Ready(verifyEval, loggedInNow = true)
                } else {
                    EnsureSessionOutcome.AuthFailed(
                        stage = AuthStage.SESSION,
                        reason = "登录完成但 getKqInfo 回读仍无效: ${verifyEval.reason}",
                        credentialsRejected = false,
                    )
                }
            }

            is AuthResult.Failure -> {
                if (loginResult.credentialsRejected) {
                    accountRepository.saveAccount(updatedAccount.copy(status = AccountStatus.NEEDS_REENTRY))
                }
                EnsureSessionOutcome.AuthFailed(
                    stage = loginResult.stage,
                    reason = loginResult.reason,
                    credentialsRejected = loginResult.credentialsRejected,
                )
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_DAILY_ATTEMPTS = 5
    }
}
