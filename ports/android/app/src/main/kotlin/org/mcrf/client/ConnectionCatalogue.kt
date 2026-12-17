package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Pure transaction model. The v1 schema remains compatible with existing encrypted catalogues. */
class ConnectionCatalogue(source: String) {
    companion object { const val MAX_SUBSCRIPTIONS = 256 }
    private var deferredRoutingCopies: MutableSet<String>? = null
    private val data = XrayFullProfile.expandCatalogue(if (source.isEmpty()) JSONObject().put("version", 1)
        .put("servers", JSONArray()).put("subscriptions", JSONArray()) else JSONObject(source))
    init {
        require(data.getInt("version") == 1) { "Неизвестный формат каталога." }
        if (!data.has("subscriptions")) data.put("subscriptions", JSONArray())
        data.getJSONArray("servers")
        if(data.has("inviteServers"))require(data.getJSONArray("inviteServers").length()<=1000){"Слишком много подключений инвайта."}
        val subscriptions = data.getJSONArray("subscriptions")
        require(subscriptions.length() <= MAX_SUBSCRIPTIONS) { "Слишком много подписок." }
        val ids = hashSetOf<String>(); val urls = hashSetOf<String>()
        repeat(subscriptions.length()) { i ->
            val sub = subscriptions.getJSONObject(i)
            if(sub.has("title"))require(sub.get("title") is String&&sub.getString("title").let {it.length in 1..256&&it.none(Char::isISOControl)}) {"Некорректное название подписки."}
            if(sub.has("hidden"))require(sub.get("hidden") is Boolean) {"Некорректная видимость подписки."}
            if(sub.has("userAgent")){require(sub.get("userAgent") is String);SubscriptionOptions.header(sub.getString("userAgent"))}
            SubscriptionRulePolicy.validate(sub)
            SubscriptionDeviceConsent.validate(sub)
            LargeProfileImport.read(sub.optJSONObject(LargeProfileImport.KEY))
            sub.getJSONArray("servers")
            require(sub.getString("id").isNotEmpty() && ids.add(sub.getString("id")) &&
                urls.add(SubscriptionClient.address(sub.getString("url")).toString())) { "Некорректный каталог подписок." }
        }
        AutoExclusions.parse(data.optString("autoExclusions",""))
        val validatedEntries=entries()
        data.optJSONObject("warpAccounts")?.let {accounts ->
            require(accounts.length()<=128)
            val byId=validatedEntries.associateBy {it.id}
            accounts.keys().forEach {id ->require(byId[id]?.let(WarpProfile::isWarp)==true);WarpProfile.account(accounts.getString(id))}
        }
        if(data.has("warpCommitReceipts"))validateWarpReceipts(data.getJSONObject("warpCommitReceipts"))
    }
    fun serialize(): String = XrayFullProfile.compactCatalogue(data).toString().also {
        require(it.toByteArray(Charsets.UTF_8).size <= ServerImport.MAX_BYTES) { "Каталог подключений больше 4 МБ." }
    }
    internal fun csqttMigrationState():JSONObject?=data.optJSONObject(CsqttEngineMigration.KEY)?.let {JSONObject(it.toString())}
    internal fun csqttMigrationState(value:JSONObject){data.put(CsqttEngineMigration.KEY,JSONObject(value.toString()))}
    fun entries(): List<ServerImport.Server> {
        val sections=ServerSectionChoice.assignments(data)
        val methods=BsMethods.read(data)
        val explicitVpn=sections.filterValues {!it}
        val result = linkedMapOf<String, ServerImport.Server>()
        fun append(links: JSONArray) = repeat(links.length()) { i ->
            ServerImport.read(links.getString(i)).forEach { result.putIfAbsent(it.id, ConnectionEdits.apply(it, data.optJSONObject("edits")?.optJSONObject(it.id))) }
        }
        append(data.getJSONArray("servers"))
        data.optJSONArray("inviteServers")?.let(::append)
        val subscriptions = data.getJSONArray("subscriptions")
        repeat(subscriptions.length()) { append(subscriptions.getJSONObject(it).getJSONArray("servers")) }
        return result.values.map {methods.apply(ServerSectionChoice.apply(it,explicitVpn),explicitVpn)}
    }
    internal fun bsMethods():BsMethods=BsMethods.read(data)
    internal fun configureBsMethods(change:(BsMethods)->BsMethods) {
        val before=bsMethods();val next=change(before)
        val check=JSONObject().put(BsMethods.KEY,next.json());BsMethods.read(check)
        data.optJSONObject(ServerSectionChoice.KEY)?.let {sections->
            val added=next.ids-before.ids
            ServerSectionChoice.assignments(data).forEach {(id,bs)->
                if(bs&&id !in next.ids||!bs&&id in added)sections.remove(id)
            }
        }
        data.put(BsMethods.KEY,next.json())
    }
    fun subscriptions(): List<JSONObject> {
        val list = data.getJSONArray("subscriptions")
        return (0 until list.length()).map { JSONObject(list.getJSONObject(it).toString()) }
    }
    fun inviteEntries():List<ServerImport.Server> = data.optJSONArray("inviteServers")?.let {links->
        (0 until links.length()).flatMap {ServerImport.read(links.getString(it))}
    }.orEmpty()
    /** One owned snapshot, independent of protocol, address or number of servers. */
    fun replaceInvite(imported:List<ServerImport.Server>):Int {
        require(imported.size<=1000){"Слишком много подключений инвайта."}
        val next=imported.distinctBy {it.id};val before=inviteEntries()
        if(!data.has("inviteServers")) {
            // Older clients imported this exact snapshot into the manual list.
            // Adopt matching records once; unrelated manual/subscription entries stay separate.
            val ids=next.mapTo(hashSetOf()){it.id};val manual=data.getJSONArray("servers")
            for(i in manual.length()-1 downTo 0)if(ServerImport.read(manual.getString(i)).all {it.id in ids})manual.remove(i)
        }
        data.put("inviteServers",JSONArray(next.map {it.original}))
        preserveRenamedChoices(before,next);pruneSelection()
        return next.size
    }
    internal fun <T> deferAutomaticRoutingCopies(action: () -> T): T {
        if (deferredRoutingCopies != null) return action()
        val pending = linkedSetOf<String>()
        deferredRoutingCopies = pending
        try {
            return action().also { applyAutomaticRoutingCopies(pending) }
        } finally {
            deferredRoutingCopies = null
        }
    }

    private fun scheduleAutomaticRoutingCopy(id: String) {
        val deferred = deferredRoutingCopies
        if (deferred == null) applyAutomaticRoutingCopies(setOf(id)) else deferred.add(id)
    }

    private fun applyAutomaticRoutingCopies(ids: Set<String>) {
        if (ids.isEmpty()) return
        // The provider refresh and the user's current edits take precedence over optional copies.
        var available = ServerImport.MAX_BYTES - data.toString().toByteArray(Charsets.UTF_8).size
        val subscriptions = data.getJSONArray("subscriptions")
        repeat(subscriptions.length()) { index ->
            val current = subscriptions.getJSONObject(index)
            if (current.getString("id") !in ids) return@repeat
            val copy = SubscriptionRulePolicy.automaticCopy(current) ?: return@repeat
            val growth = copy.toString().toByteArray(Charsets.UTF_8).size - current.toString().toByteArray(Charsets.UTF_8).size
            if (growth <= available) {
                subscriptions.put(index, copy)
                available -= growth
            }
        }
    }

    /** Called against the fresh commit candidate, after every fetch succeeds. No resurrection of removed subscriptions. */
    fun refreshFetched(downloaded: Map<String, SubscriptionClient.Downloaded>, clearOnSuccess: Boolean,
        expectedIds: Map<String, String>? = null, defaultUserAgent: String = SubscriptionOptions.DEFAULT_USER_AGENT): SubscriptionChanges = deferAutomaticRoutingCopies {
        var result = SubscriptionChanges()
        val present = subscriptions().associateBy { it.getString("url") }
        downloaded.forEach { (url, fetched) ->
            val current = present[url]
            val currentAgent = current?.optString("userAgent")?.takeIf { it.isNotEmpty() } ?: defaultUserAgent
            if (current != null && (expectedIds == null || expectedIds[url] == current.getString("id")) &&
                (fetched.userAgent == null || fetched.userAgent == currentAgent))
                result += replaceSubscription(url, fetched.servers, fetched.metadata, clearOnSuccess)
        }
        result
    }
    fun add(text: String): Int {
        val imported = ServerImport.read(text)
        val ids = entries().mapTo(hashSetOf()) { it.id }
        var count = 0
        imported.forEach { if (ids.add(it.id)) { data.getJSONArray("servers").put(it.original); count++ } }
        return count
    }
    internal fun addSubscriptionAddress(address:String,metadata:JSONObject) {
        val url=SubscriptionClient.address(address).toString()
        val subscriptions=data.getJSONArray("subscriptions")
        if((0 until subscriptions.length()).any {subscriptions.getJSONObject(it).getString("url")==url})return
        require(subscriptions.length()<MAX_SUBSCRIPTIONS) {"Слишком много подписок."}
        subscriptions.put(JSONObject().put("id",UUID.randomUUID().toString()).put("url",url)
            .put("servers",JSONArray()).put("metadata",JSONObject(metadata.toString())))
    }
    @JvmOverloads fun replaceSubscription(address: String, imported: List<ServerImport.Server>, metadata: JSONObject? = null, clearOnSuccess: Boolean = true,userAgent:String?=null,
        largeProfileChoices:Map<String,Boolean>?=null,sendDeviceHeaders:Boolean?=null): SubscriptionChanges {
        val url = SubscriptionClient.address(address).toString()
        require(imported.isNotEmpty()) { "В подписке нет подключений. Старые данные сохранены." }
        val subscriptions = data.getJSONArray("subscriptions")
        val index = (0 until subscriptions.length()).firstOrNull { subscriptions.getJSONObject(it).getString("url") == url }
        val previous = index?.let { subscriptions.getJSONObject(it) }
        rejectRoutingRegression(previous?.optJSONObject("metadata"),metadata)
        val sub = previous?.let { JSONObject(it.toString()) } ?: JSONObject().put("id", UUID.randomUUID().toString())
        SubscriptionDeviceConsent.apply(sub,sendDeviceHeaders)
        val before = previous?.getJSONArray("servers")?.let { links -> (0 until links.length()).flatMap { ServerImport.read(links.getString(it)) } }.orEmpty()
        val consentActive=previous!=null||largeProfileChoices!=null||sub.has(LargeProfileImport.KEY)
        val choices=LargeProfileImport.read(sub.optJSONObject(LargeProfileImport.KEY))+largeProfileChoices.orEmpty()
        val allowed=if(consentActive)LargeProfileImport.retained(imported,choices,before.mapTo(hashSetOf()){it.id})else imported
        val after = merged(before, allowed, clearOnSuccess)
        if(consentActive){
            val currentIds=(imported+before).mapTo(hashSetOf()){it.id}+largeProfileChoices.orEmpty().keys
            val retainedChoices=JSONObject(choices.filterKeys {it in currentIds})
            LargeProfileImport.read(retainedChoices)
            sub.put(LargeProfileImport.KEY,retainedChoices)
        }
        val pendingLarge=if(consentActive)imported.count {LargeProfileImport.large(it)&&it.id !in choices&&before.none {old->old.id==it.id}}else 0
        val changes = SubscriptionChanges.between(before, after).copy(pendingLargeProfiles=pendingLarge)
        sub.put("url", url).put("servers", JSONArray(after.map { it.original })).put("updatedAt", System.currentTimeMillis())
        val considerCopy = if (metadata != null) {
            sub.put("metadata", retainedRoutingMetadata(previous?.optJSONObject("metadata"),metadata))
            SubscriptionRulePolicy.providerUpdated(sub)
        } else false
        if(userAgent!=null){SubscriptionOptions.header(userAgent);sub.put("userAgent",userAgent)}
        if (index == null) {
            require(subscriptions.length() < MAX_SUBSCRIPTIONS) { "Слишком много подписок." }
            subscriptions.put(sub)
        } else subscriptions.put(index, sub)
        preserveRenamedChoices(before, after)
        pruneSelection()
        if (considerCopy) scheduleAutomaticRoutingCopy(sub.getString("id"))
        return changes
    }
    private fun merged(before: List<ServerImport.Server>, imported: List<ServerImport.Server>, clear: Boolean): List<ServerImport.Server> {
        if (clear) return imported.distinctBy { it.id }
        val newKeys = imported.map { if(it.original.contains("://")) it.original.substringBefore('#') else it.original }.toSet()
        return (before.filter { (if(it.original.contains("://")) it.original.substringBefore('#') else it.original) !in newKeys } + imported).distinctBy { it.id }
    }
    private fun preserveRenamedChoices(before: List<ServerImport.Server>, after: List<ServerImport.Server>) {
        fun key(s: ServerImport.Server) = if(s.original.contains("://")) s.original.substringBefore('#') else s.original
        val old = before.groupBy(::key); val new = after.groupBy(::key)
        val selected = data.optJSONArray("autoServers")?.let { values -> (0 until values.length()).map { values.getString(it) }.toMutableSet() } ?: mutableSetOf()
        old.forEach { (key, values) ->
            val next = new[key].orEmpty()
            if(values.size == 1 && next.size == 1 && values[0].id != next[0].id) {
                val from = values[0].id; val to = next[0].id
                val methods=bsMethods()
                if(from in methods.ids)data.put(BsMethods.KEY,methods.copy(ids=methods.ids-from+to).json())
                if(from in selected) selected.add(to)
                listOf("edits", "probes", "timedSteerProbes", "exitTests", ServerSectionChoice.KEY).forEach { section -> data.optJSONObject(section)?.let { if(it.has(from) && !it.has(to)) it.put(to,it.get(from)) } }
            }
        }
        data.put("autoServers", JSONArray(selected))
    }
    fun remove(id: String) {
        fun removeFrom(links: JSONArray) {
            for (i in links.length() - 1 downTo 0) if (ServerImport.read(links.getString(i)).any { it.id == id }) links.remove(i)
        }
        removeFrom(data.getJSONArray("servers"))
        data.optJSONArray("inviteServers")?.let(::removeFrom)
        val subscriptions = data.getJSONArray("subscriptions")
        repeat(subscriptions.length()) { removeFrom(subscriptions.getJSONObject(it).getJSONArray("servers")) }
        pruneSelection()
    }
    fun removeSubscription(id: String) {
        val list = data.getJSONArray("subscriptions")
        for (i in list.length() - 1 downTo 0) if (list.getJSONObject(i).getString("id") == id) list.remove(i)
        pruneSelection()
    }
    private fun retainedRoutingMetadata(previous:JSONObject?,incoming:JSONObject):JSONObject = JSONObject(incoming.toString()).apply {
        // A temporary omission by a remote-profile cache must not erase a usable
        // policy. An explicit routing/off remains authoritative for this source.
        if(!has("routing")&&!optBoolean("routingDisabled")&&SubscriptionRouting.unavailable(this)==null){
            val unavailable=previous?.let(SubscriptionRouting::unavailable)
            if(unavailable!=null)put("routingExpected",true).put(SubscriptionRouting.UNAVAILABLE,unavailable.name)
            else if(optBoolean("routingExpected"))previous?.optJSONObject("routing")?.let {
                put("routing",JSONObject(it.toString()));put("routingUsingSaved",true)
            }
        }
    }
    private fun rejectRoutingRegression(previous:JSONObject?,incoming:JSONObject?) {
        if(previous?.optJSONObject("routing")==null||incoming==null)return
        val limit=SubscriptionRouting.unavailable(incoming)?:return
        throw IllegalArgumentException("${limit.message} Серверы и правила из предыдущего обновления сохранены.")
    }
    fun renameSubscription(id:String,title:String){
        val value=title.trim()
        require(value.length in 1..256&&value.none(Char::isISOControl)) {"Название подписки: от 1 до 256 символов без управляющих знаков."}
        subscription(id).put("title",value)
    }
    fun setSubscriptionHidden(id:String,hidden:Boolean){subscription(id).put("hidden",hidden)}
    internal fun configureSubscriptionPolicy(id: String, options: SubscriptionRulePolicy.Configuration,
                                              expected: SubscriptionRulePolicy.Configuration) {
        val sub = subscription(id)
        require(SubscriptionRulePolicy.configuration(sub) == expected) {
            "Настройки подписки изменились. Откройте меню заново."
        }
        options.interval?.let(SubscriptionSchedule::validateMinutes)
        val choice = options.choice
        if (choice != expected.choice) {
            val sourceId = choice?.takeIf { it.startsWith(SubscriptionRulePolicy.SUBSCRIPTION) }
                ?.removePrefix(SubscriptionRulePolicy.SUBSCRIPTION)
            require(sourceId == null || sourceId != id && SubscriptionRulePolicy.effective(subscription(sourceId)) != null) {
                "Выбранные правила подписки больше недоступны."
            }
            if (choice == SubscriptionRulePolicy.OWN) require(SubscriptionRulePolicy.effective(sub) != null) {
                "Эта подписка пока не предоставила правила."
            }
            if (choice?.startsWith(SubscriptionRulePolicy.COPY) == true) {
                val selectedCopy = choice.removePrefix(SubscriptionRulePolicy.COPY)
                require(SubscriptionRulePolicy.copies(sub).any { it.getString("id") == selectedCopy }) { "Копия правил удалена." }
            }
            SubscriptionRulePolicy.select(sub, choice)
        }
        SubscriptionRulePolicy.setInterval(sub, options.interval)
        SubscriptionRulePolicy.setUpdateAction(sub, options.updateAction)
    }

    internal fun editSubscriptionRules(id: String, copyId: String?, expected: String, edit: (JSONObject) -> Unit) =
        SubscriptionRulePolicy.edit(subscription(id), copyId, expected, edit)

    internal fun resolveSubscriptionRules(id: String, expected: String, decision: SubscriptionRulePolicy.Decision) =
        SubscriptionRulePolicy.resolve(subscription(id), expected, decision)

    internal fun deleteSubscriptionRuleCopy(id: String, copyId: String) =
        SubscriptionRulePolicy.deleteCopy(subscription(id), copyId)
    @JvmOverloads fun configureSubscription(id:String,title:String,userAgent:String,sendDeviceHeaders:Boolean?=null){
        SubscriptionOptions.header(userAgent);renameSubscription(id,title);subscription(id).put("userAgent",userAgent)
        SubscriptionDeviceConsent.apply(subscription(id),sendDeviceHeaders)
    }
    private fun subscription(id:String):JSONObject {
        val values=data.getJSONArray("subscriptions")
        return (0 until values.length()).map {values.getJSONObject(it)}.firstOrNull {it.getString("id")==id}
            ?:throw IllegalArgumentException("Подписка уже удалена.")
    }
    @JvmOverloads fun editSubscription(id: String, address: String, imported: List<ServerImport.Server>, metadata: JSONObject? = null, clearOnSuccess: Boolean = true): SubscriptionChanges {
        val url = SubscriptionClient.address(address).toString()
        require(imported.isNotEmpty()) { "В подписке нет подключений. Старые данные сохранены." }
        val list = data.getJSONArray("subscriptions")
        val index = (0 until list.length()).firstOrNull { list.getJSONObject(it).getString("id") == id }
            ?: throw IllegalArgumentException("Подписка уже удалена.")
        require((0 until list.length()).none { it != index && list.getJSONObject(it).getString("url") == url }) { "Эта подписка уже добавлена." }
        val old = list.getJSONObject(index)
        val previousMetadata=old.optJSONObject("metadata").takeIf {old.getString("url")==url}
        rejectRoutingRegression(previousMetadata,metadata)
        val links = old.getJSONArray("servers")
        val before = (0 until links.length()).flatMap { ServerImport.read(links.getString(it)) }
        val sameSource=old.getString("url")==url
        val choices=if(sameSource)LargeProfileImport.read(old.optJSONObject(LargeProfileImport.KEY))else emptyMap()
        val existing=if(sameSource)before.mapTo(hashSetOf()){it.id}else emptySet()
        val allowed=LargeProfileImport.retained(imported,choices,existing)
        val after = merged(before, allowed, clearOnSuccess)
        val pendingLarge=imported.count {LargeProfileImport.large(it)&&it.id !in choices&&it.id !in existing}
        val changed = JSONObject(old.toString()).put("url", url)
            .put("servers", JSONArray(after.map { it.original })).put("updatedAt", System.currentTimeMillis())
            .put(LargeProfileImport.KEY,JSONObject(choices))
        if (old.getString("url") != url) {
            SubscriptionRulePolicy.sourceChanged(changed)
            changed.remove("metadata")
        }
        val considerCopy = if (metadata != null) {
            changed.put("metadata", retainedRoutingMetadata(previousMetadata,metadata))
            SubscriptionRulePolicy.providerUpdated(changed)
        } else false
        list.put(index, changed)
        preserveRenamedChoices(before, after)
        pruneSelection()
        if (considerCopy) scheduleAutomaticRoutingCopy(id)
        return SubscriptionChanges.between(before, after).copy(pendingLargeProfiles=pendingLarge)
    }
    fun autoIds(): Set<String> {
        if(data.optJSONArray("autoServers")==null)return emptySet()
        return autoIds(entries().mapTo(hashSetOf()) { it.id })
    }
    /** A published view already validated and parsed these IDs. */
    internal fun autoIds(existing: Set<String>): Set<String> {
        val list = data.optJSONArray("autoServers") ?: return emptySet()
        return (0 until list.length()).map { list.getString(it) }.filterTo(linkedSetOf()) { it in existing }
    }
    fun setAuto(id: String, selected: Boolean) {
        require(entries().any { it.id == id && it.configuration == null && (!it.needsEngine() || it.carrier != null) }) { "Этот сервер пока не доступен для автовыбора." }
        val pool = autoIds().toMutableSet()
        if (selected) pool.add(id) else pool.remove(id)
        data.put("autoServers", JSONArray(pool))
    }
    fun probes(): JSONObject = JSONObject((data.optJSONObject("probes") ?: JSONObject()).toString())
    internal fun timedSteerProbes(): JSONObject = JSONObject((data.optJSONObject("timedSteerProbes") ?: JSONObject()).toString())
    internal fun probeDelay(id:String):Long? = data.optJSONObject("probes")?.optJSONObject(id)?.optLong("delay",-1)
    fun autoExclusions()=data.optString("autoExclusions","")
    fun setAutoExclusions(value:String){AutoExclusions.parse(value);data.put("autoExclusions",value.trim())}
    fun exitTests()=JSONObject((data.optJSONObject("exitTests")?:JSONObject()).toString())
    fun clearExitCountry(id:String){data.optJSONObject("exitTests")?.remove(id)}
    fun clearExitCountry(entry:ServerImport.Server) {
        val latest=entries().firstOrNull {it.id==entry.id}?:return
        if(RoutingDefaultsEdits.equivalent(ConnectionEdits.snapshot(latest),ConnectionEdits.snapshot(entry)))clearExitCountry(entry.id)
    }
    fun recordExitCountry(entry:ServerImport.Server,country:String,at:Long) {
        ServerEditorCommit.requireUnchanged(entries().firstOrNull {it.id==entry.id},ConnectionEdits.snapshot(entry))
        recordExitCountry(entry.id,country,at)
    }
    fun recordExitCountry(id:String,country:String,at:Long) {
        require(entries().any {it.id==id}&&country in java.util.Locale.getISOCountries().toSet()&&at>0)
        data.put("exitTests",exitTests().put(id,JSONObject().put("country",country).put("at",at)))
    }
    fun autoCandidates(input:List<ServerImport.Server>):List<ServerImport.Server> {
        val filter=AutoExclusions.parse(autoExclusions());val proof=exitTests()
        return input.filter {AutoExclusions.allowed(it,filter,proof)}
    }
    internal fun clearProbe(id: String, timedSteer: Boolean) {
        data.optJSONObject(if (timedSteer) "timedSteerProbes" else "probes")?.remove(id)
    }
    fun clearProbes(){data.remove("probes");data.remove("timedSteerProbes")}
    internal fun saveTvProfile(profile: TvTransferredProfile): Int {
        val target = profile.parse()
        if (entries().none { it.id == target.id }) add(profile.original)
        edit(target.id, profile.options)
        val current = entries().single { it.id == target.id }
        if (current.whitelists != target.whitelists) {
            val updated = ServerSectionChoice.move(data, target.id, target.whitelists)
            data.put(ServerSectionChoice.KEY, updated.getJSONObject(ServerSectionChoice.KEY))
        }
        return 1
    }

    fun edited(id: String) = data.optJSONObject("edits")?.has(id) == true
    internal fun useLocalRouting(id:String) {
        val saved=data.optJSONObject("edits")?.optJSONObject(id)
        if(saved?.optString(ServerRoutingMode.KEY)=="mcrf")return
        edit(id,JSONObject(saved?.toString()?:"{}").put(ServerRoutingMode.KEY,"mcrf"))
    }
    fun edit(id: String, options: JSONObject?) {
        val entry = entries().firstOrNull { it.id == id } ?: throw IllegalArgumentException("Подключение уже удалено.")
        if (options != null) ConnectionEdits.apply(entry, options)
        val edits = data.optJSONObject("edits") ?: JSONObject()
        if (options == null) edits.remove(id) else edits.put(id, JSONObject(options.toString()))
        data.put("edits", edits)
        data.put("probes", probes().apply { remove(id) })
        data.optJSONObject("timedSteerProbes")?.remove(id)
        data.optJSONObject("exitTests")?.remove(id)
    }
    @JvmOverloads fun recordProbe(id: String, delay: Long, now: Long, timedSteer: Boolean = false) {
        require(entries().any { it.id == id }) { "Проверяемый сервер уже удалён." }
        val key = if (timedSteer) "timedSteerProbes" else "probes"
        val probes = data.optJSONObject(key) ?: JSONObject().also { data.put(key, it) }
        probes.put(id, JSONObject().put("delay", delay).put("at", now))
    }
    fun warpAccount(id:String):String?=data.optJSONObject("warpAccounts")?.optString(id)?.takeIf {it.isNotEmpty()}
    /** Historical commit proof contains IDs only; it is not evidence that a deleted profile still exists. */
    fun warpReceipt(id:String):JSONObject? {
        validateReceiptId(id)
        return data.optJSONObject("warpCommitReceipts")?.optJSONObject(id)?.let {JSONObject(it.toString())}
    }
    /** One transaction preserves the account even when the endpoint changes. */
    @JvmOverloads fun saveWarp(rawAccount:String,config:String,previousId:String?=null,receiptId:String?=null):String {
        val receipts=data.optJSONObject("warpCommitReceipts") ?: JSONObject()
        if(receiptId!=null) { validateReceiptId(receiptId);require(!receipts.has(receiptId)){"Операция WARP уже зафиксирована."} }
        val sequence=if(receiptId!=null) {
            val last=receipts.keys().asSequence().map {receipts.getJSONObject(it).getLong("sequence")}.maxOrNull() ?: 0L
            require(last<Long.MAX_VALUE){"Счётчик операций WARP исчерпан."};last+1
        } else 0L
        val account=WarpProfile.account(rawAccount);val entry=WarpProfile.prepare(config,account.toString())
        val previous=previousId?.let {id ->entries().firstOrNull {it.id==id&&WarpProfile.isWarp(it)} ?: throw IllegalArgumentException("Профиль WARP уже удалён.")}
        if(previous!=null)require(previous.endpoint!!.getString("private_key")==account.getString("private_key")){"Нельзя заменить ключ существующего WARP."}
        val wasAutoSelected=previous?.id?.let {it in autoIds()} == true
        val accounts=data.optJSONObject("warpAccounts") ?: JSONObject()
        if(previous!=null){remove(previous.id);accounts.remove(previous.id)}
        require(accounts.length()<128||accounts.has(entry.id)){"Допускается до 128 аккаунтов WARP."}
        add(entry.original);accounts.put(entry.id,account.toString());data.put("warpAccounts",accounts)
        // Transfer the explicit pool choice inside the same encrypted catalogue commit.
        // remove() prunes the previous endpoint's probe; a rescan must earn a fresh measurement.
        if(wasAutoSelected)setAuto(entry.id,true)
        if(previous!=null){
            data.optJSONObject("probes")?.remove(entry.id)
            data.optJSONObject("timedSteerProbes")?.remove(entry.id)
        }
        if(receiptId!=null) {
            while(receipts.length()>=64) {
                val oldest=receipts.keys().asSequence().minByOrNull {receipts.getJSONObject(it).getLong("sequence")}!!
                receipts.remove(oldest)
            }
            val proof=JSONObject().put("newId",entry.id).put("sequence",sequence)
            if(previousId!=null)proof.put("previousId",previousId)
            receipts.put(receiptId,proof);data.put("warpCommitReceipts",receipts)
        }
        return entry.id
    }
    private fun validateReceiptId(id:String) {
        require(id.length==36 && try {UUID.fromString(id).toString()==id} catch(_:IllegalArgumentException){false}) {"Некорректный идентификатор операции WARP."}
    }
    private fun validateWarpReceipts(receipts:JSONObject) {
        require(receipts.length()<=64){"Слишком много квитанций WARP."}
        val sequences=hashSetOf<Long>()
        receipts.keys().forEach {id ->
            validateReceiptId(id)
            val proof=receipts.getJSONObject(id)
            require(proof.keys().asSequence().all {it in setOf("previousId","newId","sequence")}) {"Неизвестные поля квитанции WARP."}
            fun profileId(key:String) {val value=proof.get(key);require(value is String && value.matches(Regex("[0-9a-f]{64}"))) {"Некорректный ID профиля в квитанции WARP."}}
            profileId("newId");if(proof.has("previousId"))profileId("previousId")
            val sequence=proof.get("sequence")
            require((sequence is Int || sequence is Long) && (sequence as Number).toLong()>0 && sequences.add(sequence.toLong())) {"Некорректный порядок квитанций WARP."}
        }
    }
    private fun pruneSelection() {
        val existing = entries().mapTo(hashSetOf()) { it.id }
        data.put("autoServers", JSONArray(autoIds()))
        val probes = probes()
        probes.keys().asSequence().toList().filter { it !in existing }.forEach { probes.remove(it) }
        data.put("probes", probes)
        data.optJSONObject("timedSteerProbes")?.let { timed ->
            timed.keys().asSequence().toList().filter { it !in existing }.forEach { timed.remove(it) }
        }
        data.optJSONObject("edits")?.let { edits -> edits.keys().asSequence().toList().filter { it !in existing }.forEach(edits::remove) }
        data.optJSONObject(ServerSectionChoice.KEY)?.let { sections -> sections.keys().asSequence().toList().filter {it !in existing}.forEach(sections::remove) }
        if(data.has(BsMethods.KEY)) {
            val methods=bsMethods();val retained=methods.ids.intersect(existing)
            if(retained!=methods.ids)data.put(BsMethods.KEY,methods.copy(ids=retained).json())
        }
        data.optJSONObject("warpAccounts")?.let {accounts ->accounts.keys().asSequence().toList().filter {it !in existing}.forEach(accounts::remove)}
    }
}
