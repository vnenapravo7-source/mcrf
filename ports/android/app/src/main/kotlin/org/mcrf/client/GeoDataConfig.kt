package org.mcrf.client

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.security.MessageDigest

object GeoDataConfig {
    private const val MAX_MANUAL_SELECTORS=64
    internal const val MAX_PROVIDER_SELECTORS=2048
    private const val MAX_PROVIDER_RULES=1024
    private const val MAX_MATCH_VALUES=256
    private const val MAX_GEO_MATCH_VALUES=64
    private const val MAX_BATCH_LENGTH=250000
    private const val MAX_CATEGORY_FIELDS=250001
    private const val MAX_DATA_SOURCES=64
    private const val MAX_COMPILED_DATA_BYTES=128L*1024*1024
    private const val STANDARD_GEOSITE="https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat"
    internal enum class ProviderLimit(val message:String) {
        SELECTORS("Правила подписки содержат больше $MAX_PROVIDER_SELECTORS геокатегорий."),
        RULES("Правила подписки содержат больше $MAX_PROVIDER_RULES списков маршрутизации.")
    }
    internal class ProviderLimitExceeded(val limit:ProviderLimit):IllegalArgumentException(limit.message)

    fun defaults() = JSONObject().put("source", "Loyalsoldier").put("geoipUrl", "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat")
        .put("geositeUrl",STANDARD_GEOSITE).put("selectors",JSONArray())
    fun value(state: JSONObject) = state.optJSONObject("geoData") ?: defaults()
    internal data class SourceGroup(val kind:String,val settings:JSONObject,val indices:Set<Int>)
    internal fun sourceGroups(settings:JSONObject,needed:Set<Int>):List<SourceGroup> {
        val selectors=settings.getJSONArray("selectors")
        val sources=hashMapOf<Pair<String,String>,Pair<String,JSONObject>>()
        val groups=linkedMapOf<Pair<String,String>,Pair<JSONObject,MutableSet<Int>>>()
        for(index in needed){
            val selector=selectors.getJSONObject(index)
            val kind=selector.getString("kind")
            val origin=selector.optJSONObject("sourceSettings")
            val (name,effective)=sources.getOrPut(kind to origin?.toString().orEmpty()){
                val value=sourceSettings(settings,origin)
                sourceName(value,kind) to value
            }
            groups.getOrPut(kind to name){
                require(groups.size<MAX_DATA_SOURCES){"В профиле используется больше $MAX_DATA_SOURCES источников геоданных."}
                effective to linkedSetOf()
            }.second.add(index)
        }
        return groups.map {(key,group)->SourceGroup(key.first,group.first,group.second)}
    }
    private fun sourceSettings(settings:JSONObject,origin:JSONObject?):JSONObject {
        if(origin==null)return settings
        return JSONObject().apply {
            settings.keys().forEach {if(it!="cacheNamespace")put(it,settings.get(it))}
            origin.keys().forEach {put(it,origin.get(it))}
        }
    }
    /** The standard DLC-derived datasets call the Russian domain group category-ru.
     * Custom datasets keep their own category names, including a literal ru. */
    fun categoryCode(s: JSONObject, kind: String, code: String): String {
        val url=s.optString("geositeUrl")
        val standard=url==STANDARD_GEOSITE||url=="https://github.com/v2fly/domain-list-community/releases/latest/download/dlc.dat"
        val base=org.mcrf.steerprep.GeoSiteSelector.base(code)
        return if (kind == "geosite" && base.equals("ru", true) && standard) "category-ru"+code.substring(base.length) else code
    }
    /** Compatibility importer calls this for actual Happ/incy dataset references; no network side effects. */
    fun fromProvider(document: JSONObject): JSONObject {
        data class MatchBatch(val field:String,val values:JSONArray=JSONArray(),var length:Int=0)

        val s=defaults();val selectors=JSONArray();val providerRules=JSONArray()
        val strategy=HappRouteDomainPolicy.imported(document)
        if(strategy!=null)s.put(HappRouteDomainPolicy.STRATEGY,strategy.name)
        val geoIndices=mutableMapOf<Pair<String,String>,Int>()
        for(kind in listOf("geoip","geosite"))document.optString(if(kind=="geoip")"Geoipurl" else "Geositeurl").takeIf {it.isNotBlank()}?.let {s.put("${kind}Url",it).put("source","custom")}
        val order=document.optString("RouteOrder","block-proxy-direct").lowercase().split('-')
        require(order.size==3&&order.toSet()==setOf("block","proxy","direct")){"Неподдерживаемый порядок маршрутов провайдера."}
        for(target in order)for(suffix in listOf("Sites","Ip")) {
            val key=target.replaceFirstChar {it.uppercase()}+suffix
            require(!document.has(key)||document.optJSONArray(key)!=null){"Список $key должен быть массивом."}
            val a=document.optJSONArray(key)?:continue
            fun addRule(match:JSONObject) {
                if(providerRules.length()>=MAX_PROVIDER_RULES)throw ProviderLimitExceeded(ProviderLimit.RULES)
                RemoteRoutingImports.validateMatch(match)
                providerRules.put(JSONObject().put("id","provider-${providerRules.length()}").put("name",key).put("text","").put("mode","addresses").put("target",target).put("enabled",true).put("nativeMatch",match).apply {
                    if(strategy!=null)put(HappRouteDomainPolicy.STRATEGY,strategy.name)
                })
            }
            val batches=ArrayList<MatchBatch>()
            val current=mutableMapOf<Pair<String,String?>,MatchBatch>()
            var reachedFirstIp=false
            fun flush() {
                batches.forEach {addRule(JSONObject().put(it.field,it.values))}
                batches.clear()
                current.clear()
            }
            fun append(matchField:String,value:String,kind:String?=null) {
                // Entries in this list share the same outcome. The first destination-IP
                // match can trigger DNS, so keep later domain matches on its far side.
                if(!reachedFirstIp&&(matchField=="ip_cidr"||kind=="geoip")){
                    flush()
                    reachedFirstIp=true
                }
                val valueLength=JSONObject.quote(value).length+1
                val limit=if(kind==null)MAX_MATCH_VALUES else MAX_GEO_MATCH_VALUES
                val key=matchField to kind
                val batch=current[key]?.takeIf {it.values.length()<limit&&it.length+valueLength<=MAX_BATCH_LENGTH}
                    ?: MatchBatch(matchField).also {
                        if(providerRules.length()+batches.size>=MAX_PROVIDER_RULES)throw ProviderLimitExceeded(ProviderLimit.RULES)
                        current[key]=it
                        batches.add(it)
                    }
                batch.values.put(value)
                batch.length+=valueLength
            }
            repeat(a.length()){
                val item=a.get(it)
                require(item is String){"В списке $key ожидаются текстовые записи."}
                val text=item.trim()
                require(!text.startsWith("ext:")){"Внешние ext:*.dat требуют явной привязки URL и формата; автоматический перенос недоступен."}
                if(text.isBlank())return@repeat
                if(text.startsWith("geoip:")||text.startsWith("geosite:")){
                    // Keep domain and IP rule sets separate for DNS projection.
                    val kind=text.substringBefore(':');val code=categoryCode(s,kind,text.substringAfter(':'))
                    require(org.mcrf.steerprep.GeoSiteSelector.valid(kind,code)){"Неверная геокатегория провайдера."}
                    val index=geoIndices.getOrPut(kind to code.lowercase(java.util.Locale.ROOT)) {
                        val index=selectors.length()
                        if(index>=MAX_PROVIDER_SELECTORS)throw ProviderLimitExceeded(ProviderLimit.SELECTORS)
                        selectors.put(JSONObject().put("kind",kind).put("code",code).put("target",target).put("bound",true))
                        index
                    }
                    append("rule_set","mcrf-geo-$index",kind)
                }else if(suffix=="Ip")RouteRules.parse(text).getValue("ip_cidr").also {
                    require(it.isNotEmpty()){"Неверная IP-запись провайдера."}
                }.forEach {append("ip_cidr",it)}
                else when {
                    text.startsWith("full:")->append("domain",text.removePrefix("full:"))
                    text.startsWith("regexp:")->append("domain_regex",text.removePrefix("regexp:"))
                    text.startsWith("keyword:")->append("domain_keyword",text.removePrefix("keyword:"))
                    else->append("domain_suffix",text.removePrefix("domain:"))
                }
            }
            flush()
        }
        s.put("selectors",selectors).put("providerRules",providerRules);validate(s);return s
    }
    /** Merge only for config generation; user's stored lists and country fallback remain editable and intact. */
    fun orderedRules(state:JSONObject):JSONArray {
        val source=state.getJSONArray("rules");val provider=value(state).optJSONArray("providerRules")?:return source
        val out=JSONArray();var added=false
        repeat(source.length()){i -> val r=source.getJSONObject(i)
            if(!added&&RouteRules.countryPreset(r)){repeat(provider.length()){j ->out.put(provider.getJSONObject(j))};added=true};out.put(r)
        }
        if(!added)repeat(provider.length()){out.put(provider.getJSONObject(it))};return out
    }
    fun validate(s: JSONObject) {
        HappRouteDomainPolicy.saved(s)
        ImportedRuleProviders.validate(s)
        if(s.has("cacheNamespace"))require(s.getString("cacheNamespace").matches(Regex("profile-[a-f0-9]{32}")))
        require(s.getString("source") in setOf("Loyalsoldier", "v2fly", "custom"))
        for (k in listOf("geoip", "geosite")) RemoteRoutingConfig.https(s.getString("${k}Url"))
        val a = s.getJSONArray("selectors")
        validateSelectorCount(a)
        val origins=hashSetOf<String>()
        repeat(a.length()) { val r = a.getJSONObject(it); require(org.mcrf.steerprep.GeoSiteSelector.valid(r.getString("kind"),r.getString("code"))) { "Неверная геокатегория. Примеры: ru, category-ads-all, google@ads." }; require(r.getString("target") in setOf("proxy", "direct", "block"))
            require(!r.has("sourceSettings")||r.optJSONObject("sourceSettings")!=null)
            r.optJSONObject("sourceSettings")?.let {origin->
                val serialized=origin.toString()
                if(origins.add(serialized)){
                    require(origin.keys().asSequence().all {it in setOf("source","geoipUrl","geositeUrl","cacheNamespace")})
                    validate(JSONObject(serialized).put("selectors",JSONArray()))
                }
            }
        }
        val boundReferences=hashSetOf<Int>()
        require(!s.has("providerRules")||s.optJSONArray("providerRules")!=null){"Правила провайдера должны быть массивом."}
        s.optJSONArray("providerRules")?.let {rules ->
            if(rules.length()>MAX_PROVIDER_RULES)throw ProviderLimitExceeded(ProviderLimit.RULES)
            repeat(rules.length()){i ->val rule=rules.getJSONObject(i);require(rule.getString("target") in setOf("proxy","direct","block"));RemoteRoutingImports.validateMatch(rule.getJSONObject("nativeMatch"))
                HappRouteDomainPolicy.rule(rule)
                if(rule.has("enabled"))require(rule.get("enabled") is Boolean)
                boundReferences.addAll(references(rule.getJSONObject("nativeMatch"),a.length(),true))
            }
        }
        repeat(a.length()){i ->val item=a.getJSONObject(i)
            if(item.has("managedRule"))require(item.get("managedRule") is Boolean)
            if(item.has("bound"))require(item.get("bound") is Boolean)
            if(item.optBoolean("bound")){
                if(!s.has("providerRules"))error("Привязка категории не содержит правил провайдера.")
                require(i in boundReferences){"Категория не используется привязанными правилами провайдера."}
            }
        }
    }
    /** Keep indexes stable after local edits to provider batches. Removed references must not
     * turn into a stand-alone route or consume the user's manual selector slots. */
    fun retireUnreferencedProviderSelectors(state:JSONObject) {
        val geo=state.optJSONObject("geoData")?:return
        val rules=geo.optJSONArray("providerRules")?:return
        val selectors=geo.getJSONArray("selectors")
        val referenced=hashSetOf<Int>()
        repeat(rules.length()){index->
            referenced.addAll(references(rules.getJSONObject(index).getJSONObject("nativeMatch"),selectors.length(),true))
        }
        repeat(selectors.length()){index->
            val selector=selectors.getJSONObject(index)
            if(selector.optBoolean("bound")&&index !in referenced) {
                selector.remove("bound")
                selector.put("managedRule",true)
                if(!selector.has("sourceSettings"))selector.put("sourceSettings",JSONObject().apply {
                    listOf("source","geoipUrl","geositeUrl").forEach {put(it,geo.get(it))}
                })
            }
        }
    }
    private fun manualSelectorCount(selectors:JSONArray)=(0 until selectors.length()).count {index->
        val selector=selectors.getJSONObject(index)
        !selector.optBoolean("bound")&&!(selector.optBoolean("managedRule")&&selector.optJSONObject("sourceSettings")!=null)
    }
    private fun validateSelectorCount(selectors:JSONArray) {
        if(selectors.length()>MAX_PROVIDER_SELECTORS)throw ProviderLimitExceeded(ProviderLimit.SELECTORS)
        require(manualSelectorCount(selectors)<=MAX_MANUAL_SELECTORS){"В группе допускается до $MAX_MANUAL_SELECTORS геокатегорий, добавленных вручную."}
    }
    internal fun requireManualSelectorSlot(selectors:JSONArray) {
        if(selectors.length()>=MAX_PROVIDER_SELECTORS)throw ProviderLimitExceeded(ProviderLimit.SELECTORS)
        require(manualSelectorCount(selectors)<MAX_MANUAL_SELECTORS){"В группе допускается до $MAX_MANUAL_SELECTORS геокатегорий, добавленных вручную."}
    }
    private fun digest(s: String) = digest(s.toByteArray(Charsets.UTF_8))
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun root(context: Context, create: Boolean = true): File = File(context.filesDir, "mcrf-geodata").also {
        require(!java.nio.file.Files.isSymbolicLink(it.toPath()) && it.canonicalFile.parentFile == context.filesDir.canonicalFile)
        if (create && !it.isDirectory) check(it.mkdir() || it.isDirectory)
    }
    internal fun sourceName(s:JSONObject,kind:String):String {
        require(kind in setOf("geoip","geosite"))
        val namespace=if(s.has("cacheNamespace"))s.getString("cacheNamespace").also {require(it.matches(Regex("profile-[a-f0-9]{32}")))}+"-" else ""
        return namespace+digest(s.getString("${kind}Url"))+".dat"
    }
    fun file(context: Context, s: JSONObject, kind: String): File {
        require(kind in setOf("geoip", "geosite")); return File(root(context), sourceName(s,kind)).also { require(!java.nio.file.Files.isSymbolicLink(it.toPath())) }
    }
    private fun lastProfileFile(context:Context,s:JSONObject,kind:String):File? {
        if(!s.has("cacheNamespace"))return null
        val ns=s.getString("cacheNamespace");require(ns.matches(Regex("profile-[a-f0-9]{32}"))&&kind in setOf("geoip","geosite"))
        return File(root(context),"$ns-$kind-last.dat").also {require(!java.nio.file.Files.isSymbolicLink(it.toPath()))}
    }
    internal fun cachedProfileBytes(context:Context,s:JSONObject,kind:String,check:(ByteArray)->Unit):ByteArray? {
        for(candidate in listOfNotNull(file(context,s,kind),lastProfileFile(context,s,kind))) {
            if(!candidate.isFile||candidate.length() !in 1..(64L*1024*1024))continue
            val bytes=candidate.readBytes()
            try {check(bytes);return bytes}catch(e:Exception){if(e is InterruptedException||e is java.util.concurrent.CancellationException)throw e}
        }
        return null
    }
    internal fun rememberProfileBytes(context:Context,s:JSONObject,kind:String,bytes:ByteArray) {
        val file=lastProfileFile(context,s,kind)?:return
        for(suffix in listOf(".new",".bak"))require(!java.nio.file.Files.isSymbolicLink(File(file.parentFile,file.name+suffix).toPath()))
        val atomic=android.util.AtomicFile(file);val output=atomic.startWrite()
        try {output.write(bytes);atomic.finishWrite(output)}catch(e:Exception){atomic.failWrite(output);throw e}
    }
    fun status(context: Context, s: JSONObject, kind: String): String = file(context, s, kind).let { if (it.isFile) "${it.length() / 1024} КБ · ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it.lastModified()))}" else "Ещё не загружен" }
    /** Explicit Steer preparation validates this byte snapshot with its bounded
     * selective reader BEFORE publishing a DAT file. No legacy Proto.fields. */
    internal fun fetchForSteer(context:Context,s:JSONObject,kind:String,deadlineNanos:Long?=null):ByteArray {
        validate(s);require(kind in setOf("geoip","geosite"))
        return fetchBytes(context,s,kind,deadlineNanos)
    }
    private fun fetchBytes(context:Context,s:JSONObject,kind:String,deadlineNanos:Long?=null):ByteArray =
        if(deadlineNanos==null)RemoteRoutingConfig.fetch(s.getString("${kind}Url"),64*1024*1024){RemoteRoutingNetwork.open(context,it)}
        else RemoteRoutingConfig.fetchWithin(s.getString("${kind}Url"),64*1024*1024,deadlineNanos){RemoteRoutingNetwork.open(context,it)}
    /** All DAT publishers use this same nonblocking cross-process fence. It is
     * never acquired by read-only preview/capture, which must not create files. */
    internal fun <T> withSourceWriteLock(context:Context,s:JSONObject,kind:String,action:(File)->T):T {
        val requested=file(context,s,kind);val destination=requested.canonicalFile
        require(destination.parentFile==File(context.filesDir,"mcrf-geodata").canonicalFile&&destination.name==requested.name)
        for(suffix in listOf(".new",".bak"))require(!java.nio.file.Files.isSymbolicLink(File(destination.parentFile,destination.name+suffix).toPath()))
        // A changed URL still writes the SAME profile-owned last-good DAT.
        // Serialize the profile/kind, not just its current URL hash.
        val lockName=if(s.has("cacheNamespace"))s.getString("cacheNamespace")+"-$kind.lock" else destination.name+".lock"
        val lockPath=File(destination.parentFile,lockName).toPath()
        require(!java.nio.file.Files.isSymbolicLink(lockPath)&&(!java.nio.file.Files.exists(lockPath,java.nio.file.LinkOption.NOFOLLOW_LINKS)||
            java.nio.file.Files.isRegularFile(lockPath,java.nio.file.LinkOption.NOFOLLOW_LINKS)))
        java.nio.channels.FileChannel.open(lockPath,java.nio.file.StandardOpenOption.CREATE,java.nio.file.StandardOpenOption.WRITE,java.nio.file.LinkOption.NOFOLLOW_LINKS).use {channel ->
            val lease=try{channel.tryLock()}catch(_:java.nio.channels.OverlappingFileLockException){throw IllegalStateException("Геобаза уже загружается или обновляется.")}
            check(lease!=null){"Геобаза уже загружается или обновляется."}
            try{return action(destination)}finally{lease.release()}
        }
    }
    fun download(context: Context, s: JSONObject, kind: String, force: Boolean = false, activeSelectors:Set<Int>?=null,refreshDeadlineNanos:Long?=null): File {
        validate(s);val cached=file(context,s,kind)
        if(!force&&cached.isFile)return cached // preserve ordinary cached reads without creating a writer lock
        return withSourceWriteLock(context,s,kind){destination ->
        if (!force && destination.isFile) return@withSourceWriteLock destination
        val checked=if(activeSelectors==null)s else JSONObject(s.toString()).put("selectors",JSONArray(activeSelectors.map {s.getJSONArray("selectors").getJSONObject(it)}))
        val bytes=if(s.has("cacheNamespace"))GeodataRefresh.bytes(
            {fetchBytes(context,s,kind,refreshDeadlineNanos)},
            {cachedProfileBytes(context,s,kind){validateDownload(it,kind,checked)}},
            {validateDownload(it,kind,checked)}) else fetchBytes(context,s,kind,refreshDeadlineNanos).also {validateDownload(it,kind,checked)}
        val atomic = android.util.AtomicFile(destination); val output = atomic.startWrite()
        try { output.write(bytes); atomic.finishWrite(output) } catch (e: Exception) { atomic.failWrite(output); throw e }
        rememberProfileBytes(context,s,kind,bytes)
        destination
        }
    }
    /** Validate requested categories before AtomicFile touches the prior usable dataset. */
    fun validateDownload(bytes:ByteArray,kind:String,s:JSONObject) {
        require(kind in setOf("geoip","geosite"));require(bytes.isNotEmpty()&&bytes.size<=64*1024*1024)
        val source=Proto(bytes)
        val entries=source.entries().iterator()
        val first=entries.asSequence().firstOrNull {it.number==1&&it.start>=0}?:error("Файл не является geodata protobuf.")
        val fields=source.nested(first).entries()
        var hasCategory=false
        var hasValues=false
        for(field in fields){
            if(field.number==1&&field.start>=0&&field.stop>field.start)hasCategory=true
            if(field.number==2&&field.start>=0)hasValues=true
        }
        require(hasCategory&&hasValues){"В файле отсутствуют категории геоданных."}
        val selectors=s.getJSONArray("selectors")
        val codes=(0 until selectors.length()).map(selectors::getJSONObject)
            .filter {it.getString("kind")==kind}.mapTo(linkedSetOf()) {it.getString("code")}
        if(codes.isEmpty()){
            while(entries.hasNext())entries.next()
        }else {
            val dataset=GeoDataset(bytes,kind,codes)
            var remaining=MAX_COMPILED_DATA_BYTES
            codes.forEach {code->
                remaining-=dataset.compile(code).size
                require(remaining>=0){"Геосписки профиля превышают общий предел 128 МБ."}
            }
        }
    }
    /** Dependency scan only, NOT native-match admission. Logical nesting and
     * scalar rule_set use the same references as actual route construction. */
    private fun references(match:JSONObject,count:Int,geoOnly:Boolean):Set<Int> {
        val found=linkedSetOf<Int>();var nodes=0;var tagsSeen=0
        fun visit(row:JSONObject,depth:Int) {
            require(depth<=16&&++nodes<=4096){"Слишком сложная привязка геоданных."}
            if(row.has("rule_set")) {
                val raw=row.get("rule_set")
                val tags=when(raw){is String->JSONArray().put(raw);is JSONArray->raw;else->error("Неверная ссылка геоданных.")}
                require(tags.length() in 1..4096&&tagsSeen<=4096-tags.length());tagsSeen+=tags.length()
                repeat(tags.length()){i ->
                    val value=tags.get(i);require(value is String)
                    if(geoOnly||value.startsWith("mcrf-geo-")) {
                        val number=value.removePrefix("mcrf-geo-")
                        require(number!=value&&number.length in 1..4&&number.all {it in '0'..'9'}&&(number.length==1||number[0]!='0')){
                            "Неверная ссылка на геокатегорию."
                        }
                        val index=number.toInt()
                        require(index in 0 until count){"Геокатегория отсутствует в снимке геоданных."}
                        found.add(index)
                    }
                }
            }
            if(row.has("rules")) {
                require(row.optString("type")=="logical")
                val children=row.getJSONArray("rules");require(children.length() in 1..256)
                repeat(children.length()){visit(children.getJSONObject(it),depth+1)}
            }
        }
        visit(match,0);return found
    }
    /** Legacy selectors stay compatible; managed categories follow all enabled
     * user/provider references, including nested rules, not just root arrays. */
    fun neededSelectors(state:JSONObject):Set<Int> {
        val geo=value(state);val selectors=geo.getJSONArray("selectors")
        validateSelectorCount(selectors)
        require(!geo.has("providerRules")||geo.optJSONArray("providerRules")!=null)
        val referenced=hashSetOf<Int>()
        for(rules in listOfNotNull(state.getJSONArray("rules"),geo.optJSONArray("providerRules"))) {
            require(rules.length()<=MAX_PROVIDER_RULES){"Допускается до $MAX_PROVIDER_RULES списков маршрутизации."}
            repeat(rules.length()){i->val rule=rules.getJSONObject(i)
                if(rule.has("enabled"))require(rule.get("enabled") is Boolean)
                if(rule.optBoolean("enabled",true))rule.optJSONObject("nativeMatch")?.let {referenced.addAll(references(it,selectors.length(),false))}}
        }
        return (0 until selectors.length()).filter {i->val selector=selectors.getJSONObject(i)
            if(selector.has("managedRule"))require(selector.get("managedRule") is Boolean)
            !selector.optBoolean("managedRule") || i in referenced}.toSet()
    }
    internal class MissingSources(private val settings: JSONObject, private val selectors: Set<Int>, val kinds: Set<String>,private val groups:List<MissingSources>?=null) {
        fun download(context: Context, deadline: Long) {
            groups?.let {it.forEach {group->group.download(context,deadline)};return}
            for (kind in kinds) {
                val force = file(context, settings, kind).let { it.isFile && it.length() !in 1..(64L * 1024 * 1024) }
                GeoDataConfig.download(context, settings, kind, force, selectors, deadline)
            }
        }
    }

    /** Read only. A source is needed only when at least one effective selector references it. */
    internal fun missingSources(context: Context, state: JSONObject, needed: Set<Int> = neededSelectors(state)): MissingSources? {
        if(needed.isEmpty())return null
        val settings=value(state);validate(settings)
        val missing=sourceGroups(settings,needed).mapNotNull {group->missingSingle(context,JSONObject(state.toString()).put("geoData",group.settings),group.indices)}
        return if(missing.isEmpty())null else MissingSources(settings,needed,missing.flatMap {it.kinds}.toSet(),missing)
    }
    private fun missingSingle(context:Context,state:JSONObject,needed:Set<Int>):MissingSources? {
        if (needed.isEmpty()) return null
        val settings = value(state)
        validate(settings)
        val directory = root(context, create = false)
        val selectors = settings.getJSONArray("selectors")
        val kinds = needed.map { selectors.getJSONObject(it).getString("kind") }.toSet()
        val missing = kinds.filterTo(linkedSetOf()) { kind ->
            fun plausible(name: String): Boolean = File(directory, name).let {
                require(!java.nio.file.Files.isSymbolicLink(it.toPath()))
                it.isFile && it.length() in 1..(64L * 1024 * 1024)
            }
            if (plausible(sourceName(settings, kind))) false
            else if (!settings.has("cacheNamespace")) true
            else {
                val fallback = "${settings.getString("cacheNamespace")}-$kind-last.dat"
                if (!plausible(fallback)) true else {
                    val required = JSONObject(settings.toString()).put("selectors", JSONArray(needed.map(selectors::getJSONObject)))
                    cachedProfileBytes(context, settings, kind) { validateDownload(it, kind, required) } == null
                }
            }
        }
        return if (missing.isEmpty()) null else MissingSources(JSONObject(settings.toString()), needed.toSet(), missing)
    }

    /** Native .dat is never passed to sing-box; convert selected category into a source rule-set. */
    fun resolve(context: Context, state: JSONObject): Map<String, String> {
        val s = value(state); validate(s); val a = s.getJSONArray("selectors")
        val refreshDeadline=System.nanoTime()+30_000_000_000L
        val needed=neededSelectors(state)
        val groups=sourceGroups(s,needed)
        val sources=groups.map {group->group to
            download(context,group.settings,group.kind,force=group.settings.has("cacheNamespace"),activeSelectors=group.indices,refreshDeadlineNanos=refreshDeadline.takeIf {group.settings.has("cacheNamespace")})}
        val resolved=ImportedRuleProviders.resolve(context,s,refreshDeadline).toMutableMap()
        var remaining=MAX_COMPILED_DATA_BYTES
        for((group,source) in sources){
            // Snapshot and compiled publication share the DAT publisher's cross-process fence.
            // Modification time alone can alias two downloads and overwrite a runtime asset.
            withSourceWriteLock(context,group.settings,group.kind) { destination ->
                require(destination==source.canonicalFile&&destination.length() in 1..(64L*1024*1024))
                val bytes=destination.readBytes()
                val sourceHash=digest(bytes)
                val dataset=GeoDataset(bytes,group.kind,group.indices.mapTo(linkedSetOf()){a.getJSONObject(it).getString("code")})
                for(i in group.indices){
                    val selector=a.getJSONObject(i)
                    val compiled=dataset.compile(selector.getString("code"))
                    remaining-=compiled.size
                    require(remaining>=0){"Геосписки профиля превышают общий предел 128 МБ."}
                    val target=File(root(context),"${digest(source.name+sourceHash+selector.toString())}.json")
                    require(!java.nio.file.Files.isSymbolicLink(target.toPath()))
                    for(suffix in listOf(".new",".bak"))require(!java.nio.file.Files.isSymbolicLink(File(target.parentFile,target.name+suffix).toPath()))
                    val atomic=android.util.AtomicFile(target);val out=atomic.startWrite()
                    try {out.write(compiled);atomic.finishWrite(out)} catch(e:Exception){atomic.failWrite(out);throw e}
                    resolved["geo-$i"]=target.absolutePath
                }
            }
        }
        return resolved
    }
    fun attach(config: JSONObject, state: JSONObject, paths: Map<String, String>, proxy: String, direct: String) {
        val a = value(state).getJSONArray("selectors"); ImportedRuleProviders.attach(config,value(state),paths);if (a.length() == 0) return
        val route = config.getJSONObject("route"); val sets = route.optJSONArray("rule_set") ?: JSONArray().also { route.put("rule_set", it) }
        val usedTags=(0 until sets.length()).mapTo(hashSetOf()) {sets.getJSONObject(it).optString("tag")}
        val added = JSONArray()
        val needed=neededSelectors(state)
        repeat(a.length()) { i ->
            if(i !in needed)return@repeat
            val r = a.getJSONObject(i); val tag = "mcrf-geo-$i"
            require(usedTags.add(tag)) { "Тег геоданных занят профилем." }
            sets.put(JSONObject().put("type", "local").put("format", "source").put("tag", tag).put("path", paths["geo-$i"] ?: error("Сначала подготовь геоданные.")))
            if(!r.optBoolean("bound")&&!r.optBoolean("managedRule"))added.put(JSONObject().put("rule_set", JSONArray().put(tag)).put("action", if (r.getString("target") == "block") "reject" else "route").apply { if (r.getString("target") != "block") put("outbound", if (r.getString("target") == "direct") direct else proxy) })
        }
        // User lists are higher priority. Geodata sits before the final country fallback/catch-all.
        val old = route.getJSONArray("rules"); val rules = JSONArray(); var inserted = false
        repeat(old.length()) { val r = old.getJSONObject(it)
            if (!inserted && (r.optBoolean("invert") || (r.optString("action") == "reject" && r.length() == 1))) { repeat(added.length()) { j -> rules.put(added.getJSONObject(j)) }; inserted = true }; rules.put(r)
        }
        if (!inserted) repeat(added.length()) { rules.put(added.getJSONObject(it)) }; route.put("rules", rules)
    }
    private data class Field(val number:Int,val integer:Long=0,val bytes:ByteArray?=null)
    private data class ProtoEntry(val number:Int,val integer:Long=0,val start:Int=-1,val stop:Int=-1)
    private class Proto(private val data:ByteArray,private var p:Int=0,private val limit:Int=data.size) {
        private fun variable(): Long { var v = 0L; for (shift in 0..63 step 7) { require(p < limit); val b = data[p++].toInt() and 255; if (shift == 63) require(b <= 1); v = v or ((b and 127).toLong() shl shift); if (b < 128) return v }; error("Некорректный protobuf") }
        fun entries():Sequence<ProtoEntry> = sequence {while(p<limit){
            val key=variable()
            val field=key ushr 3
            require(field in 1L..0x1fff_ffffL)
            val number=field.toInt()
            when ((key and 7).toInt()) {
                0 -> yield(ProtoEntry(number,variable()))
                2 -> {val n=variable();require(n in 0..(limit-p).toLong());val start=p;p+=n.toInt();yield(ProtoEntry(number,start=start,stop=p))}
                1 -> { require(p + 8 <= limit); p += 8 }
                5 -> { require(p + 4 <= limit); p += 4 }
                else -> error("Неподдерживаемый protobuf")
            }
        }}
        fun nested(entry:ProtoEntry):Proto {
            require(entry.start>=0){"Некорректная запись геоданных."}
            return Proto(data,entry.start,entry.stop)
        }
        fun fields(maximum:Int=MAX_CATEGORY_FIELDS):List<Field> = buildList {
            for(entry in entries()){
                require(size<maximum){"В геокатегории слишком много записей."}
                add(Field(entry.number,entry.integer,if(entry.start>=0)data.copyOfRange(entry.start,entry.stop)else null))
            }
        }
        fun category():String?=entries().firstOrNull {it.number==1}?.let {entry->
            if(entry.start>=0&&entry.stop-entry.start in 1..64)String(data,entry.start,entry.stop-entry.start,Charsets.UTF_8).lowercase(java.util.Locale.ROOT)else null
        }
    }
    private class GeoDataset(private val bytes:ByteArray,private val kind:String,codes:Set<String>) {
        private val categories=hashMapOf<String,ProtoEntry>()
        init {
            require(codes.isNotEmpty()&&codes.size<=MAX_PROVIDER_SELECTORS&&bytes.size<=64*1024*1024)
            require(codes.all {org.mcrf.steerprep.GeoSiteSelector.valid(kind,it)})
            val wanted=codes.mapTo(hashSetOf()){org.mcrf.steerprep.GeoSiteSelector.base(it).lowercase(java.util.Locale.ROOT)}
            if(kind=="geosite"&&"ru" in wanted)wanted.add("category-ru")
            val root=Proto(bytes)
            var count=0
            for(entry in root.entries())if(entry.number==1){
                require(++count<=16384){"В файле слишком много геокатегорий."}
                val name=root.nested(entry).category()
                if(name!=null&&name in wanted)categories.putIfAbsent(name,entry)
            }
        }
        fun convert(code:String):JSONObject {
            val base=org.mcrf.steerprep.GeoSiteSelector.base(code).lowercase(java.util.Locale.ROOT)
            // Prefer a real ru entry in custom databases; alias only if it is absent.
            val category=categories[base]?:if(kind=="geosite"&&base=="ru")categories["category-ru"]else null
            return convertCategory(Proto(bytes).nested(category?:error("Категория $kind:$code отсутствует в файле.")).fields(),kind,code)
        }
        fun compile(code:String):ByteArray=convert(code).toString().toByteArray(Charsets.UTF_8)
    }
    fun convert(bytes:ByteArray,kind:String,code:String):JSONObject=GeoDataset(bytes,kind,setOf(code)).convert(code)

    private fun convertCategory(selected:List<Field>,kind:String,code:String):JSONObject {
        val attributes=org.mcrf.steerprep.GeoSiteSelector.attributes(code)
        val rules = JSONArray()
        if (kind == "geoip") {
            val cidrs = JSONArray()
            selected.filter { it.number == 2 }.forEach { val fields = Proto(it.bytes ?: error("Нет CIDR")).fields(); val ip = fields.first { f -> f.number == 1 }.bytes ?: error("Нет IP"); val bits = fields.firstOrNull { f -> f.number == 2 }?.integer ?: 0
                require(ip.size in setOf(4, 16) && bits in 0..(ip.size * 8).toLong()); cidrs.put("${InetAddress.getByAddress(ip).hostAddress}/$bits") }
            require(cidrs.length() > 0); rules.put(JSONObject().put("ip_cidr", cidrs).apply { if (selected.any { it.number == 3 && it.integer != 0L }) put("invert", true) })
        } else {
            val groups = linkedMapOf("domain_keyword" to JSONArray(), "domain_regex" to JSONArray(), "domain_suffix" to JSONArray(), "domain" to JSONArray())
            selected.filter { it.number == 2 }.forEach { val fields = Proto(it.bytes ?: error("Нет домена")).fields(); val type = fields.firstOrNull { f -> f.number == 1 }?.integer?.toInt() ?: 0; val domain = fields.first { f -> f.number == 2 }.bytes?.toString(Charsets.UTF_8) ?: error("Нет домена")
                val keys=fields.filter {it.number==3}.map {attribute->Proto(requireNotNull(attribute.bytes)).fields().first {it.number==1}.bytes!!.toString(Charsets.UTF_8).lowercase(java.util.Locale.ROOT)}.toSet()
                if(!keys.containsAll(attributes))return@forEach
                require(type in 0..3 && domain.isNotEmpty()); groups.getValue(groups.keys.elementAt(type)).put(domain) }
            val match = JSONObject(); groups.forEach { (key, values) -> if (values.length() > 0) match.put(key, values) }; if(match.length()>0)rules.put(match)
        }
        return JSONObject().put("version", 3).put("rules", rules)
    }
}
