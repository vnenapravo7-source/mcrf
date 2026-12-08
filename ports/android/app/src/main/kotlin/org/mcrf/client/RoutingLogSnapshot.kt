package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject

/** An allowlisted projection of the exact runtime input, never the full profile.
 * Remote rule-set URLs, local paths, TLS options and authentication are excluded. */
internal object RoutingLogSnapshot {
    private const val MAX_CHARS = 96_000
    private const val MAX_ITEMS = 4096
    fun latest(rows:List<LogEntries.Entry>,source:String="Правила маршрутизации"):List<LogEntries.Entry> {
        val snapshots=rows.filter {it.source==source}
        val first=snapshots.firstOrNull()?:return emptyList()
        val stamp=first.details.substringAfter("Сессия ","").substringBefore(" · ")
        if(!stamp.matches(Regex("[0-9]+/[0-9]+/[0-9]+")))return emptyList()
        return snapshots.filter {it.details.substringAfter("Сессия ","").startsWith("$stamp · ")}.asReversed()
    }
    private val keys = setOf(
        "type","mode","rules","invert","action","outbound","server","strategy","network","protocol",
        "domain","domain_suffix","domain_keyword","domain_regex","ip_cidr","source_ip_cidr",
        "ip_is_private","source_ip_is_private","port","port_range","source_port","source_port_range",
        "package_name","process_name","process_path","process_path_regex","user_id","user",
        "rule_set","rule_set_ip_cidr_match_source","rule_set_ip_cidr_accept_empty","ip_accept_any",
        "query_type","clash_mode","network_type","network_is_expensive","network_is_constrained",
        "wifi_ssid","wifi_bssid","interface_address","network_interface_address","default_interface_address",
        "client","inbound","sniffer","timeout","method","no_drop","udp_disable_domain_unmapping",
        "udp_connect","udp_timeout","override_address","override_port","domain_resolver",
        "disable_cache","rewrite_ttl","client_subnet","rcode","rdr","tag","format",
        "enabled","target","cidrs","domains","ips","apps","text","match","nativeMatch","presetIds",
        "presetMode","dnsMode","dnsServer","dns","resolve","reject","geoip","geosite",
        "defaultTarget","globalDns","excludedApps","vpnApps","appMode","version","steerVersion",
        "final","default_domain_resolver","auto_detect_interface","detour","outbounds","default",
        "server_port","independent_cache","disable_expire","reverse_mapping","cache_capacity","enabled",
        "mtu","stack","auto_route","strict_route","address","route_address","route_exclude_address",
        "inet4_address","inet6_address","inet4_route_address","inet6_route_address","inet4_route_exclude_address","inet6_route_exclude_address",
        "listen","listen_port","set_system_proxy","authenticationEnabled",
        "ipVersion","includePackage","excludePackage","include_package","exclude_package","include_uid","exclude_uid")
    private class Budget(var chars:Int=MAX_CHARS,var items:Int=MAX_ITEMS,var shortened:Boolean=false) {
        fun text(value:String):String {
            val clean=ClientEvents.redact(value).replace('\r',' ').replace('\n',' ')
            val count=minOf(clean.length,chars.coerceAtLeast(0),4096)
            chars-=count
            if(count<clean.length)shortened=true
            return clean.take(count)+(if(count<clean.length)"…[сокращено]" else "")
        }
    }
    private fun safe(value:Any?,budget:Budget,depth:Int=0):Any {
        if(depth>12||budget.chars<=0||budget.items--<=0) {budget.shortened=true;return "[сокращено]"}
        return when(value) {
            null,JSONObject.NULL->JSONObject.NULL
            is String->budget.text(value)
            is Boolean,is Number->value
            is JSONArray->JSONArray().apply {
                var index=0
                while(index<value.length()&&budget.chars>0&&budget.items>0) {put(safe(value.opt(index++),budget,depth+1))}
                if(index<value.length()){budget.shortened=true;put("[осталось элементов: ${value.length()-index}]")}
            }
            is JSONObject->JSONObject().apply {
                var omitted=0
                val iterator=value.keys()
                while(iterator.hasNext()) {
                    val key=iterator.next()
                    if(key in keys&&budget.chars>0&&budget.items>0) {
                        val item = value.opt(key)
                        // DNS rules also reference server tags. Only an endpoint-shaped
                        // value is projected as an address; plain tags stay intact.
                        val projected = if (item is String && key in setOf("dnsServer", "server", "address", "dns") &&
                            (item.contains("://") || item.any { it in "/?#@" }))
                            SettingsLogSnapshot.dnsEndpoint(item) else item
                        put(key, safe(projected, budget, depth + 1))
                    } else omitted++
                }
                if(omitted>0)put("_не_включено_полей",omitted)
            }
            else->"[неизвестный тип]"
        }
    }
    fun lines(config:JSONObject,model:String="sing-box"):List<String> {
        val budget=Budget();val result=mutableListOf<String>()
        fun entry(label:String,value:Any?) {
            if(budget.chars<=0||budget.items<=0){budget.shortened=true;return}
            val local=Budget(minOf(budget.chars,8192),minOf(budget.items,512))
            val beforeChars=local.chars;val beforeItems=local.items
            val text=safe(value,local).toString()
            budget.chars-=beforeChars-local.chars;budget.items-=beforeItems-local.items
            budget.shortened=budget.shortened||local.shortened
            val parts=ClientEvents.redact(text).chunked(1000)
            parts.forEachIndexed {index,part->result.add("$label · часть ${index+1}/${parts.size}: $part")}
        }
        val route=config.optJSONObject("route")
        result.add("Снимок применённой маршрутизации · $model. Номера сохраняют порядок правил; это конфигурация, не трассировка пакетов. Секреты и URL источников исключены.")
        if(route!=null) {
            entry("Выход по умолчанию",JSONObject().apply {
                for(key in listOf("final","default_domain_resolver","auto_detect_interface"))if(route.has(key))put(key,route.opt(key))
            })
            for(section in listOf("outbounds","endpoints")) {
                val nodes=config.optJSONArray(section)?:continue
                for(i in 0 until nodes.length()) {
                    if(budget.chars<=0||budget.items<=0){budget.shortened=true;break}
                    val node=nodes.optJSONObject(i)?:continue
                    entry("Выход ${i+1}",JSONObject().apply {
                        for(key in listOf("tag","type","detour","outbounds","default"))if(node.has(key))put(key,node.opt(key))
                    })
                }
            }
            val sets=route.optJSONArray("rule_set")
            if(sets!=null)for(i in 0 until sets.length()) {
                if(budget.chars<=0||budget.items<=0){budget.shortened=true;break}
                entry("Набор правил ${i+1}",sets.opt(i))
            }
        } else entry("Параметры маршрутизации",JSONObject().apply {
            for(key in listOf("defaultTarget","globalDns","excludedApps","vpnApps","appMode","dns"))if(config.has(key))put(key,config.opt(key))
        })
        val rules=route?.optJSONArray("rules")?:config.optJSONArray("rules")
        result.add("Правил в runtime: ${rules?.length()?:0}.")
        config.optJSONObject("dns")?.let {dns->
            entry("DNS по умолчанию",dns.opt("final"))
            entry("Параметры DNS",JSONObject().apply {
                for(key in listOf("strategy","independent_cache","disable_cache","disable_expire","reverse_mapping","cache_capacity"))if(dns.has(key))put(key,dns.opt(key))
            })
            val servers=dns.optJSONArray("servers")
            if(servers!=null)for(i in 0 until servers.length()) {
                if(budget.chars<=0||budget.items<=0){budget.shortened=true;break}
                val node=servers.optJSONObject(i)?:continue
                entry("DNS-сервер ${i+1}/${servers.length()}",JSONObject().apply {
                    for(key in listOf("tag","type","detour","domain_resolver","strategy","server_port"))if(node.has(key))put(key,node.opt(key))
                    for(key in listOf("server","address"))if(node.opt(key) is String)put(key,SettingsLogSnapshot.dnsEndpoint(node.getString(key)))
                })
            }
            val dnsRules=dns.optJSONArray("rules")
            if(dnsRules!=null)for(i in 0 until dnsRules.length()) {
                if(budget.chars<=0||budget.items<=0){budget.shortened=true;break}
                entry("DNS-правило ${i+1}/${dnsRules.length()}",dnsRules.opt(i))
            }
        }
        config.optJSONArray("inbounds")?.let {inbounds->
            for(i in 0 until inbounds.length()) {
                if(budget.chars<=0||budget.items<=0){budget.shortened=true;break}
                val node=inbounds.optJSONObject(i)?:continue
                entry("Вход ${i+1}",JSONObject().apply {
                    for(key in listOf("tag","type","mtu","stack","auto_route","strict_route","address","route_address","route_exclude_address",
                        "inet4_address","inet6_address","include_package","exclude_package","listen","listen_port","set_system_proxy"))
                        if(node.has(key))put(key,node.opt(key))
                    put("authenticationEnabled",(node.optJSONArray("users")?.length()?:0)>0)
                })
            }
        }
        if(rules!=null)for(i in 0 until rules.length()) {
            if(budget.chars<=0||budget.items<=0){budget.shortened=true;break}
            entry("Правило ${i+1}/${rules.length()}",rules.opt(i))
        }
        result.add(if(budget.shortened)"Снимок сокращён по лимиту журнала; пропущенные условия не считаются отсутствующими."
            else "Конец снимка. Значения полей вне безопасной схемы и содержимое внешних rule-set не включены; это не полный файл конфигурации.")
        return result
    }
}
