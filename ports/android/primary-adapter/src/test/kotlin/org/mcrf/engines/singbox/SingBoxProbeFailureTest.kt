package org.mcrf.engines.singbox

import org.junit.Assert.assertEquals
import org.junit.Test

class SingBoxProbeFailureTest {
    @Test fun safeCategoriesNeverReturnPrivateEndpointsOrNativeMessages() {
        val samples=mapOf(
            "lookup private.example: i/o timeout token=secret" to "DNS",
            "lookup certificate.example: no such host" to "DNS",
            "x509: certificate signed by unknown authority https://user:secret@private.example" to "TLS",
            "dial tcp private.example: network is unreachable" to "NETWORK",
            "connect: connection refused" to "REFUSED",
            "context deadline exceeded" to "TIMEOUT",
            "read: connection reset by peer" to "CLOSED",
            "Get \"https://private.invalid/token\": EOF" to "CLOSED",
            "quic: no recent network activity" to "TIMEOUT",
            "authentication failed token=secret" to "AUTH",
            "unexpected status code: 403 private-body" to "HTTP",
            "unexpected HTTP response with status 502 Bad Gateway" to "HTTP",
            "context canceled" to "CANCELLED",
            "private custom error password=secret" to "UNKNOWN")
        samples.forEach {(text,expected)->assertEquals(expected,SingBoxProbeFailure.classify(text))}
        assertEquals("unexpected response",SingBoxProbeFailure.safeUnknownShape(
            "Get https://private.invalid/my-secret: unexpected response"))
    }
}
