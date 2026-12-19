package com.nightpatrol.protocol.kq

import com.nightpatrol.domain.engine.KqInfoBodyParser
import com.nightpatrol.domain.model.AllowedFence
import com.nightpatrol.domain.model.CheckInWindowState
import com.nightpatrol.domain.model.KqInfoSnapshot
import org.json.JSONObject

/**
 * Parses getKqInfo.do JSON response.
 * Supports `data` and `datas` wrappers, `CONFIG_INFO.IN_TIME`, and `DD_LIST` geofences.
 */
object KqInfoParser : KqInfoBodyParser {
    override fun parse(body: String): KqInfoSnapshot? {
        val trimmed = body.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching {
            val root = JSONObject(trimmed)
            val datas = root.optJSONObject("data") ?: root.optJSONObject("datas") ?: root
            val qdInfo = datas.optJSONObject("QD_INFO") ?: return null
            val configInfo = datas.optJSONObject("CONFIG_INFO")

            val hasQdRaw = qdInfo.opt("hasQd")
            val hasQd = when (hasQdRaw) {
                is Boolean -> hasQdRaw
                is Number -> hasQdRaw.toInt() == 1
                is String -> hasQdRaw.equals("true", ignoreCase = true) || hasQdRaw == "1"
                else -> false
            }

            val inTimeRaw = configInfo?.opt("IN_TIME")
                ?: qdInfo.opt("isQdTime")
                ?: qdInfo.opt("SFZDQDSJ")
                ?: datas.opt("isQdTime")
            val windowState = when (inTimeRaw) {
                is Boolean -> if (inTimeRaw) CheckInWindowState.OPEN else CheckInWindowState.CLOSED
                is Number -> if (inTimeRaw.toInt() == 1) CheckInWindowState.OPEN else CheckInWindowState.CLOSED
                is String -> when {
                    inTimeRaw.equals("true", ignoreCase = true) || inTimeRaw == "1" -> CheckInWindowState.OPEN
                    inTimeRaw.equals("false", ignoreCase = true) || inTimeRaw == "0" -> CheckInWindowState.CLOSED
                    else -> CheckInWindowState.OPEN
                }
                else -> CheckInWindowState.OPEN
            }

            val ddList = datas.optJSONArray("DD_LIST")
            val fences = buildList {
                if (ddList != null) {
                    for (i in 0 until ddList.length()) {
                        val item = ddList.optJSONObject(i) ?: continue
                        val lat = item.opt("WDZB")?.toString()?.toDoubleOrNull() ?: continue
                        val lon = item.opt("JDZB")?.toString()?.toDoubleOrNull() ?: continue
                        val radius = item.opt("YXFW")?.toString()?.toDoubleOrNull() ?: 500.0
                        val name = item.optString("QDDD").ifBlank { "宿舍围栏${i + 1}" }
                        add(AllowedFence(name = name, latitude = lat, longitude = lon, radiusMeters = radius))
                    }
                }
            }

            val addressHint = qdInfo.optString("KQWZXX").ifBlank {
                fences.firstOrNull()?.name
            }
            KqInfoSnapshot(
                hasQd = hasQd,
                windowState = windowState,
                addressHint = addressHint,
                allowedFences = fences,
                rawSummary = "hasQd=$hasQd, window=$windowState, fences=${fences.size}",
            )
        }.getOrNull()
    }
}
