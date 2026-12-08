package org.mcrf.client

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle

/** Explicit read-only HTTPS diagnostics; no catalogue, settings, VPN or TLS trust changes. */
class HappRoutingDeliveryInstrumentation:Instrumentation() {
    private var args=Bundle()
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);args=arguments?:Bundle();start()}
    override fun onStart() {
        val result=Bundle()
        var passed=true
        if(targetContext.packageName!="org.mcrf.client.onboardingfixture") {finish(Activity.RESULT_CANCELED,result);return}
        args.getString("subscription")?.let {source->
            for(agent in listOf("MCRF-Android","Happ")) {
                try {
                    val received=SubscriptionClient.fetch(source,options=SubscriptionOptions(userAgent=agent))
                    result.putString(agent,"servers=${received.servers.size}; expected=${received.metadata.optBoolean("routingExpected")}; received=${received.metadata.optJSONObject("routing")!=null}")
                    if(args.getString("verify")=="true") {
                        val profile=checkNotNull(received.metadata.optJSONObject("routing"))
                        val provider=RouteRules.defaults()
                        val settings=profile.getJSONObject("settings")
                        settings.keys().forEach {provider.put(it,settings.get(it))}
                        for(mode in ServerRoutingMode.choices.keys)RoutingStore.validate(ServerRoutingComposition.compose(RouteRules.defaults(),provider,mode))
                        val snapshot=ServerRoutingComposition.compose(RouteRules.defaults(),provider,"server")
                        result.putString("$agent-profile","name=${profile.getString("name")}; rules=${snapshot.getJSONArray("rules").length()}; selectors=${GeoDataConfig.neededSelectors(snapshot).size}; fourModes=valid")
                        if(agent=="MCRF-Android"&&args.getString("geodata")=="true")
                            result.putString("geodata","resolved="+GeoDataConfig.resolve(targetContext,snapshot).size)
                    }
                }catch(error:Exception){passed=false;result.putString(agent,"failed="+error.javaClass.simpleName+": "+error.message.orEmpty().replace(Regex("https?://\\S+"),"<url>").take(160))}
            }
        }
        args.getString("routingSource")?.let {source->
            try {
                val profile=SubscriptionRouting.fetch("happ://routing/onadd/"+SubscriptionClient.address(source),SubscriptionClient.Opener {it.toURL().openConnection() as java.net.HttpURLConnection},System.nanoTime()+15_000_000_000L)
                result.putString("resource","parsed="+(profile!=null))
            }catch(error:Exception){result.putString("resource","failed="+error.javaClass.simpleName)}
        }
        finish(if(passed)Activity.RESULT_OK else Activity.RESULT_CANCELED,result)
    }
}
