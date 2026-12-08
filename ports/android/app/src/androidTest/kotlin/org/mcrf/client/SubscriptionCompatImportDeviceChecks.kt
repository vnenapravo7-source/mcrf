package org.mcrf.client

import android.app.Instrumentation
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Real subscription request and catalogue round-trip; no VPN or device headers. */
internal object SubscriptionCompatImportDeviceChecks {
    fun run(test:Instrumentation,name:String,agent:String,apkSha256:String,sourceSha256:String,abi:String):String {
        val app=test.targetContext
        check(BuildConfig.DEBUG&&BuildConfig.ISOLATED_UI_FIXTURE)
        require(name.matches(Regex("mcrf-full-xray-input-[0-9a-f-]{36}\\.json")))
        require(agent in setOf("Happ","v2rayTun","v2raytun"))
        val input=File(app.cacheDir,name)
        require(input.canonicalFile.parentFile==app.cacheDir.canonicalFile&&!java.nio.file.Files.isSymbolicLink(input.toPath()))
        require(input.length() in 1..16384)
        val address=try {JSONObject(input.readText()).getString("url")}finally{check(input.delete())}
        val pin=ClientXrayPrimaryIdentity.Pin(apkSha256,9,"e662c22ab1096883c4df200a0e8068a89da04df1",sourceSha256,setOf(abi))
        check(ClientXrayPrimaryLoader.matchesInstalledReceipt(app,pin)){"SUBSCRIPTION_COMPAT_XRAY_RECEIPT"}
        val agents=if(agent.equals("v2rayTun",true))listOf("v2rayTun","v2raytun")else listOf(agent)
        val lease=checkNotNull(EngineUpdateGate.acquireUsage(app)){"SUBSCRIPTION_COMPAT_MODULE_BUSY"}
        try {
        return ClientPrimaryWorker.connectXray(app,android.os.SystemClock.elapsedRealtimeNanos().coerceAtLeast(1),pin).use {worker->
        val results=agents.map { selectedAgent ->
            val fetched=try {SubscriptionUpdates.fetch(app,address,selectedAgent,sendDeviceHeaders=false)}catch(error:Exception){
                throw IllegalStateException("SUBSCRIPTION_COMPAT_FETCH_FAILED agent=$selectedAgent type=${error.javaClass.simpleName}")
            }
            check(fetched.userAgent==selectedAgent&&fetched.sendDeviceHeaders==false)
            check(fetched.servers.isNotEmpty()&&fetched.servers.none {it.name.trim().equals("App not supported",true)})
            check(fetched.metadata.optInt("skippedServers")==0){"SUBSCRIPTION_COMPAT_SKIPPED_ENTRIES agent=$selectedAgent count=${fetched.metadata.optInt("skippedServers")}"}
            val catalogue=ConnectionCatalogue("")
            catalogue.add(JSONArray(fetched.servers.map {it.original}).toString())
            val restored=ConnectionCatalogue(catalogue.serialize()).entries()
            check(restored.map {it.id}.toSet()==fetched.servers.map {it.id}.toSet())
            val nativeProfiles=restored.filter {XrayFullProfile.contains(it.configuration)}
            check(nativeProfiles.isNotEmpty()){"SUBSCRIPTION_COMPAT_NATIVE_SOURCE_EXPECTED"}
            var nativeChecks=0
            nativeProfiles.forEachIndexed {index,entry->
                try {
                    val config=XrayFullProfile.mode(requireNotNull(entry.configuration),"mcrf")
                    val original=fetched.servers.single {it.id==entry.id}
                    check(XrayFullProfile.canonical(original.configuration)==XrayFullProfile.canonical(entry.configuration))
                    val prepared=checkNotNull(ClientXrayPrimaryRuntime.prepareSnapshot(config,
                        RouteRules.defaults().put("rules",JSONArray()),true,false,ClientTunSettings(mixedEnabled=false),
                        ClientBehaviorSettings(),OptionalCoreSettings(),CoreTuningSettings())).forValidation()
                    val vpn=org.mcrf.engine.spi.v1.Engine.Mode.VPN
                    check(worker.validate(prepared.profileJson,prepared.settingsJson,vpn).supported)
                    prepared.verifyTunPlan(JSONObject(worker.tunPlan(prepared.profileJson,prepared.settingsJson,vpn)))
                    nativeChecks++
                }catch(error:Exception){
                    throw IllegalStateException("SUBSCRIPTION_COMPAT_NATIVE_REJECT index=$index type=${error.javaClass.simpleName}")
                }
            }
            "agent=$selectedAgent profiles=${restored.size} skipped=${fetched.metadata.optInt("skippedServers")} nativeProfiles=${nativeProfiles.size} nativeChecks=$nativeChecks catalogueRoundTrip=true deviceHeaders=false"
        }
        "SUBSCRIPTION_COMPAT_IMPORT_PASS "+results.joinToString("; ")
        }
        }finally{lease.close()}
    }
}
