package com.nightpatrol.protocol

import com.nightpatrol.domain.port.AddKqInfoRequest
import com.nightpatrol.protocol.kq.AddKqInfoSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class AddKqInfoSerializerTest {
    @Test
    fun `serializes exact 3-field json with numeric coordinates and no SOURCE`() {
        val req = AddKqInfoRequest(
            kqwzxx = "12号公寓",
            jdzb = 117.278198,
            wdzb = 36.740455,
        )
        val json = AddKqInfoSerializer.toJson(req)
        assertEquals("""{"KQWZXX":"12号公寓","JDZB":117.278198,"WDZB":36.740455}""", json)
        assertFalse(json.contains("SOURCE"))

        val form = AddKqInfoSerializer.toFormBody(req)
        assertEquals(
            "data=%7B%22KQWZXX%22%3A%2212%E5%8F%B7%E5%85%AC%E5%AF%93%22%2C%22JDZB%22%3A117.278198%2C%22WDZB%22%3A36.740455%7D",
            form,
        )
    }
}
