package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SingleGuestVkRefusalTest {
    @Test fun onlyAnExplicitRefusalOfTheSoleGuestCallIsTerminal() {
        val denial = "VK API error code=980 Call requires auth"
        val profile = JSONObject().put("hashes", JSONArray(listOf("fixture-call")))
        for (engine in listOf("csqtt25", "wdtt", "qwdtt")) {
            val failure = CarrierFailureDetail(engine, profile)
            failure.offer("error: code=980")
            assertNull(failure.terminalSingleGuestRefusal())
            failure.offer(denial)
            assertEquals(CarrierFailureDetail.GUEST_VK_REFUSAL, failure.terminalSingleGuestRefusal())
        }

        val multiple = CarrierFailureDetail("qwdtt", JSONObject()
            .put("hashes", JSONArray(listOf("fixture-call", "another-call"))))
        multiple.offer(denial)
        assertNull(multiple.terminalSingleGuestRefusal())

        val account = CarrierFailureDetail("csqtt25", JSONObject(profile.toString()).put("vk_auth_mode", "auto_js"))
        account.offer(denial)
        assertNull(account.terminalSingleGuestRefusal())
    }
}
