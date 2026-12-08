package org.mcrf.client

import java.util.concurrent.CancellationException
import org.json.JSONObject

internal class SubscriptionFetchBatch private constructor(
    val downloads: Map<String, SubscriptionClient.Downloaded>,
    val expectedIds: Map<String, String>,
    private val failures: Map<String, Int>,
) {
    val failedCount get() = failures.values.sum()

    fun failureDetails() = failures.entries.joinToString(" · ") { (reason, count) -> "$count — $reason" }

    companion object {
        fun fetch(
            subscriptions: List<JSONObject>,
            defaultAgent: String,
            checkActive: () -> Unit = {},
            download: (String, String) -> SubscriptionClient.Downloaded,
        ): SubscriptionFetchBatch {
            val downloads = linkedMapOf<String, SubscriptionClient.Downloaded>()
            val expected = linkedMapOf<String, String>()
            val failures = linkedMapOf<String, Int>()
            val budget = SubscriptionPayloadBudget()
            for (subscription in subscriptions) {
                checkActive()
                try {
                    val id = subscription.getString("id")
                    val url = subscription.getString("url")
                    val agent = subscription.optString("userAgent").ifEmpty { defaultAgent }
                    val response = download(url, agent)
                    budget.accept(url, response)
                    downloads[url] = response
                    expected[url] = id
                } catch (cancelled: InterruptedException) {
                    throw cancelled
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val reason = SubscriptionFailure.describe(error)
                    failures[reason] = (failures[reason] ?: 0) + 1
                }
            }
            checkActive()
            return SubscriptionFetchBatch(downloads, expected, failures)
        }
    }
}
