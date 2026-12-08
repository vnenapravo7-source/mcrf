package org.mcrf.client

import android.app.Instrumentation
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.function.BooleanSupplier

/** Private URL stays in fixture cache/memory. Native checks do not start provider traffic. */
internal object FullXraySubscriptionDeviceChecks {
    fun run(instrumentation:Instrumentation,name:String,apkSha256:String,sourceSha256:String,abi:String):String {
        val context=instrumentation.targetContext
        check(BuildConfig.DEBUG&&context.packageName=="org.mcrf.client.onboardingfixture")
        require(name.matches(Regex("mcrf-full-xray-input-[0-9a-f-]{36}\\.json")))
        val input=File(context.cacheDir,name)
        require(input.canonicalFile.parentFile==context.cacheDir.canonicalFile&&!java.nio.file.Files.isSymbolicLink(input.toPath()))
        require(input.length() in 1..16384)
        val address=try {JSONObject(input.readText()).getString("url")}finally{check(input.delete())}
        require(SubscriptionClient.address(address).scheme=="https")
        val pin=ClientXrayPrimaryIdentity.Pin(apkSha256,9,"e662c22ab1096883c4df200a0e8068a89da04df1",sourceSha256,setOf(abi))
        check(ClientXrayPrimaryLoader.matchesInstalledReceipt(context,pin)){"FULL_XRAY_CANDIDATE_RECEIPT"}
        val fetched=try {SubscriptionUpdates.fetch(context,address,"Happ")}catch(_:Exception){error("FULL_XRAY_FETCH_FAILED")}
        val entries=fetched.servers
        check(entries.isNotEmpty()&&entries.all {XrayFullProfile.contains(it.configuration)}){"FULL_XRAY_SOURCE_EXPECTED"}
        val original=JSONArray(entries.map {it.original}).toString()
        val catalogue=ConnectionCatalogue("")
        catalogue.add(original)
        val compact=catalogue.serialize()
        val restored=ConnectionCatalogue(compact).entries()
        check(restored.map {it.id}.toSet()==entries.map {it.id}.toSet()){"FULL_XRAY_CATALOGUE_IDENTITIES"}
        val expected=entries.associate {it.id to XrayFullProfile.canonical(JSONObject(it.original))}
        check(restored.all {XrayFullProfile.canonical(JSONObject(it.original))==expected[it.id]}){"FULL_XRAY_CATALOGUE_GRAPH"}
        val lease=checkNotNull(EngineUpdateGate.acquireUsage(context)){"FULL_XRAY_MODULE_BUSY"}
        var checked=0
        try {
            ClientPrimaryWorker.connectXray(context,android.os.SystemClock.elapsedRealtimeNanos().coerceAtLeast(1),pin).use {worker->
            for((index,entry) in entries.withIndex())for(mode in listOf("server","mcrf")){
                try {
                    val config=XrayFullProfile.mode(requireNotNull(entry.configuration),mode)
                    val prepared=checkNotNull(ClientXrayPrimaryRuntime.prepareSnapshot(config,
                        RouteRules.defaults().put("rules",JSONArray()),true,false,ClientTunSettings(mixedEnabled=false),
                        ClientBehaviorSettings(),OptionalCoreSettings(),CoreTuningSettings())).forValidation()
                    val vpn=org.mcrf.engine.spi.v1.Engine.Mode.VPN
                    check(worker.validate(prepared.profileJson,prepared.settingsJson,vpn).supported)
                    prepared.verifyTunPlan(JSONObject(worker.tunPlan(prepared.profileJson,prepared.settingsJson,vpn)))
                    checked++
                }catch(error:Exception){
                    // Raw native errors can contain provider credentials. Keep only the index/type.
                    throw IllegalStateException("FULL_XRAY_NATIVE_REJECT index=$index mode=$mode type=${error.javaClass.simpleName}")
                }
            }
            }
        }finally{lease.close()}
        return "FULL_XRAY_SCHEMA_PASS profiles=${entries.size} nativeChecks=$checked sharedSets=${XrayFullProfile.ruleSetCount(entries)} catalogueBytes=${compact.toByteArray().size} identityAndGraphRoundTrip=true"
    }
}
