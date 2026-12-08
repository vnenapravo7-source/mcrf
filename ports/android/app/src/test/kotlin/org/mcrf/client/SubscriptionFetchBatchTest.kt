package org.mcrf.client

import java.util.concurrent.CancellationException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionFetchBatchTest {
    private val expiredUrl = "https://expired.example/sub"
    private val healthyUrl = "https://fresh.example/sub"
    private val oldExpired = "trojan://fixture@expired.example:443?security=tls#Retained"
    private val oldHealthy = "trojan://fixture@old.example:443?security=tls#Old"
    private val newHealthy = "trojan://fixture@fresh.example:443?security=tls#Fresh"

    @Test
    fun expiredSourceKeepsOldServersWhileHealthySourceUpdates() {
        val catalogue = ConnectionCatalogue("")
        catalogue.replaceSubscription(expiredUrl, ServerImport.read(oldExpired))
        catalogue.replaceSubscription(healthyUrl, ServerImport.read(oldHealthy), userAgent = "FixtureAgent")
        val batch = SubscriptionFetchBatch.fetch(catalogue.subscriptions(), "DefaultAgent") { url, agent ->
            if (url == expiredUrl) throw IllegalArgumentException("Сервер подписки вернул HTTP 410.")
            assertEquals(healthyUrl, url)
            assertEquals("FixtureAgent", agent)
            SubscriptionClient.Downloaded(ServerImport.read(newHealthy), JSONObject(), agent)
        }
        val changes = catalogue.refreshFetched(batch.downloads, true, batch.expectedIds)
            .copy(failedSubscriptions = batch.failedCount)

        assertEquals(SubscriptionChanges(added = 1, removed = 1, subscriptions = 1, failedSubscriptions = 1), changes)
        assertEquals(setOf(oldExpired, newHealthy), catalogue.entries().map { it.original }.toSet())
        assertTrue(changes.summary().contains("не обновились: 1"))
        assertTrue(batch.failureDetails().contains("SUBSCRIPTION_HTTP_410"))
        assertFalse(batch.failureDetails().contains(expiredUrl))
    }

    @Test
    fun cancelledBatchNeverProducesACommit() {
        val catalogue = ConnectionCatalogue("")
        catalogue.replaceSubscription(expiredUrl, ServerImport.read(oldExpired))
        catalogue.replaceSubscription(healthyUrl, ServerImport.read(oldHealthy))
        val requested = mutableListOf<String>()
        assertThrows(CancellationException::class.java) {
            SubscriptionFetchBatch.fetch(catalogue.subscriptions(), "DefaultAgent") { url, _ ->
                requested += url
                if (requested.size == 2) throw CancellationException()
                SubscriptionClient.Downloaded(ServerImport.read(newHealthy), JSONObject())
            }
        }
        assertEquals(2, requested.size)
        assertEquals(setOf(oldExpired, oldHealthy), catalogue.entries().map { it.original }.toSet())
    }
}
