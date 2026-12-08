package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.net.URI

class EnginePackageTest {
    @Test fun manualDownloadAcceptsOnlyTheResolvedOfficialAssetForCurrentAbi() {
        val tag = EnginePackage.ANDROID_STABLE_RELEASE
        val abi = "arm64-v8a"
        val name = EngineModules.assetName("sing-box", abi)
        val url = URI("https://github.com/${EnginePackage.REPOSITORY}/releases/download/$tag/$name")
        val asset = EnginePackage(abi, tag, url, 1024L, "0".repeat(64), "sing-box", 15)
        assertEquals(url, asset.manualDownloadUrl(abi))
        assertNull(asset.manualDownloadUrl("x86_64"))
        assertNull(asset.copy(engine = "steer").manualDownloadUrl(abi))
        assertNull(asset.copy(url = URI("https://example.test/$name")).manualDownloadUrl(abi))
        assertNull(asset.copy(url = URI("$url?unexpected=1")).manualDownloadUrl(abi))
    }
    @Test fun enduringWindowsCatalogueWinsRegardlessOfReleaseCreationOrder() {
        val old=releases().getJSONObject(0)
        val unified=JSONObject(old.toString()).put("tag_name",EnginePackage.CATALOGUE_RELEASE)
        unified.getJSONArray("assets").getJSONObject(0).put("browser_download_url",
            "https://github.com/${EnginePackage.REPOSITORY}/releases/download/${EnginePackage.CATALOGUE_RELEASE}/mcrf-engines-arm64-v8a-release.apk")
        assertEquals(EnginePackage.CATALOGUE_RELEASE,EnginePackage.find(JSONArray().put(old).put(unified),"arm64-v8a").version)
        unified.put("draft",true)
        assertEquals("android-engines-1",EnginePackage.find(JSONArray().put(old).put(unified),"arm64-v8a").version)
    }
    private val bytes = ByteArray(70000) { (it % 251).toByte() }
    private val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun releases(abi: String = "arm64-v8a") = JSONArray().put(JSONObject().put("tag_name", "android-engines-1").put("draft", false)
        .put("assets", JSONArray().put(JSONObject().put("name", "mcrf-engines-$abi-release.apk").put("state", "uploaded")
            .put("size", bytes.size).put("digest", "sha256:$hash")
            .put("browser_download_url", "https://github.com/${EnginePackage.REPOSITORY}/releases/download/android-engines-1/mcrf-engines-$abi-release.apk"))))
    private fun fails(block: () -> Unit) { try { block(); fail("must reject") } catch (_: IllegalArgumentException) { } }
    @Test fun primaryXrayCataloguePinsExactApkSourceAndAbi() {
        val kind = ClientXrayPrimaryIdentity.KIND
        val commit = "a".repeat(40)
        val source = "b".repeat(64)
        val tag = EnginePackage.ANDROID_STABLE_RELEASE
        val release = releases().getJSONObject(0).put("tag_name", tag)
        val asset = release.getJSONArray("assets").getJSONObject(0)
        val name = ClientXrayPrimaryIdentity.assetName("arm64-v8a")
        asset.put("name", name)
            .put("browser_download_url", "https://github.com/${EnginePackage.REPOSITORY}/releases/download/$tag/$name")
            .put("label", "mcrf-source-commit=$commit; mcrf-source-sha256=$source; mcrf-version-code=12")
        val catalogue = JSONArray().put(release)
        val selected = EnginePackage.find(catalogue, "arm64-v8a", kind)
        val pin = selected.xrayPrimaryPin()
        assertEquals(hash, pin.apkSha256)
        assertEquals(commit, pin.sourceCommit)
        assertEquals(source, pin.sourceSha256)
        assertEquals(12L, pin.versionCode)
        assertEquals(setOf("arm64-v8a"), pin.abis)
        fails { EnginePackage.find(catalogue, "armeabi-v7a", kind) }
        fails { selected.copy(abi = "x86_64").xrayPrimaryPin() }
        val label = asset.getString("label")
        asset.put("label", "mcrf-version-code=12")
        fails { EnginePackage.find(catalogue, "arm64-v8a", kind) }
        asset.put("label", "$label; mcrf-version-code=13")
        fails { EnginePackage.find(catalogue, "arm64-v8a", kind) }
        asset.put("label", label)
        release.put("draft", true)
        fails { EnginePackage.find(catalogue, "arm64-v8a", kind) }
    }
    @Test fun brokenReleaseListingUsesVerifiedKnownTag() {
        val tag = EnginePackage.ANDROID_STABLE_RELEASE
        val stable = releases().getJSONObject(0).put("tag_name", tag)
        stable.getJSONArray("assets").getJSONObject(0).put("browser_download_url",
            "https://github.com/${EnginePackage.REPOSITORY}/releases/download/$tag/mcrf-engines-arm64-v8a-release.apk")
        val calls = mutableListOf<String>()
        val catalogue = EnginePackages.catalogue(beta = false) { path ->
            calls += path
            when (path) {
                "/releases?per_page=30" -> throw java.io.IOException("controlled list failure")
                "/releases/tags/$tag" -> stable.toString()
                else -> JSONObject().put("tag_name", "unexpected-tag").toString()
            }
        }
        assertEquals(listOf("/releases?per_page=30", "/releases/tags/$tag",
            "/releases/tags/${EnginePackage.CATALOGUE_RELEASE}"), calls)
        assertEquals(tag, EnginePackage.find(catalogue, "arm64-v8a").version)
        assertEquals(hash, EnginePackage.find(catalogue, "arm64-v8a").sha256)
    }

    @Test fun brokenListingWithNoTrustedTagsPreservesOriginalFailure() {
        val failure = java.io.IOException("controlled list failure")
        val result = runCatching {
            EnginePackages.catalogue(beta = false) { path ->
                if (path.startsWith("/releases?")) throw failure
                JSONObject().put("tag_name", path.substringAfterLast('/')).put("draft", true).toString()
            }
        }
        assertSame(failure, result.exceptionOrNull())
    }

    @Test fun dnsFailureDoesNotRetryTheSameGithubHost() {
        var requests = 0
        val failure = java.net.UnknownHostException("controlled DNS failure")
        val result = runCatching {
            EnginePackages.catalogue(beta = false) {
                requests++
                throw failure
            }
        }
        assertSame(failure, result.exceptionOrNull())
        assertEquals(1, requests)
    }

    @Test fun exactAbiAndActualSize() {
        val asset = EnginePackage.find(releases(), "arm64-v8a")
        assertEquals(70000L, asset.bytes); assertEquals(hash, asset.sha256)
        assertEquals("armeabi-v7a", EnginePackage.abi(listOf("arm64-v8a", "armeabi-v7a"), false))
        assertEquals("arm64-v8a", EnginePackage.abi(listOf("arm64-v8a", "armeabi-v7a"), true))
        fails { EnginePackage.find(releases(), "x86_64") }
    }
    @Test fun rejectsUnpublishedDraftAndNoDigest() {
        fails { EnginePackage.find(JSONArray(), "arm64-v8a") }
        fails { EnginePackage.find(releases().apply { getJSONObject(0).put("draft", true) }, "arm64-v8a") }
        fails { EnginePackage.find(releases().apply { getJSONObject(0).put("prerelease", true) }, "arm64-v8a") }
        fails { EnginePackage.find(releases().apply { getJSONObject(0).getJSONArray("assets").getJSONObject(0).remove("digest") }, "arm64-v8a") }
    }
    @Test fun rejectsOtherRepoDowngradeOversizedAndBadDigest() {
        listOf("http://github.com/a.apk", "https://example.com/a.apk", "https://github.com/attacker/project/releases/download/android-engines-1/a.apk").forEach { url ->
            fails { EnginePackage.find(releases().apply { getJSONObject(0).getJSONArray("assets").getJSONObject(0).put("browser_download_url", url) }, "arm64-v8a") }
        }
        fails { EnginePackage.find(releases().apply { getJSONObject(0).getJSONArray("assets").getJSONObject(0).put("size", EnginePackage.MAX_BYTES + 1) }, "arm64-v8a") }
        assertFalse(EnginePackage.allowed(URI("https://evil.release-assets.githubusercontent.com/file")))
        assertFalse(EnginePackage.allowed(URI("http://release-assets.githubusercontent.com/file")))
        assertTrue(EnginePackage.allowed(URI("https://release-assets.githubusercontent.com/file?signature=fixture")))
    }
    private class AssetConnection(uri:URI,private val status:Int,private val body:ByteArray,
        private val redirect:String?=null,private val failure:java.io.IOException?=null,
        private val declaredBytes:Long=-1L) :
        javax.net.ssl.HttpsURLConnection(uri.toURL()) {
        override fun getResponseCode():Int { failure?.let {throw it};return status }
        override fun getHeaderField(name:String):String?=redirect.takeIf {name=="Location"}
        override fun getContentLengthLong() = declaredBytes
        override fun getInputStream()=ByteArrayInputStream(body)
        override fun getCipherSuite()="fixture"
        override fun getLocalCertificates():Array<java.security.cert.Certificate>?=null
        override fun getServerCertificates():Array<java.security.cert.Certificate>?=null
        override fun connect()=Unit
        override fun disconnect()=Unit
        override fun usingProxy()=false
    }

    @Test fun temporaryAssetFailuresRetryFromTheOriginalPinnedUrlOnce() {
        val asset=EnginePackage.find(releases(),"arm64-v8a")
        for(mode in listOf("short","declared-short","timeout","reset","unavailable")){
            val file=java.io.File.createTempFile("mcrf-engine-fixture", ".apk")
            try {
                val requests=mutableListOf<URI>()
                val progress=mutableListOf<Long>()
                val cdn=URI("https://release-assets.githubusercontent.com/fixture?signature=owned")
                EnginePackages.downloadVerifiedBytes(asset,file,{false},{progress+=it}){url->
                    requests+=url
                    when(requests.size) {
                        1,3 -> AssetConnection(url,302,byteArrayOf(),cdn.toString())
                        2 -> when(mode){
                            "short" -> AssetConnection(url,200,bytes.copyOf(1000))
                            "declared-short" -> AssetConnection(url,200,bytes.copyOf(1000),declaredBytes=1000L)
                            "timeout" -> AssetConnection(url,0,byteArrayOf(),failure=java.net.SocketTimeoutException())
                            "reset" -> AssetConnection(url,0,byteArrayOf(),failure=java.net.SocketException())
                            else -> AssetConnection(url,503,byteArrayOf())
                        }
                        else -> AssetConnection(url,200,bytes)
                    }
                }
                assertEquals(listOf(asset.url,cdn,asset.url,cdn),requests)
                assertTrue(progress.contains(0L))
                assertArrayEquals(bytes,file.readBytes())
            } finally { file.delete() }
        }
    }

    @Test fun integrityFailureRefusalOrCancellationNeverTriggerARetry() {
        val asset=EnginePackage.find(releases(),"arm64-v8a")
        val file=java.io.File.createTempFile("mcrf-engine-fixture", ".apk")
        try {
            for(status in listOf(403,429,200)){
                var requests=0
                fails {
                    EnginePackages.downloadVerifiedBytes(asset,file,{false},{}){url->
                        requests++
                        AssetConnection(url,status,bytes.clone().apply {this[10]=0})
                    }
                }
                assertEquals(1,requests)
            }
            var requests=0
            assertThrows(EnginePackage.Truncated::class.java) {
                EnginePackages.downloadVerifiedBytes(asset,file,{false},{}){url->
                    requests++
                    AssetConnection(url,200,bytes.copyOf(1))
                }
            }
            assertEquals(2,requests)
            var oversizedRequests = 0
            fails {
                EnginePackages.downloadVerifiedBytes(asset,file,{false},{}){url->
                    oversizedRequests++
                    AssetConnection(url,200,bytes,declaredBytes=asset.bytes+1)
                }
            }
            assertEquals(1,oversizedRequests)
            assertThrows(IllegalStateException::class.java) {
                EnginePackages.downloadVerifiedBytes(asset,file,{true},{}){error("Cancel before opening the network")}
            }
        } finally { file.delete() }
    }

    @Test fun streamingIntegrityAndBounds() {
        val asset = EnginePackage.find(releases(), "arm64-v8a")
        val output = ByteArrayOutputStream()
        val progress = mutableListOf<Int>()
        EnginePackage.copyVerified(ByteArrayInputStream(bytes), output, asset, { false }) { received ->
            assertEquals(output.size().toLong(), received)
            progress += AppUpdatePresentation.progressPercent(received, asset.bytes)
        }
        assertEquals(listOf(93, 100), progress)
        assertArrayEquals(bytes, output.toByteArray())
        listOf(bytes.copyOf(69999), bytes + byteArrayOf(0), bytes.clone().apply { this[7] = 0 }).forEach {
            fails { EnginePackage.copyVerified(ByteArrayInputStream(it), ByteArrayOutputStream(), asset, { false }, {}) }
        }
    }
    @Test fun cancellationDoesNotAcceptPartialDownload() {
        try { EnginePackage.copyVerified(ByteArrayInputStream(bytes), ByteArrayOutputStream(), EnginePackage.find(releases(), "arm64-v8a"), { true }, {}); fail("must cancel") }
        catch (_: IllegalStateException) { }
    }
    @Test fun installedReceiptRequiresExactDownloadedApk() {
        val asset=EnginePackage.find(releases(),"arm64-v8a")
        assertTrue(asset.matchesInstalled(bytes.size.toLong()){ByteArrayInputStream(bytes)})
        assertFalse(asset.matchesInstalled(bytes.size.toLong()){ByteArrayInputStream(bytes.clone().apply {this[9]=0})})
        assertFalse(asset.matchesInstalled(bytes.size.toLong()){ByteArrayInputStream(bytes.copyOf(bytes.size-1))})
        assertFalse(asset.matchesInstalled(bytes.size.toLong()){ByteArrayInputStream(bytes+byteArrayOf(1))})
    }
    @Test fun installedReceiptRefusesOldSizeWithoutReadingAndHandlesMissingFile() {
        val asset=EnginePackage.find(releases(),"arm64-v8a")
        assertFalse(asset.matchesInstalled(bytes.size.toLong()-1){error("must not open a different-sized installed APK")})
        assertFalse(asset.matchesInstalled(bytes.size.toLong()){throw java.io.FileNotFoundException("fixture")})
    }
    @Test fun planPreservesMixedImportWithoutCommitting() {
        val ordinary = "socks://127.0.0.1:1080#fixture"
        val carrier = JSONObject().put("type", "openflux").put("name", "fixture").put("secret", "fixture encryption secret")
            .put("negotiate", true).put("transports", JSONArray().put(JSONObject().put("type", "direct").put("dial", "127.0.0.1:24444")))
        val link = OpenFluxProfile.share(carrier); var calls = 0
        val plan = ImportPlan.prepare("$ordinary\n$link\nhttps://fixture.invalid/sub\nhttps://fixture.invalid/sub") {
            calls++; SubscriptionClient.Downloaded(ServerImport.read(ordinary), JSONObject().put("total", 500))
        }
        assertEquals(1, calls); assertEquals(setOf("openflux"), plan.engines); assertEquals(2, plan.entries.size)
        assertEquals(500, plan.subscriptions.values.single().metadata.getInt("total"))
        fails { ImportPlan.prepare("qwdtt://placeholder") { error("no fetch") } }
    }
}
