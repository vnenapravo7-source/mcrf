package org.mcrf.client

import android.app.Instrumentation
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.os.Bundle
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** Reads copies by default. Specific approved incident recovery requires two additional arguments. */
class ProfileStoreRecoveryDiagnosticsInstrumentation : Instrumentation() {
    private var allowed = false
    private var commitApproved = false
    private var approvedTimestamp: Long? = null
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        allowed = arguments?.getString("allowReadOnlyRecovery") == "true"
        commitApproved = arguments?.getString("commitApprovedCatalogueRecovery") == "true"
        approvedTimestamp = arguments?.getString("approvedRecoveryTimestamp")?.toLongOrNull()
        start()
    }

    override fun onStart() {
        val report = Bundle()
        val names = listOf("profile.enc", "connections.enc", "routing.enc", "preferences.enc", "change-history.enc")
        var temporary: File? = null
        try {
            check(allowed && BuildConfig.DEBUG)
            if (commitApproved) check(approvedTimestamp == ProfileStoreRecoveryCandidate.APPROVABLE_TIMESTAMP)
            check(targetContext.packageName == "org.mcrf.client")
            check(targetContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
            check(android.os.Process.myUid() == targetContext.applicationInfo.uid)
            // ProfileStore.key() would create a key if absent; refuse before invoking it.
            check(KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias("mcrf-profile-v1"))
            val root = targetContext.filesDir.canonicalFile
            fun digest(file: File): String? = if (!file.exists()) null else {
                check(file.isFile && !java.nio.file.Files.isSymbolicLink(file.toPath()))
                check(file.length() <= 8L * 1024 * 1024)
                MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
            }
            val before = names.associateWith { digest(File(root, it)) }
            temporary = File(targetContext.cacheDir, "owned-recovery-read-" + java.util.UUID.randomUUID())
            check(temporary.mkdir())
            android.system.Os.chmod(temporary.path, 0x1c0)
            val copy = checkNotNull(temporary)
            names.forEach { name ->
                val source = File(root, name)
                if (before[name] != null) {
                    source.copyTo(File(copy, name), overwrite = false)
                    check(digest(File(copy, name)) == before[name])
                }
            }
            // All exact encrypted root files are copied before the first decryption.
            val isolated = object : ContextWrapper(targetContext) { override fun getFilesDir() = copy }
            val result = JSONObject()
            val decodedStores = mutableMapOf<String, String>()
            var prepared: ProfileStoreRecoveryCandidate.Candidate? = null
            names.forEach { name ->
                val state = JSONObject().put("present", before[name] != null)
                try {
                    val decoded = ProfileStore(isolated, name).read()
                    decodedStores[name] = decoded
                    state.put("decrypt", "PASS").put("empty", decoded.isEmpty())
                    if (decoded.isNotEmpty()) {
                        CompatibilityImportFormats.validateJsonDepth(decoded)
                        val document = JSONObject(decoded)
                        state.put("jsonObject", true).put("jsonFieldCount", document.length())
                        if (name == "connections.enc") state.put("catalogue", catalogue(document))
                        if (name == "change-history.enc") {
                            state.put("version", document.optInt("version", -1))
                            val entries = document.getJSONArray("entries")
                            check(entries.length() <= ChangeHistoryStore.MAX_COUNT)
                            state.put("snapshotCount", entries.length())
                            val summaries = JSONArray()
                            repeat(entries.length()) { index ->
                                summaries.put(snapshot(entries.getJSONObject(index)))
                            }
                            state.put("snapshots", summaries)
                            document.optJSONObject("undo")?.let { state.put("undo", snapshot(it)) }
                        }
                    }
                } catch (error: Throwable) {
                    state.put("exceptionClass", error.javaClass.simpleName)
                    state.put("causeClass", error.cause?.javaClass?.simpleName ?: "none")
                }
                result.put(name, state)
            }
            try {
                val candidate = ProfileStoreRecoveryCandidate.prepare(
                    decodedStores.getValue("change-history.enc"),
                    setOf("profile.enc", "routing.enc", "preferences.enc").associateWith(decodedStores::getValue),
                    ProfileStoreRecoveryCandidate.APPROVABLE_TIMESTAMP)
                prepared = candidate
                report.putBoolean("candidateValidated", true)
                report.putLong("candidateTimestamp", candidate.at)
                report.putBoolean("latestTwoCataloguesEqual", candidate.latestTwoCataloguesEqual)
                report.putInt("candidateParsedEntryCount", candidate.parsedEntryCount)
                report.putString("candidateCommit", "NOT_INVOKED")
            } catch (error: Throwable) {
                report.putBoolean("candidateValidated", false)
                report.putString("candidateValidationExceptionClass", error.javaClass.simpleName)
            }
            val unchanged = names.all { digest(File(root, it)) == before[it] }
            report.putBoolean("originalEncryptedRootsUnchanged", unchanged)
            check(unchanged)
            if (commitApproved) {
                val candidate = checkNotNull(prepared)
                val generation = ProfileStoreRecoveryCandidate.commitApproved(targetContext, candidate,
                    checkNotNull(approvedTimestamp), userApprovedThisRecovery = true)
                check(names.all { digest(File(root, it)) == before[it] })
                report.putBoolean("originalEncryptedRootsUnchangedAfterCommit", true)
                report.putBoolean("newGenerationActive", ProfileStore.generation(targetContext) == generation)
                report.putString("candidateCommit", "APPROVED_CATALOGUE_NEW_GENERATION_VERIFIED")
            }
            report.putString("recoveryDiagnostics", result.toString())
            report.putString("result", if (commitApproved) "APPROVED_CATALOGUE_RECOVERY_COMPLETE" else "READ_ONLY_COPY_DIAGNOSTICS_COMPLETE")
            finish(android.app.Activity.RESULT_OK, report)
        } catch (error: Throwable) {
            report.putString("result", if (commitApproved) "APPROVED_RECOVERY_REQUIRES_REVIEW" else "READ_ONLY_DIAGNOSTICS_REFUSED")
            report.putString("exceptionClass", error.javaClass.simpleName)
            finish(android.app.Activity.RESULT_CANCELED, report)
        } finally {
            // Only exact files made by this run, no recursive deletion or live-store mutation.
            temporary?.let { directory -> names.forEach { File(directory, it).delete() }; directory.delete() }
        }
    }

    private fun catalogue(document: JSONObject): JSONObject {
        val manual = document.getJSONArray("servers")
        val subscriptions = document.optJSONArray("subscriptions") ?: JSONArray()
        var subscribed = 0
        repeat(subscriptions.length()) { subscribed += subscriptions.getJSONObject(it).getJSONArray("servers").length() }
        return JSONObject().put("version", document.optInt("version", -1))
            .put("manualCount", manual.length()).put("subscriptionCount", subscriptions.length())
            .put("subscriptionServerCount", subscribed).put("nonempty", manual.length() + subscribed > 0)
    }

    private fun snapshot(item: JSONObject): JSONObject {
        val result = JSONObject().put("at", item.getLong("at"))
        try {
            val stores = item.getJSONObject("stores")
            result.put("storeCount", stores.length())
            val source = stores.getString("connections.enc")
            CompatibilityImportFormats.validateJsonDepth(source)
            result.put("catalogue", catalogue(JSONObject(source)))
        } catch (error: Throwable) { result.put("exceptionClass", error.javaClass.simpleName) }
        return result
    }
}
