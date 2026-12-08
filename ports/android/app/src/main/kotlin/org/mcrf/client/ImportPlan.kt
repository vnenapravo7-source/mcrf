package org.mcrf.client

/** Nothing is written while links are parsed, subscriptions fetched or engines installed. */
class ImportPlan private constructor(
    val manual: String, val subscriptions: Map<String, SubscriptionClient.Downloaded>,
    val entries: List<ServerImport.Server>,
    private val versionEdits:Map<String,org.json.JSONObject> = emptyMap(),
    private val newOnlyEdits:Map<String,org.json.JSONObject> = emptyMap(),
    private val tvProfile: TvTransferredProfile? = null,
    private val approvedLocalRouting:Set<String> = emptySet(),
    private val keepExistingSubscriptions:Boolean = false,
    private val generatedCallEntryIds:Map<String,String> = emptyMap()
) {
    val engines: Set<String> = requiredEngines(entries)
    internal fun withLargeProfileChoices(choices:Map<String,Boolean>):ImportPlan {
        val large=LargeProfileImport.candidates(this)
        if(large.any {it.id !in choices})throw LargeProfileImport.Required()
        val skipped=large.filter {choices[it.id]==false}.mapTo(hashSetOf()){it.id}
        val downloaded=subscriptions.mapNotNull {(url,value)->
            val retained=value.servers.filter {it.id !in skipped}
            val metadata=org.json.JSONObject(value.metadata.toString())
            if(retained.size<value.servers.size)metadata.put("skippedServers",metadata.optInt("skippedServers",0)+value.servers.size-retained.size)
            if(retained.isEmpty())null else url to SubscriptionClient.Downloaded(retained,metadata,value.userAgent,
                value.servers.filter(LargeProfileImport::large).associate {it.id to choices.getValue(it.id)},value.sendDeviceHeaders)
        }.toMap()
        val kept=entries.filter {it.id !in skipped}
        if(kept.isEmpty())throw LargeProfileImport.Empty()
        val keptIds=kept.mapTo(hashSetOf()){it.id}
        val filteredManual=if(manual.isNotBlank()&&skipped.isNotEmpty()){
            val retained=ServerImport.read(manual).filter {it.id !in skipped}
            if(retained.isEmpty())""else org.json.JSONArray(retained.map {it.original}).toString()
        }else manual
        return ImportPlan(filteredManual,downloaded,kept,versionEdits.filterKeys {it in keptIds},newOnlyEdits.filterKeys {it in keptIds},tvProfile,approvedLocalRouting.intersect(keptIds),
            keepExistingSubscriptions,generatedCallEntryIds)
    }
    internal val unavailableRouting:Map<String,GeoDataConfig.ProviderLimit> = buildMap {
        subscriptions.values.forEach {subscription->
            SubscriptionRouting.unavailable(subscription.metadata)?.let {limit->
                subscription.servers.forEach {entry->put(entry.id,limit)}
            }
        }
    }
    fun withRoutingChoices(choices:Map<String,String>,existing:Set<String>,anonymousVk:Boolean=false,teamsVk:Boolean=false):ImportPlan {
        if(unavailableRouting.keys.any {choices[it]!="mcrf"})throw ServerRoutingMode.Required()
        val edits=newOnlyEdits.toMutableMap()
        val versions=versionEdits.toMutableMap()
        val prepared=entries.map {entry->
            val anonymous = anonymousVk && entry.id !in existing && ConnectionEdits.usesVkCalls(entry)
            val teams = teamsVk && entry.id !in existing && ConnectionEdits.usesVkCalls(entry)
            if(entry.id in unavailableRouting && !anonymous && !teams)return@map ConnectionEdits.apply(entry,org.json.JSONObject().put(ServerRoutingMode.KEY,"mcrf"))
            if(entry.id in existing)return@map entry
            val choice=if(XrayFullProfile.localRoutingOnly(entry.configuration))"mcrf"
                else choices[entry.id]?.takeIf(ServerRoutingMode::valid)?:throw ServerRoutingMode.Required()
            val options=org.json.JSONObject((versions[entry.id]?:edits[entry.id]?:org.json.JSONObject()).toString()).put(ServerRoutingMode.KEY,choice)
            if (teams) options.put("carrier",org.json.JSONObject(requireNotNull(entry.carrier).toString()).put(VkTeamsProfile.KEY,"teams"))
            else if (anonymous) options.put(ConnectionEdits.ANONYMOUS_VK, true)
            if(entry.id in versions)versions[entry.id]=options else edits[entry.id]=options
            ConnectionEdits.apply(entry,options)
        }
        return ImportPlan(manual,subscriptions,prepared,versions,edits,tvProfile,unavailableRouting.keys,
            keepExistingSubscriptions,generatedCallEntryIds)
    }
    fun commit(catalogue: Connections):Int {
        require(approvedLocalRouting.containsAll(unavailableRouting.keys)){
            "Выберите «Только правила MCRF» для подписки с недоступными правилами."
        }
        return tvProfile?.let(catalogue::importTvProfile)
            ?:catalogue.importFetched(manual,subscriptions,versionEdits,newOnlyEdits,approvedLocalRouting,keepExistingSubscriptions)
    }
    fun commitInvite(catalogue:Connections)=catalogue.replaceInvite(entries,versionEdits,newOnlyEdits)
    internal fun importedEntryId(sourceId:String)=generatedCallEntryIds[sourceId]?:sourceId

    internal fun withGeneratedVkCalls(generated:List<String>,existing:Set<String>):ImportPlan {
        require(subscriptions.isEmpty()&&manual.isNotBlank()) {"Заменять звонки можно при импорте отдельных ссылок."}
        val calls=VkHashPool.unique(generated)
        require(calls.isNotEmpty()) {"Сначала создайте хотя бы один звонок VK."}
        val versionOptions=versionEdits.toMutableMap()
        val localOptions=newOnlyEdits.toMutableMap()
        val replaced=entries.filter {it.id !in existing&&ConnectionEdits.usesVkCalls(it)}.associate {entry->
            val carrier=org.json.JSONObject(requireNotNull(entry.carrier).toString()).apply {
                put("name",entry.name)
                put("hashes",org.json.JSONArray(calls.map {VkRelayProtocol.hash(it,entry.protocol)}))
                remove("vk_token")
                remove("vk_runtime_token")
                if(Csqtt25Profile.isProfile(this)) {
                    put("vk_hash_mode","manual")
                    if(optString("vk_auth_mode")=="auto_js")put("vk_auth_mode","vkcalls")
                    if(optInt("link_workers")==0&&!optBoolean("allow_hash_redistribution")&&optInt("workers")>calls.size*10)
                        put("workers",minOf(100,calls.size*10))
                } else {
                    put("hash_source","manual")
                    if(entry.protocol=="csqtt") {
                        put("vk_hash_mode","manual")
                        if(optString("vk_anon_path")=="auto_js")put("vk_anon_path","vkcalls")
                    }
                }
            }
            val parsed=ServerImport.read(carrier.toString()).single()
            versionOptions.remove(entry.id)
            localOptions.remove(entry.id)
            val option=org.json.JSONObject().put(ServerRoutingMode.KEY,entry.routingRules?:"mcrf_first")
            localOptions[parsed.id]=option
            entry.id to ConnectionEdits.apply(parsed,option)
        }
        val sources=ServerImport.read(manual).map {replaced[it.id]?.original?:it.original}
        return ImportPlan(org.json.JSONArray(sources).toString(),subscriptions,entries.map {replaced[it.id]?:it},
            versionOptions,localOptions,tvProfile,approvedLocalRouting,keepExistingSubscriptions,
            replaced.mapValues { it.value.id })
    }

    fun resolveCsqtt(choices:Map<String,String>,existing:Map<String,ServerImport.Server> = emptyMap()):ImportPlan {
        if(CsqttImportResolution.unresolved(entries,existing,choices).isNotEmpty())throw CsqttImportResolution.Required()
        val edits=linkedMapOf<String,org.json.JSONObject>()
        val resolved=entries.map {entry->
            existing[entry.id]?:CsqttImportResolution.resolve(entry,choices[entry.id].orEmpty()).also {selected->
                if(selected!==entry)edits[entry.id]=org.json.JSONObject().put("csqttVersion",choices.getValue(entry.id))
            }
        }
        return ImportPlan(manual,subscriptions,resolved,edits,newOnlyEdits,
            keepExistingSubscriptions=keepExistingSubscriptions,generatedCallEntryIds=generatedCallEntryIds)
    }
    companion object {
        fun requiredEngines(entries:List<ServerImport.Server>):Set<String> = entries.filter {it.needsEngine()}.flatMapTo(linkedSetOf()){entry->entry.carrier?.let {if(it.optString("type")=="csqtt")CsqttGenerations.requiredEngines(it)else setOf(EngineModules.carrierKind(it))}?:setOf(entry.protocol)}+
            if(entries.any {XrayFullProfile.contains(it.configuration)})setOf(ClientXrayPrimaryIdentity.KIND)else emptySet()
        internal fun forTv(profile: TvTransferredProfile): ImportPlan {
            val entry = profile.parse()
            require(!entry.needsEngine() || entry.carrier != null)
            return ImportPlan(profile.original, emptyMap(), listOf(entry), tvProfile = profile)
        }
        internal fun forKaring(preview: KaringBackupLink.Preview): ImportPlan {
            val manual = if (preview.manual.isEmpty()) "" else org.json.JSONArray(preview.manual.map { it.original }).toString()
            return ImportPlan(manual, preview.subscriptions, preview.entries, keepExistingSubscriptions = true)
        }
        fun empty()=ImportPlan("",emptyMap(),emptyList())
        /** The UI asks per URL before the first request; this does not fetch or write. */
        internal fun subscriptionAddresses(value:String):List<String> {
            require(value.toByteArray(Charsets.UTF_8).size<=ServerImport.MAX_BYTES){"Импорт больше 4 МБ."}
            val source=CompatibilityImportLinks.unwrapDocument(value.trim())
            if(source.startsWith('{')||source.startsWith('['))return emptyList()
            return source.lines().map {CompatibilityImportLinks.unwrap(it.trim())}
                .filter(SubscriptionClient::isAddress).map {SubscriptionClient.address(it).toString()}.distinct()
                .also {require(it.size<=ConnectionCatalogue.MAX_SUBSCRIPTIONS){"Слишком много подписок."}}
        }
        fun combine(plans:List<ImportPlan>):ImportPlan {
            require(plans.isNotEmpty())
            return ImportPlan(plans.joinToString("\n"){it.manual},plans.flatMap {it.subscriptions.entries}.associate {it.toPair()},plans.flatMap {it.entries})
        }
        fun prepare(value: String, fetch: (String) -> SubscriptionClient.Downloaded): ImportPlan =
            prepareWithManual(value, fetch) { it }

        private fun prepareWithManual(value:String, fetch:(String)->SubscriptionClient.Downloaded,
                                      prepareManual:(String)->String):ImportPlan {
            require(value.toByteArray(Charsets.UTF_8).size <= ServerImport.MAX_BYTES) { "Импорт больше 4 МБ." }
            val source = CompatibilityImportLinks.unwrapDocument(value.trim())
            HappCompatibility.rejectOpaque(source)
            require(!CompatibilityImportEncrypted.isEncrypted(source)) { "Для шифрованной ссылки MCRF нужен пароль." }
            val structured = source.startsWith('{') || source.startsWith('[')
            val downloaded = linkedMapOf<String, SubscriptionClient.Downloaded>()
            val addresses = linkedSetOf<String>()
            val manualSource = if (structured) source else source.lineSequence().map(String::trim)
                .filter {it.isNotEmpty()&&!it.startsWith('#')}
                .map(CompatibilityImportLinks::unwrap)
                .filter {line ->
                    if(!SubscriptionClient.isAddress(line))true else {
                        addresses.add(SubscriptionClient.address(line).toString())
                        false
                    }
                }.joinToString("\n")
            require(addresses.size <= ConnectionCatalogue.MAX_SUBSCRIPTIONS) { "Слишком много подписок." }
            val manual=if(manualSource.isBlank())"" else prepareManual(manualSource)
            // Reject local errors before making any provider request.
            val local = if (manual.isBlank()) emptyList() else ServerImport.read(manual)
            val budget=SubscriptionPayloadBudget().apply {acceptManual(local)}
            addresses.forEach { url ->
                val response=fetch(url);budget.accept(url,response);downloaded[url]=response
            }
            val entries = local + downloaded.values.flatMap { it.servers }
            require(entries.isNotEmpty()) { "В импорте нет подключений." }
            // A placeholder is not an implemented transport. Never silently accept it.
            require(entries.none { it.needsEngine() && it.carrier == null }) { "Формат этого дополнительного движка ещё переносится. Подключение не добавлено." }
            return ImportPlan(manual, downloaded, entries.distinctBy { it.id })
        }
        fun prepareEncrypted(value: String, password: CharArray, fetch: (String) -> SubscriptionClient.Downloaded): ImportPlan =
            prepare(CompatibilityImportEncrypted.decrypt(value, password), fetch)
        fun prepareNew(value: String, fetch: (String) -> SubscriptionClient.Downloaded, defaults: (org.json.JSONObject) -> org.json.JSONObject): ImportPlan =
            prepareWithManual(value, fetch) { CompatibilityImportQwdtt.applyNew(it, defaults) }
    }
}
