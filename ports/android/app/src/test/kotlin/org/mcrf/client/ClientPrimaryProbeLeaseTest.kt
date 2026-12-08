package org.mcrf.client

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ClientPrimaryProbeLeaseTest {
    @get:Rule val folder=TemporaryFolder()

    @Test fun leaseRejectsAnotherOwnerUntilReleaseAndStaleCloseDoesNotReleaseReplacement() {
        val directory=folder.newFolder()
        val original=ClientPrimaryProbeLease.acquire(directory)
        original.use {assertNull(ClientPrimaryProbeLease.tryAcquire(directory))}
        ClientPrimaryProbeLease.acquire(directory).use {
            original.close()
            assertNull(ClientPrimaryProbeLease.tryAcquire(directory))
        }
        ClientPrimaryProbeLease.tryAcquire(directory).use {assertNotNull(it)}
    }
}
