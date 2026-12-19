package com.nightpatrol.protocol

import com.nightpatrol.domain.model.CheckInWindowState
import com.nightpatrol.domain.model.CoordinatePoint
import com.nightpatrol.protocol.cas.CasCrypto
import com.nightpatrol.protocol.cas.CasHtmlParser
import com.nightpatrol.protocol.geo.Wgs84ToBd09Converter
import com.nightpatrol.protocol.kq.KqInfoParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

class CasAndKqInfoParserTest {
    @Test
    fun `parses CAS login form fields and encrypts password`() {
        val html = """
            <form id="pwdFromId" action="/authserver/login" method="post">
              <input type="hidden" id="pwdEncryptSalt" value="1234567890abcdef" />
              <input type="hidden" name="lt" value="LT-123" />
              <input type="hidden" name="execution" value="e1s1" />
              <input type="hidden" name="dllt" value="generalLogin" />
              <input type="hidden" name="cllt" value="userNameLogin" />
              <input type="hidden" name="_eventId" value="submit" />
            </form>
        """.trimIndent()

        val fields = CasHtmlParser.parseLoginForm(html)
        assertNotNull(fields)
        assertEquals("1234567890abcdef", fields!!.pwdEncryptSalt)
        assertEquals("e1s1", fields.execution)
        assertEquals("LT-123", fields.lt)

        val encrypted = CasCrypto.encryptPassword("TestPass!1", fields.pwdEncryptSalt)
        val decoded = Base64.getDecoder().decode(encrypted)
        assertTrue(decoded.isNotEmpty())
    }

    @Test
    fun `parses getKqInfo json payload`() {
        val json = """
            {
              "code": "0",
              "datas": {
                "QD_INFO": {
                  "hasQd": true,
                  "isQdTime": 1,
                  "KQWZXX": "12号公寓"
                }
              }
            }
        """.trimIndent()
        val snap = KqInfoParser.parse(json)
        assertNotNull(snap)
        assertEquals(true, snap!!.hasQd)
        assertEquals(CheckInWindowState.OPEN, snap.windowState)
        assertEquals("12号公寓", snap.addressHint)
    }

    @Test
    fun `converts WGS-84 to BD-09 with expected positive offset`() {
        val wgs = CoordinatePoint(36.739, 117.272)
        val bd = Wgs84ToBd09Converter.toServerCoordinate(wgs)
        assertTrue(bd.latitude > wgs.latitude)
        assertTrue(bd.longitude > wgs.longitude)
    }
}
