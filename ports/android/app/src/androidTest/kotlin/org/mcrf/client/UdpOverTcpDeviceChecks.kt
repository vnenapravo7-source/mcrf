package org.mcrf.client

import android.app.Instrumentation
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Schema admission by the actual signed installed sing-box, with no VPN/listener start. */
internal object UdpOverTcpDeviceChecks {
    fun run(instrumentation:Instrumentation):String {
        val context=instrumentation.targetContext
        check(BuildConfig.DEBUG&&context.packageName=="org.mcrf.client.onboardingfixture")
        val info=EngineUpdatePrimary.installation(context,"sing-box")
        val module=ClientPrimaryCoreLoader.resolve(context,ClientPrimaryCorePolicy.Core.SINGBOX,1,
            ClientPrimaryWorkerWire.hashFile(File(info.sourceDir)))
        ClientPrimaryCoreLoader.instantiate(module,context)
        val validate=module.loader.loadClass("io.nekohasekai.libbox.Libbox").getMethod("checkConfig",String::class.java)
        val passed=mutableListOf<String>()
        for(type in listOf("socks","shadowsocks","naive")) {
            val paths=when(type){"socks"->listOf("4","4a","5");"naive"->listOf("tcp","quic");else->listOf("tcp")}
            for(path in paths)for((variant,uot) in linkedMapOf<String,Any>("off" to false,"default" to true,
                "v1" to JSONObject().put("enabled",true).put("version",1),"v2" to JSONObject().put("enabled",true).put("version",2))) {
                val out=JSONObject().put("type",type).put("tag","proxy").put("server","127.0.0.1").put("server_port",443).put("udp_over_tcp",uot)
                when(type){
                    "socks"->out.put("version",path)
                    "shadowsocks"->out.put("method","aes-128-gcm").put("password","fixture-password")
                    "naive"->out.put("username","fixture").put("password","fixture-password").put("quic",path=="quic")
                        .put("tls",JSONObject().put("enabled",true).put("server_name","owned.invalid"))
                }
                val base=JSONObject().put("outbounds",JSONArray().put(out)).put("route",JSONObject().put("final","proxy"))
                val config=CoreTuningConfig.applyTransportOnly(ProfileConfig.build(base.toString(),false,10808),CoreTuningSettings())
                validate.invoke(null,config.toString())
                passed.add("$type/$path/$variant")
            }
        }
        return "UOT_NATIVE_SCHEMA_PASS ${passed.size}: "+passed.joinToString(",")
    }
}
