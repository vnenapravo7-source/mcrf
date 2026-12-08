package org.mcrf.client

import android.content.Context
import org.json.JSONObject

/** Test-only, specific incident. Preparing a candidate performs no I/O. */
internal object ProfileStoreRecoveryCandidate {
    const val APPROVABLE_TIMESTAMP = 1796500843923L
    private val stores = setOf("profile.enc", "connections.enc", "routing.enc", "preferences.enc")
    class Candidate internal constructor(internal val values: Map<String, String>, val at: Long,
        val latestTwoCataloguesEqual: Boolean, val parsedEntryCount: Int) {
        override fun toString() = "RecoveryCandidate(values hidden)"
    }

    fun prepare(history: String, currentOtherStores: Map<String, String>, at: Long): Candidate {
        require(at == APPROVABLE_TIMESTAMP)
        require(currentOtherStores.keys == stores - "connections.enc")
        CompatibilityImportFormats.validateJsonDepth(history)
        val document = JSONObject(history)
        require(document.getInt("version") == 1)
        val array = document.getJSONArray("entries")
        require(array.length() in 2..ChangeHistoryStore.MAX_COUNT)
        val entries = (0 until array.length()).map(array::getJSONObject).sortedByDescending { it.getLong("at") }
        val selected = entries.single { it.getLong("at") == at }
        fun source(entry: JSONObject) = entry.getJSONObject("stores").getString("connections.enc")
        val catalogueSource = source(selected)
        require(catalogueSource.toByteArray(Charsets.UTF_8).size <= ServerImport.MAX_BYTES)
        CompatibilityImportFormats.validateJsonDepth(catalogueSource)
        val catalogueJson = JSONObject(catalogueSource)
        require(catalogueJson.getJSONArray("servers").length() == 3)
        require(catalogueJson.getJSONArray("subscriptions").length() == 0)
        val catalogue = ConnectionCatalogue(catalogueSource)
        require(catalogue.entries().size == 3)
        currentOtherStores.forEach { (name, value) ->
            if (name != "profile.enc") {
                require(value.isNotEmpty())
                CompatibilityImportFormats.validateJsonDepth(value)
                JSONObject(value)
            }
        }
        val values = currentOtherStores.toMap() + ("connections.enc" to catalogueSource)
        require(values.keys == stores)
        return Candidate(values, at,
            ChangeHistoryStore.equivalent("connections.enc", source(entries[0]), source(entries[1])), catalogue.entries().size)
    }

    /** Invoked only by the explicit timestamp-bound approved instrumentation mode. */
    fun commitApproved(context: Context, candidate: Candidate, explicitlyApprovedTimestamp: Long,
        userApprovedThisRecovery: Boolean): String {
        require(userApprovedThisRecovery && explicitlyApprovedTimestamp == APPROVABLE_TIMESTAMP && candidate.at == explicitlyApprovedTimestamp)
        require(BuildConfig.DEBUG && context.packageName == "org.mcrf.client")
        // Fresh generation keeps every original encrypted root file and root history unchanged.
        // Suppressing history avoids reading the corrupt current connections store.
        return synchronized(ProfileStore.storageLock) {
            require(ProfileStore.generation(context).isEmpty())
            val current = (stores - "connections.enc").associateWith { ProfileStore(context, it).read() }
            require(current.all { (key, value) -> candidate.values[key] == value })
            val generation = ProfileStore.withoutHistory { ProfileStore.replaceAll(context, candidate.values) }
            require(ProfileStore.snapshot(context) == candidate.values)
            require(ConnectionCatalogue(ProfileStore(context, "connections.enc").read()).entries().size == 3)
            generation
        }
    }
}
