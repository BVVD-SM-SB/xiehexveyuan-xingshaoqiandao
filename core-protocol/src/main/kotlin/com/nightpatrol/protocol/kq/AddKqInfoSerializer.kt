package com.nightpatrol.protocol.kq

import com.nightpatrol.domain.port.AddKqInfoRequest
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Serializes addKqInfo payload strictly matching captured T-001 shape:
 * - Exact 3 fields in order: KQWZXX, JDZB, WDZB
 * - No SOURCE field
 * - JDZB and WDZB are JSON numbers (never quoted strings)
 * - Form-encoded as `data=<URLEncodedJSON>`
 */
object AddKqInfoSerializer {
    fun toJson(request: AddKqInfoRequest): String {
        val quotedAddr = JSONObject.quote(request.kqwzxx)
        val lon = String.format(Locale.US, "%.6f", request.jdzb)
        val lat = String.format(Locale.US, "%.6f", request.wdzb)
        return """{"KQWZXX":$quotedAddr,"JDZB":$lon,"WDZB":$lat}"""
    }

    fun toFormBody(request: AddKqInfoRequest): String {
        val json = toJson(request)
        val encoded = URLEncoder.encode(json, StandardCharsets.UTF_8.name())
            .replace("+", "%20")
        return "data=$encoded"
    }
}
