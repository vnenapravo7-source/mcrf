package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Collections
import java.util.Locale

/** Display models for received rules and saved imports. */
internal object SubscriptionRoutingPresentation {
    data class Row(val title:String,val condition:String,val target:String,val enabled:Boolean,val matches:Int=1,val ruleId:String?=null,
                   val reference:String?=null,val sharedConditions:Int=1)
    data class EditSource(val subscriptionId: String? = null, val copyId: String? = null, val groupId: String? = null)
    data class NamedList(val id:String,val title:String,val content:String)
    data class Source(val id:String,val title:String,val profileName:String,val status:String,val rows:List<Row>,
                      val defaultTarget:String,val dnsSummary:String,val updatedAt:Long,val lists:List<NamedList> = emptyList(),val originLabel:String="Подписка",val detailsSummary:String="",val editSource:EditSource?=null,val pending:Boolean=false) {
        val matchCount=rows.sumOf(Row::matches)
    }

    fun targetLabel(target:String)=when(target){"direct"->"Напрямую";"proxy"->"Через VPN";"block"->"Блок";"","unspecified"->"Направление не указано";else->"Выход: "+safe(target)}

    fun sources(subscriptions:List<JSONObject>,entries:List<ServerImport.Server> = emptyList(),
                snapshots:List<JSONObject> = emptyList(), routes:JSONObject? = null):List<Source> =
        immutable(subscriptionSources(subscriptions)+copiedSources(subscriptions)+importedSources(routes)+entries.distinctBy {it.id}.mapNotNull {entry->
            try {connectionSource(entry)}catch(_:Exception){Source("connection:"+entry.id,safe(entry.name),entry.label(),"Не удалось прочитать полученные правила",emptyList(),"","",0,originLabel="Подключение")}
        }+snapshots.distinctBy {it.optString("id")}.mapNotNull {snapshot->runCatching {snapshotSource(snapshot)}.getOrNull()})

    private fun subscriptionSources(subscriptions:List<JSONObject>):List<Source> = immutable(subscriptions.distinctBy {it.optString("id").ifBlank {it.toString()}}.mapIndexedNotNull {index,sub->
        val metadata=sub.optJSONObject("metadata")?:return@mapIndexedNotNull null
        val profile=SubscriptionRulePolicy.effective(sub)
        if(profile==null&&!metadata.optBoolean("routingExpected")&&!metadata.optBoolean("routingDisabled")&&!metadata.optBoolean("routingUsingSaved"))return@mapIndexedNotNull null
        val id=sub.optString("id").takeIf {it.matches(Regex("[a-zA-Z0-9_-]{1,128}"))}?:"source-$index"
        val title=runCatching {safe(SubscriptionGrouping.title(sub))}.getOrDefault("Подписка").ifBlank {"Подписка"}
        val name=profile?.optString("name")?.let(::safe).orEmpty()
        val unavailable=SubscriptionRouting.unavailable(metadata)
        val status=when {
            metadata.optBoolean("routingDisabled")->"Отключены провайдером"
            unavailable!=null->unavailable.message
            profile==null&&metadata.optBoolean("routingExpected")->"Не получены: сервер передал только флаг включения"
            profile==null->"Нет сохранённых правил"
            SubscriptionRulePolicy.pending(sub)->"Доступно обновление правил"
            SubscriptionRulePolicy.locallyEdited(sub)->"Изменены в MCRF"
            metadata.optBoolean("routingUsingSaved")->"Сохранённая версия"
            else->"Получены"
        }
        val updated=profile?.optLong("updatedAt",0)?.takeIf {it>0}?:sub.optLong("updatedAt",0).coerceAtLeast(0)
        if(profile==null)return@mapIndexedNotNull Source(id,title,name,status,emptyList(),"","",updated)
        try {
            val settings=JSONObject(profile.getJSONObject("settings").toString())
            require(settings.keys().asSequence().all {it in setOf("rules","defaultTarget","geoData","remoteRouting","globalDns","advancedDns")})
            val state=RouteRules.defaults().apply {settings.keys().forEach {put(it,settings.get(it))}}
            RoutingStore.validate(state)
            Source(id,title,name,status,immutable(rows(state)),state.getString("defaultTarget"),dnsSummary(state),updated,namedLists(GeoDataConfig.value(state)),
                editSource=EditSource(subscriptionId=sub.getString("id")),pending=SubscriptionRulePolicy.pending(sub))
        }catch(_:IllegalArgumentException){
            Source(id,title,name,"Не удалось прочитать полученные правила",emptyList(),"","",updated)
        }catch(_:IllegalStateException){
            Source(id,title,name,"Не удалось прочитать полученные правила",emptyList(),"","",updated)
        }catch(_:org.json.JSONException){
            Source(id,title,name,"Не удалось прочитать полученные правила",emptyList(),"","",updated)
        }
    })

    private fun copiedSources(subscriptions:List<JSONObject>):List<Source> = subscriptions.flatMap { sub ->
        SubscriptionRulePolicy.copies(sub).map { copy ->
            val id = copy.getString("id")
            val state = SubscriptionRulePolicy.state(copy.getJSONObject("settings"))
            val title = safe(copy.getString("name"))
            Source("copy:$id", title, title, "Сохранённая копия", immutable(rows(state)),
                state.getString("defaultTarget"), dnsSummary(state), copy.optLong("updatedAt"),
                namedLists(GeoDataConfig.value(state)), "Подписка", editSource = EditSource(sub.getString("id"), id))
        }
    }

    private fun importedSources(routes:JSONObject?):List<Source> {
        if (routes == null) return emptyList()
        return RoutingGroups.importedGroups(routes).map { (id, title, settings, karing) ->
            val state = SubscriptionRulePolicy.state(settings)
            val status = if (RoutingGroups.active(routes) == id) "Активная группа" else "Импортированы из резервной копии"
            val origin = if(karing) "Karing" else if(GeoDataConfig.value(state).has("providerRules")) "Happ / Incy" else "Импорт"
            Source("group:$id",safe(title),safe(title),status,immutable(rows(state)),state.getString("defaultTarget"),
                dnsSummary(state),0,namedLists(GeoDataConfig.value(state)),origin,editSource=EditSource(groupId=id))
        }
    }

    private fun connectionSource(entry:ServerImport.Server):Source? {
        val config=entry.configuration?:return null
        val route=config.optJSONObject("route")?:return null
        if((route.optJSONArray("rules")?.length()?:0)==0&&!CsqttRoutingPrecedence.hasSourceRules(config))return null
        val outbounds=config.optJSONArray("outbounds")?:JSONArray()
        fun target(tag:String):String=(0 until outbounds.length()).map {outbounds.getJSONObject(it)}.firstOrNull {it.optString("tag")==tag}
            ?.optString("type")?.takeIf {it in setOf("direct","block")}?:tag
        val sets=route.optJSONArray("rule_set")?:JSONArray()
        val declarations=(0 until sets.length()).map {sets.getJSONObject(it)}.associateBy {it.optString("tag")}
        val lists=declarations.values.filter {it.has("rules")}.map {row->NamedList(row.optString("tag"),"Встроенный набор · "+safe(row.optString("tag")),safe(row.getJSONArray("rules").toString(2)))}
        fun reference(tag:String):String=declarations[tag]?.let {row->
            if(row.has("rules"))"Встроенный набор: $tag · ${row.getJSONArray("rules").length()} условий"
            else "Набор: "+safe(tag)+row.optString("url").takeIf {it.isNotBlank()}?.let {" · "+host(it)}.orEmpty()
        }?:"Набор: "+safe(tag)
        val input=route.optJSONArray("rules")?:JSONArray()
        val output=(0 until input.length()).map {i->
            val rule=JSONObject(input.getJSONObject(i).toString());val action=rule.optString("action","route")
            val selected=if(action=="reject")"block" else if(action=="route")target(rule.optString("outbound"))else "unspecified"
            val title=safe(rule.optString("name")).ifBlank {"Правило ${i+1}"}
            rule.remove("name");rule.remove("outbound");rule.remove("action")
            Row(title,condition(rule,::reference).ifBlank {"Весь трафик"}+if(action!="route")"\nДействие: "+safe(action)else "",selected,true)
        }
        val dns=config.optJSONObject("dns")?.let {document->
            val clean=JSONObject();listOf("servers","rules","final","strategy","independent_cache","reverse_mapping","fakeip").forEach {key->document.opt(key)?.let {clean.put(key,it)}}
            safe(redact(clean).toString(2))
        }.orEmpty()
        return Source("connection:"+entry.id,safe(entry.name).ifBlank {"Подключение"},entry.label(),"Получены в конфигурации",immutable(output),target(route.optString("final")),dns,0,immutable(lists),"Подключение")
    }

    private fun snapshotSource(snapshot:JSONObject):Source? {
        val policy=snapshot.optJSONObject("policy")?:return null
        if(policy.length()==0)return null
        fun white(flag:String,mode:String,fallback:Boolean)=if(policy.has(flag))policy.getBoolean(flag)else when(policy.optString(mode)){"whitelist"->true;"blacklist"->false;else->fallback}
        val appsWhite=white("is_whitelist","mode",false)
        val domainsWhite=white("domains_is_whitelist","domains_mode",appsWhite)
        val ipsWhite=white("ip_is_whitelist","ip_mode",false)
        val rows=mutableListOf<Row>()
        fun add(key:String,title:String,target:String,invert:Boolean=false){policy.optJSONArray(key)?.takeIf {it.length()>0}?.let {items->
            val entries=values(items).joinToString("\n",transform=::safe)
            rows.add(Row(title,(if(invert)"Кроме перечисленных:\n"else "")+entries,target,true))
        }}
        add("packages","Область приложений","direct",appsWhite)
        val emptyWhite=appsWhite&&(policy.optJSONArray("packages")?.length()?:0)==0
        if(emptyWhite)rows.add(Row("Пустой список разрешённых приложений","Весь трафик направляется напрямую","direct",true))
        if(!domainsWhite)add("domains","Домены напрямую","direct")
        if(!ipsWhite)add("ips","IP напрямую","direct")
        if(domainsWhite)add("domains","Домены через VPN","proxy")
        if(ipsWhite)add("ips","IP через VPN","proxy")
        val options=JSONObject(policy.toString()).apply {remove("packages");remove("domains");remove("ips")}
        val details=buildList {
            if(policy.optBoolean("template_domains"))add("Сервер включил встроенный шаблон клиента; его содержимое не передано в этом сообщении.")
            if(options.length()>0)add("Режимы серверных списков:\n"+safe(options.toString(2)))
        }.joinToString("\n")
        val final=if(emptyWhite||domainsWhite&&(policy.optBoolean("template_domains")||(policy.optJSONArray("domains")?.length()?:0)>0)||ipsWhite&&(policy.optJSONArray("ips")?.length()?:0)>0)"direct"else "proxy"
        return Source("server:"+snapshot.getString("id"),safe(snapshot.optString("title")),"CSQTT / БС",if(snapshot.optBoolean("stale"))"Устаревшие полученные данные сервера"else "Сохранённые полученные данные сервера",immutable(rows),final,"",snapshot.optLong("updatedAt"),originLabel="Сервер",detailsSummary=details)
    }

    private fun redact(value:JSONObject):JSONObject=JSONObject().also {out->value.keys().forEach {key->
        if(!key.lowercase().contains("password")&&!key.lowercase().contains("authorization")&&key.lowercase() !in setOf("username","private_key","token","headers")){
            val raw=value.get(key)
            out.put(key,when(raw){is JSONObject->redact(raw);is JSONArray->JSONArray((0 until raw.length()).map {i->val item=raw.get(i);if(item is JSONObject)redact(item)else item});else->raw})
        }
    }}

    private fun <T> immutable(values:List<T>):List<T> = Collections.unmodifiableList(ArrayList(values))

    private fun rows(state:JSONObject):List<Row> {
        val result=mutableListOf<Row>();val geo=GeoDataConfig.value(state);val selectors=geo.getJSONArray("selectors")
        val providers=ImportedRuleProviders.rows(geo).associateBy {it.getString("tag")}
        val references=mutableMapOf<String,String>()
        fun label(tag:String)=references.getOrPut(tag){reference(tag,geo,providers)}
        var legacyAdded=false
        fun legacy(){
            if(legacyAdded)return
            legacyAdded=true
            repeat(selectors.length()){i->val item=selectors.getJSONObject(i)
                if(!item.optBoolean("bound")&&!item.optBoolean("managedRule"))result.add(Row("Геокатегория",geoLabel(geo,i),item.getString("target"),true))
            }
        }
        val ordered=GeoDataConfig.orderedRules(state)
        repeat(ordered.length()){i->val rule=ordered.getJSONObject(i)
            if(RouteRules.countryPreset(rule))legacy()
            val id=rule.optString("id").ifEmpty {null}
            val rawTitle=rule.optString("name")
            val defaultProviderTitle=providerTitles[rawTitle]?.takeIf {id?.startsWith("provider-")==true}
            val title=defaultProviderTitle?:safe(rawTitle).ifBlank {"Правило ${i+1}"}
            val target=rule.optString("target","proxy")
            val enabled=rule.optBoolean("enabled",true)
            val match=rule.optJSONObject("nativeMatch")
            val providerBatch=rule.optString("id").startsWith("provider-")&&match!=null&&match.length()==1&&
                rule.optString("text").isBlank()&&!rule.optBoolean("invert")&&!rule.has("dns")&&PresetRules.ids(rule).isEmpty()
            val categories=if(providerBatch) match?.optJSONArray("rule_set") else null
            if(categories!=null) {
                repeat(categories.length()){category->
                    val tag=categories.getString(category)
                    val categoryTitle=if(defaultProviderTitle==null)null else geoIndex(tag,geo)?.let {index->
                        geoTitle(selectors.getJSONObject(index))
                    }
                    result.add(Row(categoryTitle?:title,label(tag),target,enabled,ruleId=id,reference=tag,sharedConditions=categories.length()))
                }
                return@repeat
            }
            val parts=mutableListOf<String>()
            rule.optString("text").takeIf {it.isNotBlank()}?.let {text->
                val mode=when(rule.optString("mode","any")){"apps"->"Приложения";"addresses"->"Домены / IP";"in-apps"->"Адреса в выбранных приложениях";"except-apps"->"Адреса вне выбранных приложений";else->"Адреса или приложения"}
                parts.add("$mode\n${safe(text)}")
            }
            match?.let {parts.add(condition(it,::label))}
            PresetRules.ids(rule).takeIf {it.isNotEmpty()}?.let {parts.add("Готовые списки\n"+it.joinToString("\n"))}
            var expression=parts.joinToString("\n\n")
            if(expression.isBlank())expression="Весь трафик"
            if(rule.optBoolean("invert"))expression="НЕ (\n$expression\n)"
            rule.optJSONObject("dns")?.let {expression+="\n\nDNS правила\n"+dns(it)}
            val matches=if(providerBatch&&match!=null) RemoteRoutingImports.recordCount(match).coerceAtLeast(1) else 1
            val records = match?.let(RemoteRoutingImports::recordCount)?.coerceAtLeast(1)
                ?: RouteRules.parse(rule.optString("text")).values.sumOf { it.size }.coerceAtLeast(matches)
            val name=if(defaultProviderTitle!=null&&records==1&&match!=null)singleAddressTitle(match) else null
            result.add(Row(name?:title,expression,target,enabled,records,id))
        }
        legacy()
        return result
    }

    private fun condition(match:JSONObject,reference:(String)->String):String {
        val value=if(match.optString("type")=="logical") {
            val children=match.getJSONArray("rules")
            val operator=if(match.getString("mode")=="and")"И" else "ИЛИ"
            "$operator (\n"+(0 until children.length()).joinToString("\n\n"){condition(children.getJSONObject(it),reference)}+"\n)"
        }else match.keys().asSequence().filter {it !in setOf("type","invert")}.map {key->
            if(key=="rule_set")values(match.get(key)).joinToString("\n",transform=reference)
            else (labels[key]?:key)+"\n"+values(match.get(key)).joinToString("\n",transform=::safe)
        }.joinToString("\n\n")
        return if(match.optBoolean("invert"))"НЕ (\n$value\n)" else value
    }

    private fun values(value:Any):List<String> = if(value is JSONArray)(0 until value.length()).map {value.get(it).toString()}else listOf(value.toString())
    private fun singleAddressTitle(match:JSONObject):String? = listOf("domain","domain_suffix","ip_cidr").firstOrNull(match::has)
        ?.let {values(match.get(it)).singleOrNull()?.let(::safe)?.takeIf(String::isNotBlank)}

    private fun geoIndex(tag:String,geo:JSONObject):Int? = Regex("mcrf-geo-([0-9]+)").matchEntire(tag)?.groupValues?.get(1)
        ?.toIntOrNull()?.takeIf {it<geo.getJSONArray("selectors").length()}

    private fun reference(tag:String,geo:JSONObject,providers:Map<String,JSONObject>):String {
        geoIndex(tag,geo)?.let {return geoLabel(geo,it)}
        providers[tag]?.let {provider->
            val kind=providerKind(provider)
            return if(provider.has("payload"))"Встроенный список ($kind): ${provider.getJSONArray("payload").length()} записей · $tag"
            else "Внешний список ($kind): "+host(provider.getString("url"))+" · $tag"
        }
        return "Набор правил: "+safe(tag)
    }
    private fun geoLabel(geo:JSONObject,index:Int):String {
        val row=geo.getJSONArray("selectors").getJSONObject(index)
        val label=NativeRouteConditionDraft.geoCategory(row)
        val origin=row.optJSONObject("sourceSettings")
        val source=origin?.optString("source",geo.getString("source"))?:geo.getString("source")
        val field=row.getString("kind")+"Url"
        val address=origin?.optString(field,geo.getString(field))?:geo.getString(field)
        return if(source=="custom")label+" · база "+host(address)else label
    }

    private fun geoTitle(row:JSONObject):String {
        val kind=row.getString("kind")
        val code=row.getString("code")
        val base=code.substringBefore('@').lowercase(Locale.ROOT)
        val name=geoTitles["$kind:$base"]?:GeoDataPresets.items.firstOrNull {it.kind==kind&&it.code==base}?.name
            ?:return safe(code)
        val attributes=code.substring(base.length)
        return if(attributes.isEmpty())name else "$name · $attributes"
    }

    private val providerTitles=mapOf(
        "BlockSites" to "Блокировка доменов", "BlockIp" to "Блокировка IP",
        "ProxySites" to "Домены через VPN", "ProxyIp" to "IP через VPN",
        "DirectSites" to "Домены напрямую", "DirectIp" to "IP напрямую"
    )
    private val geoTitles=mapOf(
        "geosite:riot" to "Riot Games", "geosite:escapefromtarkov" to "Escape from Tarkov", "geosite:faceit" to "FACEIT",
        "geosite:pinterest" to "Pinterest", "geosite:google-play" to "Google Play", "geosite:twitch-ads" to "Реклама Twitch",
        "geosite:win-spy" to "Телеметрия Windows", "geosite:torrent" to "Торренты", "geosite:category-ads" to "Реклама",
        "geosite:category-ru" to "Россия · домены", "geosite:private" to "Локальные домены", "geoip:private" to "Частные IP-сети"
    )

    /** Inline contents are copied once, not expanded again in every referencing rule. */
    private fun namedLists(geo:JSONObject):List<NamedList> = immutable(ImportedRuleProviders.rows(geo).filter {it.has("payload")}.map {provider->
        val id=provider.getString("tag")
        NamedList(id,"Встроенный список (${providerKind(provider)}) · $id",values(provider.getJSONArray("payload")).joinToString("\n",transform=::safe))
    })
    private fun providerKind(provider:JSONObject)=when(provider.getString("behavior")){"domain"->"домены";"ipcidr"->"IP";else->"условия"}

    private fun dnsSummary(state:JSONObject):String = buildList {
        add("DNS: "+dns(state.getJSONObject("globalDns")))
        state.optJSONObject("advancedDns")?.takeIf {it.optBoolean("enabled")}?.let {advanced->
            advanced.optJSONObject("direct")?.let {add("Напрямую: "+dns(it))}
            if(advanced.optBoolean("fakeIp"))add("FakeDNS")
            advanced.optString("answers").lineSequence().count {it.isNotBlank()}.takeIf {it>0}?.let {add("Записи hosts: $it")}
        }
    }.joinToString("\n")
    private fun dns(value:JSONObject):String {
        val provider=value.optString("provider").let(::safe)
        val protocol=value.optString("protocol").let(::safe)
        val endpoint=value.optString("custom").takeIf {it.isNotBlank()}?.let(::safe)
        return listOfNotNull(provider.takeIf {it.isNotBlank()},protocol.takeIf {it.isNotBlank()},endpoint).joinToString(" · ")
    }
    private fun host(value:String)=runCatching {URI(value).host}.getOrNull()?.takeIf {it.isNotBlank()}?:"источник"
    private val links=Regex("(?i)\\b[a-z][a-z0-9+.-]*://[^\\s,;(){}]+")
    private fun safe(value:String)=links.replace(value){host(it.value)}.filter {it=='\n'||it=='\t'||!it.isISOControl()}
    private val labels=mapOf(
        "domain" to "Домен","domain_suffix" to "Домен и поддомены","domain_keyword" to "Ключевое слово домена","domain_regex" to "Шаблон домена",
        "ip_cidr" to "IP / подсеть","source_ip_cidr" to "Исходный IP / подсеть","ip_is_private" to "Частный IP","source_ip_is_private" to "Частный исходный IP",
        "ip_version" to "Версия IP","network" to "Транспорт","protocol" to "Протокол","inbound" to "Вход","port" to "Порт","port_range" to "Диапазон портов",
        "source_port" to "Исходный порт","source_port_range" to "Диапазон исходных портов","package_name" to "Приложение","package_name_regex" to "Шаблон приложения",
        "process_name" to "Процесс","process_path" to "Путь процесса","process_path_regex" to "Шаблон пути процесса","network_type" to "Тип сети",
        "network_is_expensive" to "Тарифицируемая сеть","network_is_constrained" to "Ограниченная сеть","wifi_ssid" to "Сеть Wi-Fi","wifi_bssid" to "Точка Wi-Fi")
}
