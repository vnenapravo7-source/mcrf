package org.mcrf.engines.singbox

import org.junit.Assert.assertEquals
import org.junit.Test

class SingBoxValidationFieldTest {
    @Test fun recognisesOnlyIntrinsicErrorsAtAnExactNativeLocation() {
        assertEquals("outbound_54", SingBoxValidationField.of(
            "initialize outbound[54] vless[private-tag]: unknown uTLS fingerprint: private-value"))
        assertEquals("outbound_7", SingBoxValidationField.of(
            "initialize outbound[7] vless[private-tag]: create client transport: xhttp: v2ray-xhttp: session_table/session_length yield fewer than 2147483648 possible ids"))
        assertEquals("config", SingBoxValidationField.of(
            "initialize outbound[7] vless[private-tag]: unsupported dependency outbound[99]"))
        assertEquals("config", SingBoxValidationField.of(
            "decode config: value: initialize outbound[7] vless[private-tag]: unknown uTLS fingerprint: private-value"))
    }
}
