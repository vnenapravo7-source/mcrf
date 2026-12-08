package org.mcrf.client

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class VkCallTurnWireTest {
    @Test fun tlsFailureAbortsOnlyTheNavigatedPage() {
        val page = "https://vk.ru/call/join/test"
        val login = "https://login.vk.ru/?next=call"
        org.junit.Assert.assertTrue(VkCallTurnWeb.isMainFrameTlsFailure(page, "$page#loaded"))
        org.junit.Assert.assertTrue(VkCallTurnWeb.isMainFrameTlsFailure(login, login))
        org.junit.Assert.assertFalse(VkCallTurnWeb.isMainFrameTlsFailure("https://vk.ru/assets/app.js", page))
        org.junit.Assert.assertFalse(VkCallTurnWeb.isMainFrameTlsFailure(page, login))
    }

    private val hash = "fixture_call_1234567890"
    private val nonce = "0123456789abcdef0123456789abcdef"
    private val page = "https://vk.ru/call/join/$hash"
    private val wire = "VK_AUTH_REQUIRED|$hash|$nonce"

    @Test fun acceptsOnlyTheCurrentProfilesCallsAndScopedProtocol() {
        assertNotNull(VkCallTurnWire.Request.parse(wire, setOf(hash)))
        assertNotNull(VkCallTurnWire.Request.parse("VK_AUTH_REQUIRED|$page|$nonce", setOf(hash)))
        assertNull(VkCallTurnWire.Request.parse(wire, setOf("different_call_1234567890")))
        assertNull(VkCallTurnWire.Request.parse("VK_AUTH_REQUIRED|$hash", setOf(hash)))
        assertNull(VkCallTurnWire.Request.parse("$wire|extra", setOf(hash)))
        assertNull(VkCallTurnWire.Request.parse(wire.replace(nonce, "other"), setOf(hash)))
    }

    @Test fun validatesOriginAndSerializesOnlyTurnFields() {
        val request = requireNotNull(VkCallTurnWire.Request.parse(wire, setOf(hash)))
        val json = """{"username":"fixture","credential":"fixture-secret","urls":["turn:192.0.2.1:3478?transport=udp"],"token":"omit"}"""
        assertNull(request.credentials("https://vk.ru.example/call/join/$hash", json))
        assertNull(request.credentials("$page/extra", json))
        assertNull(request.credentials(page.replace(hash, "different_call_1234567890"), json))
        assertNull(request.credentials(page, json.replace("turn:", "https:")))
        assertNull(request.credentials(page, json.replace("fixture-secret", "line\nfeed")))
        val output = requireNotNull(request.credentials(page, json)).decodeToString().trimEnd().split('|')
        assertEquals(listOf("TURN_CREDS", hash, nonce), output.take(3))
        val payload = JSONObject(Base64.getDecoder().decode(output[3]).decodeToString())
        assertEquals(setOf("u","p","urls"), payload.keys().asSequence().toSet())
        assertEquals("fixture-secret", payload.getString("p"))
        assertEquals("TURN_CREDS|$hash|$nonce|cancel\n", request.cancellation().decodeToString())
        assertFalse(request.toString().contains(hash))
    }
}
