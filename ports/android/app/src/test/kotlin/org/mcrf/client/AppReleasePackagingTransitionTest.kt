package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Future tags below are synthetic release-feed data, not real releases. */
class AppReleasePackagingTransitionTest {
    private val names=mapOf("arm64-v8a" to "arm64-v8a-release.apk","armeabi-v7a" to "armeabi-v7a-release.apk","x86_64" to "androidApp-x86_64-release.apk")
    private fun release(version:String,code:Long,files:List<String>,beta:Boolean=false):JSONObject {
        val tag="android-v$version"
        return JSONObject().put("tag_name",tag).put("draft",false).put("prerelease",beta).put("assets",JSONArray(files.map {name->
            JSONObject().put("name",name).put("state","uploaded").put("size",12345).put("digest","sha256:"+"a".repeat(64)).put("label","mcrf-version-code=$code")
                .put("browser_download_url","https://github.com/${EnginePackage.REPOSITORY}/releases/download/$tag/$name")
        }))
    }
    @Test fun splitToFutureUniversalAndBackAutomaticallyOnEveryCpu() {
        val split=release("2.0.2",10269,names.values.toList())
        val universal=release("2.0.3",10270,listOf("mcrf-android-universal-release.apk"))
        val splitAgain=release("2.0.4",10271,names.values.toList())
        for((abi,name) in names) {
            val first=AppRelease.find(JSONArray().put(split).put(universal),abi,installedCode=10269)!!
            assertEquals("android-v2.0.3",first.asset.version)
            assertTrue(first.asset.url.path.endsWith("/mcrf-android-universal-release.apk"))
            assertTrue(AppUpdatePresentation.newer(first.asset.version,"2.0.2"))
            // An older matching ABI must not hide the newer Universal release.
            val second=AppRelease.find(JSONArray().put(universal).put(split).put(splitAgain),abi,installedCode=10270)!!
            assertEquals("android-v2.0.4",second.asset.version);assertTrue(second.asset.url.path.endsWith("/$name"))
            assertTrue(AppUpdatePresentation.newer(second.asset.version,"2.0.3"))
        }
    }
    @Test fun futureBetaCanChangePackagingWithoutLeavingOptInChannel() {
        val universal=release("2.0.3-beta.10271",10271,listOf(MobileBetaUpdates.APP_ASSET),true)
        val split=release("2.0.3-beta.10272",10272,names.keys.map {"mcrf-android-beta-$it-release.apk"},true)
        for(abi in names.keys) {
            assertNull(AppRelease.find(JSONArray().put(universal),abi,installedCode=10270))
            assertTrue(AppRelease.find(JSONArray().put(universal),abi,beta=true,installedCode=10270)!!.asset.url.path.endsWith("/"+MobileBetaUpdates.APP_ASSET))
            assertTrue(AppRelease.find(JSONArray().put(universal).put(split),abi,beta=true,installedCode=10271)!!.asset.url.path.endsWith("/mcrf-android-beta-$abi-release.apk"))
        }
    }
    @Test fun universalFallbackKeepsVersionAndIntegrityGuards() {
        val universal=release("2.0.3",10270,listOf("mcrf-android-universal-release.apk"))
        assertNull(AppRelease.find(JSONArray().put(universal),"arm64-v8a",installedCode=10271))
        val split=release("2.0.2",10269,names.values.toList())
        universal.getJSONArray("assets").getJSONObject(0).put("digest","")
        assertThrows(IllegalArgumentException::class.java){AppRelease.find(JSONArray().put(split).put(universal),"arm64-v8a",installedCode=10269)}
    }
}
