package org.mcrf.client

import android.content.Context
import org.json.JSONObject

/** Read-only settings evidence. Never calls migrating load/auth/generation helpers. */
internal object SettingsLogSnapshot {
    fun dnsEndpoint(raw:String):String {
        if(raw.length>4096)return "[адрес сокращён]"
        if(raw in setOf("local","system","dhcp://auto","rcode://success","rcode://name_error"))return raw
        return try {
            val uri=java.net.URI(if(raw.contains("://"))raw else "dns://$raw")
            val host=uri.host?:return "[адрес не распознан]"
            // Paths, queries, fragments and userinfo can contain private resolver credentials.
            (if(raw.contains("://"))"${uri.scheme}://" else "")+host+(if(uri.port>=0)":${uri.port}" else "")
        } catch(_:Exception) {"[адрес не распознан]"}
    }
    private fun flags(value:JSONObject?,defaults:JSONObject):JSONObject=JSONObject().apply {
        for(key in defaults.keys()) {
            val fallback=defaults.opt(key)
            if(fallback is Boolean||fallback is Number) {
                val actual=if(value?.has(key)==true)value.opt(key) else fallback
                put(key,if(actual is Boolean&&fallback is Boolean||actual is Number&&fallback is Number)actual else "[неверный тип]")
            }
        }
    }
    fun project(root:JSONObject,routing:JSONObject,prefs:Map<String,*>):List<String> {
        val tunDefaults=ClientTunSettings(mixedPort=(prefs["port"] as? Int)?:10808).json()
        val tun=root.optJSONObject(ClientTunSettings.KEY)
        val proxy=root.optJSONObject("localProxy")
        val state=JSONObject().apply {
            for((key,fallback) in mapOf("tun" to true,"applyRoutes" to true,"automatic" to false,
                VpnOwnerIsolation.KEY to VpnOwnerIsolation.DEFAULT_ENABLED,CsqttDirectTunSettings.KEY to false,
                BsDetectionMonitor.KEY to false,AutoSelectionDeviation.FAILURE_ONLY to false))
                put(key,prefs[key] as? Boolean?:fallback)
            val core=prefs[ClientPrimarySelection.KEY] as? String
            put("primaryCore",core?.takeIf {it in setOf("singbox","steer","xray-primary","wg-awg","bs")}?:"[не выбран/иной]")
        }
        fun dnsChoice(dns:JSONObject)=JSONObject().apply {
            put("provider",dns.optString("provider").takeIf {it in DnsConfig.PROVIDERS}?:"[неизвестен]")
            put("protocol",dns.optString("protocol").takeIf {it in setOf("UDP","DoT","DoH","DoH3","DoQ","Системный")}?:"[неизвестен]")
            if(dns.optString("provider")=="Свой")put("endpoint",dnsEndpoint(dns.optString("custom")))
        }
        val selectedDns=dnsChoice(routing.optJSONObject("globalDns")?:DnsConfig.defaults())
        val advanced=routing.optJSONObject("advancedDns")?:AdvancedDnsConfig.defaults()
        val advancedFlags=flags(advanced,AdvancedDnsConfig.defaults()).apply {
            put("final",advanced.optString("final").takeIf {it in setOf("remote","direct")}?:"[неизвестен]")
            put("strategy",advanced.optString("strategy").takeIf {it in setOf("","prefer_ipv4","prefer_ipv6","ipv4_only","ipv6_only")}?:"[неизвестна]")
            put("customConfigured",advanced.optString("custom").isNotBlank())
            put("hostsAnswersConfigured",advanced.optString("answers").isNotBlank())
        }
        val auth=proxy?.opt("enabled")
        val extra=JSONObject().apply {
            put("proxyAuthentication",if(auth is Boolean)auth else "[ещё не сохранена]")
            val custom=tun?.optString("customInbounds").orEmpty()
            put("customInboundsConfigured",custom.isNotBlank())
            put("customInboundsCount",if(custom.isBlank())0 else runCatching {org.json.JSONArray(custom).length()}.getOrDefault(-1))
        }
        val lines=mutableListOf(
            "Режим и переключатели: $state",
            "VPN и прокси (вкл=true, выкл=false): ${flags(tun,tunDefaults)}",
            "Локальный прокси: $extra",
            "Подключение и работа в фоне: ${flags(root.optJSONObject(ClientBehaviorSettings.KEY),ClientBehaviorSettings().json())}",
            "Основное ядро: ${flags(root.optJSONObject(CoreTuningSettings.KEY),CoreTuningSettings().json())}",
            "Выбранный DNS в настройках MCRF: $selectedDns. DNS профиля/подписки и правил может отличаться; фактические серверы указаны в runtime-снимке.",
            "DNS прямых маршрутов: ${dnsChoice(advanced.optJSONObject("direct")?:AdvancedDnsConfig.defaults().getJSONObject("direct"))}; локальный DNS: ${dnsChoice(advanced.optJSONObject("local")?:AdvancedDnsConfig.defaults().getJSONObject("local"))}.",
            "Дополнительные переключатели DNS: $advancedFlags")
        return lines.map {ClientEvents.redact(it)}
    }
    fun read(context:Context):List<String> = try {
        val app=context.applicationContext
        synchronized(ProfileStore.storageLock) {
            fun document(name:String)=ProfileStore(app,name).read().let {if(it.isBlank())JSONObject() else JSONObject(it)}
            project(document("preferences.enc"),document("routing.enc"),app.getSharedPreferences("MainActivity",Context.MODE_PRIVATE).all)
        }
    } catch(_:Exception) {listOf("Снимок настроек не прочитан; значения переключателей и DNS неизвестны. Данные не изменены.")}
}
