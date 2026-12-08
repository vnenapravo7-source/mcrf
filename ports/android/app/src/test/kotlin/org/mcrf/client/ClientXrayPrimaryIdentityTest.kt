package org.mcrf.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ClientXrayPrimaryIdentityTest {
    private val identity = ClientXrayPrimaryIdentity
    private val abis = setOf("arm64-v8a", "x86_64")
    private val pin = ClientXrayPrimaryIdentity.Pin("a".repeat(64), 7, "b".repeat(40), "c".repeat(64), abis)
    private val signer = setOf("current")
    private val metadata = mapOf(
        "org.mcrf.engines.kind" to identity.KIND,
        "org.mcrf.engines.primary-core" to 1,
        "org.mcrf.engine.spi.version" to 1,
        "org.mcrf.engine.core.api" to 1,
        "org.mcrf.engines.core-api" to 1,
        "org.mcrf.engine.entry" to identity.ENTRY,
        "org.mcrf.engines.entry" to identity.ENTRY,
        "org.mcrf.engines.source.repository" to identity.SOURCE_REPOSITORY,
        "org.mcrf.engines.source.version" to pin.sourceCommit,
        "org.mcrf.engines.source.sha256" to pin.sourceSha256,
        "org.mcrf.engine.abis" to "arm64-v8a,x86_64",
    )

    @Test fun requiresPackageAndCurrentSignerIdentity() {
        verify()
        assertThrows(IllegalArgumentException::class.java) { verify(packageId = "org.mcrf.engines.xray") }
        assertThrows(IllegalArgumentException::class.java) { verify(versionCode = 6) }
        assertThrows(IllegalArgumentException::class.java) { verify(current = setOf("old")) }
        assertThrows(IllegalArgumentException::class.java) { verify(current = emptySet()) }
        assertThrows(IllegalArgumentException::class.java) { verify(current = signer + "extra") }
        assertThrows(IllegalArgumentException::class.java) { verify(split = true) }
    }

    @Test fun rejectsMalformedOrDifferentSourceAndSpiMetadata() {
        for (field in listOf("org.mcrf.engine.spi.version", "org.mcrf.engines.core-api")) {
            assertThrows(IllegalArgumentException::class.java) { verify(values = metadata + (field to "1")) }
        }
        for (field in listOf("org.mcrf.engines.source.sha256", "org.mcrf.engines.source.version", "org.mcrf.engine.entry")) {
            assertThrows(IllegalArgumentException::class.java) { verify(values = metadata + (field to "other")) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            verify(values = metadata + ("org.mcrf.engine.abis" to "arm64-v8a,arm64-v8a"))
        }
    }

    @Test fun usesProcessArchitectureAndExactNativeArchiveClosure() {
        assertEquals("arm64-v8a", identity.processAbi(pin, true, "aarch64", listOf("arm64-v8a")))
        assertEquals("x86_64", identity.processAbi(pin, true, "amd64", listOf("x86_64")))
        assertThrows(IllegalArgumentException::class.java) { identity.processAbi(pin, false, "aarch64", abis.toList()) }
        assertThrows(IllegalArgumentException::class.java) { identity.processAbi(pin, true, "aarch64", listOf("x86_64")) }

        val entries = abis.map { "lib/$it/libxray_primary.so" }
        identity.requireArchiveNativeEntries(pin, entries)
        for (rows in listOf(entries + entries.first(), entries.take(1), entries + "lib/arm64-v8a/libxray.so")) {
            assertThrows(IllegalArgumentException::class.java) { identity.requireArchiveNativeEntries(pin, rows) }
        }
    }

    @Test fun pinsCopyAbisAndRejectsUnsupportedAbi() {
        val mutableAbis = abis.toMutableSet()
        val captured = ClientXrayPrimaryIdentity.Pin(pin.apkSha256, pin.versionCode, pin.sourceCommit, pin.sourceSha256, mutableAbis)
        mutableAbis.clear()
        assertEquals(abis, captured.abis)
        assertThrows(IllegalArgumentException::class.java) {
            ClientXrayPrimaryIdentity.Pin(pin.apkSha256, pin.versionCode, pin.sourceCommit, pin.sourceSha256, setOf("armeabi-v7a"))
        }
    }

    private fun verify(
        values: Map<String, Any> = metadata,
        packageId: String = identity.PACKAGE,
        versionCode: Long = pin.versionCode,
        current: Set<String> = signer,
        split: Boolean = false,
    ) = identity.requireIdentity(pin, packageId, versionCode, true, split, current, signer, values::get)
}
