package com.nightpatrol.protocol.session

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.util.concurrent.ConcurrentHashMap

interface CookiePersistencePort {
    fun loadCookies(accountId: String): List<Cookie>
    fun saveCookies(accountId: String, cookies: List<Cookie>)
}

/**
 * Per-account isolated CookieJar with optional persistence across process restarts.
 * Pure HTTP path: never reads or writes Android WebView CookieManager.
 */
class PerAccountCookieStore(
    private val persistence: CookiePersistencePort? = null,
) {
    private val stores = ConcurrentHashMap<String, AccountCookieJar>()

    fun jarFor(accountId: String): AccountCookieJar {
        return stores.computeIfAbsent(accountId) {
            AccountCookieJar(
                initialCookies = persistence?.loadCookies(accountId).orEmpty(),
                onChanged = { list -> persistence?.saveCookies(accountId, list) },
            )
        }
    }

    fun clear(accountId: String) {
        jarFor(accountId).clear()
    }
}

class AccountCookieJar(
    initialCookies: List<Cookie> = emptyList(),
    private val onChanged: (List<Cookie>) -> Unit = {},
) : CookieJar {
    private val cookies = initialCookies.toMutableList()

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val now = System.currentTimeMillis()
        for (incoming in cookies) {
            this.cookies.removeAll { existing ->
                existing.name == incoming.name &&
                    existing.domain == incoming.domain &&
                    existing.path == incoming.path
            }
            if (incoming.expiresAt > now) {
                this.cookies.add(incoming)
            }
        }
        onChanged(this.cookies.toList())
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        val removed = cookies.removeAll { it.expiresAt <= now }
        if (removed) onChanged(cookies.toList())
        return cookies.filter { it.matches(url) }
    }

    @Synchronized
    fun clear() {
        cookies.clear()
        onChanged(emptyList())
    }
}
