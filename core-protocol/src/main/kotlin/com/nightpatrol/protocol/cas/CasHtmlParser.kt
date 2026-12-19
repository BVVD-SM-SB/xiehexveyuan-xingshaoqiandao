package com.nightpatrol.protocol.cas

data class CasFormFields(
    val pwdEncryptSalt: String,
    val execution: String,
    val lt: String = "",
    val dllt: String = "generalLogin",
    val cllt: String = "userNameLogin",
    val eventId: String = "submit",
)

object CasHtmlParser {
    private val pwdFormRegex = Regex(
        """<form\b[^>]*\bid\s*=\s*["']pwdFromId["'][^>]*>.*?</form>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val inputTagRegex = Regex("""<input\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val idAttrRegex = Regex("""\bid\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val nameAttrRegex = Regex("""\bname\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val valueAttrRegex = Regex("""\bvalue\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val saltJsRegex = Regex("""pwdEncryptSalt\s*=\s*["']([^"']+)["']""")

    fun parseLoginForm(html: String): CasFormFields? {
        val targetHtml = pwdFormRegex.find(html)?.value ?: html
        val valuesByName = mutableMapOf<String, String>()
        var saltFromInput: String? = null

        for (tag in inputTagRegex.findAll(targetHtml)) {
            val raw = tag.value
            val id = idAttrRegex.find(raw)?.groupValues?.get(1)
            val name = nameAttrRegex.find(raw)?.groupValues?.get(1)
            val value = valueAttrRegex.find(raw)?.groupValues?.get(1) ?: ""

            if (id == "pwdEncryptSalt" && value.isNotEmpty()) {
                saltFromInput = value
            }
            if (!name.isNullOrEmpty()) {
                valuesByName[name] = value
            }
        }

        val salt = saltFromInput ?: saltJsRegex.find(html)?.groupValues?.get(1) ?: return null
        val execution = valuesByName["execution"] ?: return null

        return CasFormFields(
            pwdEncryptSalt = salt,
            execution = execution,
            lt = valuesByName["lt"] ?: "",
            dllt = valuesByName["dllt"] ?: "generalLogin",
            cllt = valuesByName["cllt"] ?: "userNameLogin",
            eventId = valuesByName["_eventId"] ?: "submit",
        )
    }

    fun isCredentialRejectedHtml(html: String): Boolean {
        val markers = listOf("用户名或密码有误", "用户名密码有误", "密码错误", "Invalid credentials")
        return markers.any { html.contains(it, ignoreCase = true) }
    }
}
