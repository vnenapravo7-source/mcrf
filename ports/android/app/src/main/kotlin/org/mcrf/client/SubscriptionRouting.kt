package org.mcrf.client

import org.json.JSONObject
import java.net.URI
import java.net.SocketTimeoutException
import java.security.MessageDigest

/** Subscription-owned routing is committed inside the same encrypted catalogue as its servers. */
internal object SubscriptionRouting {
    const val UNAVAILABLE="routingUnavailable"
    fun unavailable(metadata:JSONObject):GeoDataConfig.ProviderLimit? =
        GeoDataConfig.ProviderLimit.entries.firstOrNull {it.name==metadata.optString(UNAVAILABLE)}
    fun missingExpected(metadata:JSONObject)=metadata.optBoolean("routingExpected")&&!metadata.optBoolean("routingDisabled")&&metadata.optJSONObject("routing")==null
    fun status(metadata:JSONObject):String? = when {
        metadata.optBoolean("routingDisabled")->"Правила подписки отключены провайдером"
        metadata.optJSONObject("routing")!=null->"Правила подписки: "+metadata.getJSONObject("routing").optString("name","Получены")+
            if(metadata.optBoolean("routingUsingSaved"))" · сохранённая версия"else""
        unavailable(metadata)!=null->unavailable(metadata)?.message
        metadata.optBoolean("routingExpected")->"Правила подписки не получены: сервер передал только флаг включения"
        else->null
    }
    fun missingExpected(serverId:String,subscriptions:List<JSONObject>):Boolean {
        val metadata=owner(serverId,subscriptions)?.optJSONObject("metadata")?:return false
        return missingExpected(metadata)
    }
    fun sourceIds(source:JSONObject,candidate:JSONObject?,entries:List<ServerImport.Server>):List<String> {
        source.optJSONObject("mcrf_bs")?.optJSONArray("candidates")?.let {a->return (0 until a.length()).map {a.getJSONObject(it).getString("id")}}
        candidate?.optString("id")?.takeIf {it.isNotEmpty()}?.let {return listOf(it)}
        val tags=source.optJSONArray("outbounds")?.let {a->(0 until a.length()).map {a.getJSONObject(it).optString("tag")}.toSet()}.orEmpty()
        return entries.filter {ServerImport.tag(it) in tags}.map {it.id}
    }
    fun projectPool(state:JSONObject,ids:List<String>,subscriptions:List<JSONObject>,entries:List<ServerImport.Server> = emptyList()):JSONObject {
        if(ids.isEmpty())return state
        val choices = ids.map { serverId -> selectedSource(serverId, subscriptions)?.let { (sub, choice) ->
            if (choice == SubscriptionRulePolicy.OWN || choice.startsWith(SubscriptionRulePolicy.COPY))
                sub.getString("id") + ":" + choice else choice
        } }.distinct()
        if (choices.any { it != null }) {
            require(choices.size == 1) { "Автовыбор объединяет подключения с разными группами правил подписок." }
            return project(state, ids.first(), subscriptions, entries.firstOrNull { it.id == ids.first() })
        }
        val candidates=entries.filter {it.id in ids}.associateBy {it.id}
        ids.forEach {id->requireAvailable(id,candidates[id]?.routingRules,subscriptions)}
        if(RoutingGroups.isImported(RoutingGroups.active(state))&&entries.none {it.id in ids&&it.routingRules!=null})return state
        val modes=ids.map {id->entries.firstOrNull {it.id==id}?.routingRules}.distinct()
        require(modes.size<=1){"Автовыбор объединяет подключения с разными источниками правил. Задайте одинаковый режим или выберите сервер вручную."}
        if(modes.singleOrNull()=="mcrf")return ServerRoutingComposition.compose(state,null,"mcrf")
        if(modes.singleOrNull()=="server")ids.forEach {id->
            require(!missingExpected(id,subscriptions)||entries.firstOrNull {it.id==id}?.configuration?.let(CsqttRoutingPrecedence::hasSourceRules)==true){
                "В автовыборе есть подключение без обещанных правил подписки. Обновите подписку или выберите правила MCRF."
            }
        }
        fun ownerKey(id:String):String {
            val owners=subscriptions.filter {sub->sub.getJSONArray("servers").let {a->(0 until a.length()).any {ServerImport.read(a.getString(it)).any {entry->entry.id==id}}}}
            val profiles=owners.filter {it.optJSONObject("metadata")?.optJSONObject("routing")!=null}
            require(profiles.isEmpty()||owners.size==1){"Сервер принадлежит нескольким подпискам с разными маршрутами. Выберите отдельный профиль маршрутизации."}
            return profiles.singleOrNull()?.getString("id").orEmpty()
        }
        require(ids.map(::ownerKey).distinct().size<=1){"Автовыбор объединяет серверы с разными маршрутами подписок. Выберите сервер вручную или общий отдельный профиль маршрутизации."}
        return project(state,ids.first(),subscriptions,entries.firstOrNull {it.id==ids.first()})
    }
    private val link=Regex("(?i)^(?:(?:happ|incy))?://(?:auto)?routing/(?:onadd|add)/.+$|^(?:happ|incy)?://routing/off$")
    data class Extracted(val servers:String,val request:String?)
    private fun request(raw:String?):String? {
        val value=raw?.trim()?.takeIf {it.isNotEmpty()}?:return null
        require(value.toByteArray(Charsets.UTF_8).size<=ServerImport.MAX_BYTES)
        if(link.matches(value))return value
        if(value.startsWith("https://",true))return "happ://routing/onadd/"+SubscriptionClient.address(value)
        val document=if(value.startsWith("{"))value else runCatching {CompatibilityImportFormats.decodeBase64(value)}.getOrNull()
        if(document?.trimStart()?.startsWith("{")==true)return "happ://routing/onadd/"+java.util.Base64.getEncoder().encodeToString(document.toByteArray(Charsets.UTF_8))
        throw IllegalArgumentException("Не удалось распознать профиль маршрутизации подписки.")
    }
    fun extract(body:String,routing:String?,autorouting:String?):Extracted {
        var text=body
        if(!text.contains("://")&&!text.trimStart().startsWith('{')&&!text.trimStart().startsWith('['))
            text=try {CompatibilityImportFormats.decodeBase64(text.trim())}catch(_:Exception){text}
        val candidates=text.lineSequence().map {it.trim().removePrefix("#").trim().removePrefix("routing:").removePrefix("autorouting:").trim()}.filter {link.matches(it)}.toList()
        val request=request(autorouting)?:candidates.firstOrNull {it.contains("://autorouting/")}?:request(routing)?:candidates.firstOrNull()
        val servers=text.lineSequence().filterNot {line->val raw=line.trim().removePrefix("#").trim().removePrefix("routing:").removePrefix("autorouting:").trim();link.matches(raw)}.joinToString("\n")
        return Extracted(servers,request)
    }
    fun fetch(request:String,opener:SubscriptionClient.Opener,deadline:Long):JSONObject? {
        if(request.endsWith("://routing/off"))return null
        var raw=if(request.startsWith("://"))"incy$request" else request
        val automatic=raw.contains("://autorouting/")
        if(automatic)raw=raw.replace("://autorouting/","://routing/")
        var source=""
        val resource=HappRoutingLinks.resource(raw)
        if(resource!=null) {source=SubscriptionClient.address(resource).toString();raw=download(source,opener,deadline).trim().removePrefix("\uFEFF")}
        else require(HappRoutingLinks.isRouting(raw))
        require(!raw.startsWith("<!doctype html",true)&&!raw.startsWith("<html",true)){
            "Источник правил вернул веб-страницу. В 3x-ui нужна готовая ссылка Happ / Incy или JSON профиля, а не адрес конструктора."
        }
        if(!raw.trimStart().startsWith('{')&&!HappRoutingLinks.isRouting(raw)&&!raw.contains("://"))raw=CompatibilityImportFormats.decodeBase64(raw.trim())
        val parsed=ImportedRoutingProfile.parse(raw)
        // A private draft validates the complete DNS/rules before the catalogue can be committed.
        RoutingGroups.add(RouteRules.defaults(),parsed.name,parsed.settings)
        return JSONObject().put("name",parsed.name).put("settings",parsed.settings).put("source",source).put("updatedAt",System.currentTimeMillis())
    }
    private fun download(source:String,opener:SubscriptionClient.Opener,deadline:Long):String {
        var uri=SubscriptionClient.address(source)
        fun remaining():Int {if(Thread.currentThread().isInterrupted)throw InterruptedException();val ms=(deadline-System.nanoTime())/1_000_000;if(ms<=0)throw SocketTimeoutException();return ms.coerceAtMost(30000).toInt()}
        repeat(6) {index->
            val c=opener.open(uri)
            try {
                c.instanceFollowRedirects=false;c.connectTimeout=remaining();c.readTimeout=remaining();c.useCaches=false
                // Device/authorization headers from the subscription are never forwarded to this resource.
                c.setRequestProperty("User-Agent","MCRF-Android");c.setRequestProperty("Accept-Encoding","identity")
                val status=c.responseCode
                if(status in setOf(301,302,303,307,308)){require(index<5);uri=SubscriptionClient.address(uri.resolve(c.getHeaderField("Location")?:error("Нет перенаправления маршрутов.")).toString());return@repeat}
                require(status in 200..299){"Профиль маршрутизации подписки: HTTP $status."}
                require(c.contentLengthLong<=ServerImport.MAX_BYTES)
                val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
                c.inputStream.use {input->while(true){c.readTimeout=remaining();val n=input.read(buffer);if(n<0)break;require(out.size()+n<=ServerImport.MAX_BYTES);out.write(buffer,0,n)}}
                val decoder=Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                return decoder.decode(java.nio.ByteBuffer.wrap(out.toByteArray())).toString()
            }finally{c.disconnect()}
        }
        error("Слишком много перенаправлений маршрутов.")
    }
    fun project(state:JSONObject,serverId:String,subscriptions:List<JSONObject>,entry:ServerImport.Server?=null):JSONObject {
        selectedSource(serverId, subscriptions)?.let { (owner, choice) ->
            return selectedProjection(state, owner, choice, subscriptions)
        }
        requireAvailable(serverId,entry?.routingRules,subscriptions)
        require(entry?.routingRules!="server"||!missingExpected(serverId,subscriptions)||entry.configuration?.let(CsqttRoutingPrecedence::hasSourceRules)==true){
            "Правила подписки не получены: провайдер передал только флаг включения. Обновите подписку после исправления источника правил или выберите правила MCRF."
        }
        val effective=effectiveProfile(state,serverId,subscriptions,entry?.routingRules!=null)
        if(effective==null)return entry?.routingRules?.let {ServerRoutingComposition.compose(state,null,it,entry.configuration?.let(CsqttRoutingPrecedence::hasSourceRules)==true)}?:state
        val (owner,profile)=effective
        val next = profileProjection(state, owner.getString("id"), profile.getJSONObject("settings"))
        return entry?.routingRules?.let {ServerRoutingComposition.compose(state,next,it)}?:next
    }

    private fun profileProjection(state: JSONObject, ownerId: String, settings: JSONObject): JSONObject {
        require(settings.keys().asSequence().all { it in SubscriptionRulePolicy.fields })
        val next=RoutingGroups.runtime(state)
        // A subscription document owns these rules; ordinary family bindings must
        // not silently replace its selected server with a different global pool.
        for(key in listOf(RoutingConnectionBinding.KEY,RoutingConnectionBinding.RUNTIME,RoutingConnectionBinding.DEFAULT))next.remove(key)
        for(key in SubscriptionRulePolicy.fields) next.remove(key)
        val detached = JSONObject(settings.toString())
        detached.keys().forEach {next.put(it,detached.get(it))}
        val namespace=MessageDigest.getInstance("SHA-256").digest(ownerId.toByteArray()).joinToString(""){"%02x".format(it.toInt()and 255)}.take(32)
        next.optJSONObject("geoData")?.put("cacheNamespace","profile-$namespace")
        RoutingStore.validate(next)
        return next
    }

    internal fun selectedSource(serverId: String, subscriptions: List<JSONObject>): Pair<JSONObject, String>? {
        val assigned = subscriptions.filter { SubscriptionRulePolicy.choice(it) != null && containsServer(it, serverId) }
        if (assigned.isEmpty()) return null
        val all = subscriptions.filter { containsServer(it, serverId) }
        require(all.size == 1) { "Сервер входит в несколько подписок. Уберите совпадающее подключение перед выбором группы правил." }
        return assigned.single().let { it to requireNotNull(SubscriptionRulePolicy.choice(it)) }
    }

    private fun selectedProfile(sub: JSONObject, choice: String, subscriptions: List<JSONObject>): Pair<JSONObject, JSONObject>? =
        when {
            choice == SubscriptionRulePolicy.OWN -> SubscriptionRulePolicy.effective(sub)?.let { sub to it }
            choice.startsWith(SubscriptionRulePolicy.SUBSCRIPTION) -> subscriptions.firstOrNull {
                it.getString("id") == choice.removePrefix(SubscriptionRulePolicy.SUBSCRIPTION)
            }?.let { other -> SubscriptionRulePolicy.effective(other)?.let { other to it } }
            choice.startsWith(SubscriptionRulePolicy.COPY) -> SubscriptionRulePolicy.copies(sub)
                .firstOrNull { it.getString("id") == choice.removePrefix(SubscriptionRulePolicy.COPY) }?.let { sub to it }
            else -> null
        }

    private fun selectedProjection(state: JSONObject, sub: JSONObject, choice: String, subscriptions: List<JSONObject>): JSONObject {
        val missing = "Выбранная группа правил подписки недоступна. Выберите другую группу в настройках подписки."
        if (choice == SubscriptionRulePolicy.MCRF) {
            val local = JSONObject(state.toString())
            if (RoutingGroups.isImported(RoutingGroups.active(local))) RoutingGroups.select(local, RoutingGroups.ids.first())
            return ServerRoutingComposition.compose(local, null, "mcrf")
        }
        if (choice.startsWith(SubscriptionRulePolicy.GROUP)) {
            val id = choice.removePrefix(SubscriptionRulePolicy.GROUP)
            val settings = requireNotNull(RoutingGroups.importedSettings(state, id)) { missing }
            return ServerRoutingComposition.compose(profileProjection(state, id, settings), null, "mcrf")
        }
        val (author, profile) = requireNotNull(selectedProfile(sub, choice, subscriptions)) { missing }
        val ownerId = author.getString("id") + profile.optString("id")
        return ServerRoutingComposition.compose(profileProjection(state, ownerId, profile.getJSONObject("settings")), null, "mcrf")
    }

    fun effectiveProfile(state:JSONObject,serverId:String,subscriptions:List<JSONObject>,explicitMode:Boolean=false):Pair<JSONObject,JSONObject>? {
        selectedSource(serverId, subscriptions)?.let { (sub, choice) -> return selectedProfile(sub, choice, subscriptions) }
        if(!explicitMode&&RoutingGroups.isImported(RoutingGroups.active(state)))return null
        val owner=owner(serverId,subscriptions)?:return null
        val profile=SubscriptionRulePolicy.effective(owner)?:return null
        return owner to profile
    }

    private fun requireAvailable(serverId:String,mode:String?,subscriptions:List<JSONObject>) {
        if(mode=="mcrf")return
        for(sub in subscriptions){
            val limit=sub.optJSONObject("metadata")?.let(::unavailable)?:continue
            require(!containsServer(sub,serverId)){"${limit.message} В настройках сервера выберите «Только правила MCRF»."}
        }
    }

    private fun owner(serverId:String,subscriptions:List<JSONObject>):JSONObject? =
        subscriptions.singleOrNull {containsServer(it,serverId)}

    private fun containsServer(subscription:JSONObject,serverId:String):Boolean {
        val servers=subscription.getJSONArray("servers")
        return (0 until servers.length()).any {index->ServerImport.read(servers.getString(index)).any {it.id==serverId}}
    }
}
