package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class VkRelayAccount(private val store: VkRelayPersistence,
                     private val callRequest: ((String) -> JSONObject)?=null,
                     private val pause: (Long) -> Unit = { Thread.sleep(it) }) {
    internal enum class Status { SIGNED_OUT, LINKED, SIGN_IN_REQUIRED }
    fun linked() = store.get("vk").optString("token").isNotBlank()
    internal fun status(): Status {
        val session = store.get("vk")
        return when {
            session.optString("token").isBlank() -> Status.SIGNED_OUT
            session.optBoolean("browserLoginRequired") || browserExpired(session) -> Status.SIGN_IN_REQUIRED
            usableToken(session) != null || browserBound(session) -> Status.LINKED
            else -> Status.SIGN_IN_REQUIRED
        }
    }
    /** Runtime-only access to the existing encrypted login. Never persist in a server profile. */
    internal fun runtimeToken(): String = checkNotNull(usableToken(store.get("vk"))) {
        "Откройте VK Turn и подтвердите вход VK."
    }
    internal fun callSessionOwner(): String? {
        val session = store.get("vk")
        return session.optString("user").takeIf {
            Regex("[1-9][0-9]{0,31}").matches(it) && (usableToken(session)!=null || browserBound(session))
        }
    }
    private fun browserBound(session:JSONObject)=session.optString("token").isNotBlank() &&
        Regex("[1-9][0-9]{0,31}").matches(session.optString("user")) &&
        Regex("[0-9a-f]{64}").matches(session.optString("browserSessionProof")) && !browserExpired(session)
    private fun browserExpired(session:JSONObject)=session.has("browserSessionProof")&&session.optLong("browserExpires")>0&&session.optLong("browserExpires")<=System.currentTimeMillis()
    internal fun browserSessionAllowed()=callSessionOwner()!=null&&store.get("vk").let {!it.optBoolean("browserLoginRequired")&&!browserExpired(it)}
    internal fun browserSessionProof()=store.get("vk").optString("browserSessionProof").takeIf {it.isNotEmpty()}
    internal fun browserSessionExpires()=store.get("vk").optLong("browserExpires")
    internal fun confirmBrowserSession(owner:String,proof:String) {
        store.update("vk") {session->
            check(session.optString("user")==owner&&session.optString("browserSessionProof")==proof&&!browserExpired(session)) {"Подтвердите аккаунт VK"}
            session.remove("browserLoginRequired")
        }
    }
    internal fun requireBrowserLogin(owner:String) {
        store.update("vk") {session->if(session.optString("user")==owner)session.put("browserLoginRequired",true)}
    }

    internal fun callEntryMode()=VkCallEntryPolicy.read(store.get("vkSettings"))
    internal fun setCallEntryMode(mode:String) {
        require(mode in VkCallEntryPolicy.choices)
        store.update("vkSettings") {it.put(VkCallEntryPolicy.KEY,mode)}
    }
    internal fun effectiveProfile(source:JSONObject)=VkCallEntryPolicy.effective(source,callEntryMode())

    internal fun defaultExistingCallAccount():Boolean =
        store.get("vkSettings").opt("existingCallAccount") as? Boolean ?: linked()

    internal fun setDefaultExistingCallAccount(enabled:Boolean) =
        store.update("vkSettings") { it.put("existingCallAccount",enabled) }

    internal fun joinsExistingCall(profile:JSONObject)=existingCallMode(profile)==true

    internal fun existingCallMode(profile:JSONObject):Boolean? {
        when(callEntryMode()) {
            VkCallEntryPolicy.TEAMS->return false
            VkCallEntryPolicy.ACCOUNT->return true.takeIf {callConsentKey(profile)!=null}
        }
        return serverExistingCallMode(profile)
    }

    internal fun serverExistingCallMode(profile:JSONObject):Boolean? {
        if(VkTeamsProfile.uses(profile))return false
        if(profile.opt(VkRelayRuntime.EXPLICIT_GUEST)==true)return false
        val key=callConsentKey(profile) ?: return null
        val choice=store.get(AndroidDeployBackupSettings.VK_CALL_CONSENT).opt(key) as? Boolean
        if(choice!=null)return choice
        return store.get("vkSettings").opt("existingCallAccount") as? Boolean ?: true.takeIf {linked()}
    }

    internal fun setExistingCallConsent(profile: JSONObject, enabled: Boolean) {
        val key = requireNotNull(callConsentKey(profile)) { "Добавьте ссылку на существующий звонок VK." }
        store.update(AndroidDeployBackupSettings.VK_CALL_CONSENT) { settings ->
            settings.put(key,enabled)
        }
    }

    internal fun grantExistingCalls(profiles:List<JSONObject>) {
        val keys=profiles.map {requireNotNull(callConsentKey(it)) {"Подключение больше не поддерживает вход VK."}}
        store.update(AndroidDeployBackupSettings.VK_CALL_CONSENT) {settings->keys.forEach {settings.put(it,true)}}
    }

    private fun callConsentKey(profile: JSONObject): String? {
        val kind = profile.optString("type")
        if (VkCallTurnWire.capability(kind) == null) return null
        if (profile.optString("vk_hash_mode") == "auto_js" || profile.optString("vk_anon_path") == "auto_js") return null
        val hashes = VkHashPool.unique(SwgProfile.callFields(profile)).map(VkHashPool::key)
        if (hashes.isEmpty()) return null
        val identity = org.json.JSONArray(listOf(kind, profile.optString("name"), profile.optString("server"), profile.optInt("server_port"),
            profile.optString("mode", "wg"), profile.optInt("raw_port", 56003),
            profile.optString("password"), hashes.sorted())).toString()
        return java.security.MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    private fun usableToken(session: JSONObject): String? {
        val token=session.optString("token")
        return token.takeIf { it.isNotBlank() && it.length<=8192 && it.none(Char::isISOControl) &&
            Regex("[1-9][0-9]{0,31}").matches(session.optString("user")) &&
            session.optLong("expires")>System.currentTimeMillis()+60_000
        }
    }
    fun defaultSource() = runCatching { VkRelayProtocol.HashSource.valueOf(store.get("vkSettings").optString("source","MANUAL")) }.getOrDefault(VkRelayProtocol.HashSource.MANUAL)
    fun setDefaultSource(source: VkRelayProtocol.HashSource) = store.update("vkSettings") { it.put("source",source.name) }
    fun defaultCount() = store.get("vkSettings").optInt("callCount",6)
    fun setDefaultCount(count: Int) { VkRelayProtocol.count(count,"qwdtt");if(defaultCount()==count)return;store.update("vkSettings") { it.put("callCount",count) } }
    fun manualDefaults(): List<String> = store.get("vkSettings").optJSONArray("manual")?.let { a -> (0 until a.length()).map(a::getString) } ?: emptyList()
    fun supplementAll()=store.get("vkSettings").optBoolean("manualSupplementAll",false)
    fun setSupplementAll(enabled:Boolean)=store.update("vkSettings"){it.put("manualSupplementAll",enabled)}
    internal fun turnSubnets()=VkTurnSubnets.read(store.get("vkSettings"))
    internal fun setTurnSubnets(selection:VkTurnSubnets.Selection)=store.update("vkSettings") {settings->
        val next=VkTurnSubnets.write(settings,selection)
        for(key in listOf(VkTurnSubnets.SELECTED,VkTurnSubnets.IP_LIMIT,VkTurnSubnets.CUSTOM_IPS)) {
            if(next.has(key))settings.put(key,next.get(key))else settings.remove(key)
        }
    }
    internal fun withTurnSubnets(profile:JSONObject)=VkTurnSubnets.apply(profile,store.get("vkSettings"))
    data class ManualGeneration(val group:String,val calls:List<String>,val requested:Int,val problem:String?=null)
    /** Persist each successful provider reply in the existing owner-bound store.
     * A partial result is recoverable after closing the editor or API failure. */
    fun generatedManual(count:Int,cancelled:()->Boolean={false}):ManualGeneration {
        val id="manual:"+java.util.UUID.randomUUID().toString()
        return try {ManualGeneration(id,callsFor(id,"qwdtt",count,cancelled),count)}
        catch(error:Exception) {
            val partial=pendingManual().firstOrNull {it.group==id}
            if(partial==null){
                acknowledgeManual(listOf(id))
                throw IllegalArgumentException(error.message?:"Не удалось создать звонки VK",error)
            }
            partial.copy(problem=error.message?:"Создание остановлено")
        }
    }
    fun pendingManual():List<ManualGeneration> {
        val owner=store.get("vk").optString("user")
        if(owner.isEmpty())return emptyList()
        val groups=store.get("vkCallGroups")
        return groups.keys().asSequence().filter {it.startsWith("manual:")}.mapNotNull {id->
            val group=groups.optJSONObject(id)?:return@mapNotNull null
            if(group.optString("owner")!=owner||group.optString("kind")!="qwdtt")return@mapNotNull null
            val calls=group.optJSONArray("hashes")?:return@mapNotNull null
            if(calls.length()==0)return@mapNotNull null
            ManualGeneration(id,(0 until calls.length()).map(calls::getString),group.optInt("count",calls.length()))
        }.toList()
    }
    /** Only acknowledge delivery after the receiving editor accepted the list. */
    fun acknowledgeManual(groups:List<String>) {
        val owner=store.get("vk").optString("user")
        store.update("vkCallGroups") {saved->groups.forEach {id->
            if(id.startsWith("manual:")&&saved.optJSONObject(id)?.optString("owner")==owner)saved.remove(id)
        }}
    }
    /** Explicitly generated calls remain in the manual library even if the
     * receiving server editor is subsequently closed without saving. */
    fun preserveGenerated(calls:List<String>) {
        store.update("vkSettings") {settings->
            val old=settings.optJSONArray("manual")
            val existing=if(old==null)emptyList()else(0 until old.length()).map(old::getString)
            settings.put("manual",JSONArray(VkRelayProtocol.calls(VkHashPool.append(existing,calls),"qwdtt")))
        }
    }
    fun setManualDefaults(calls: List<String>) {
        val values = if(calls.isEmpty()) emptyList() else VkRelayProtocol.calls(calls,"qwdtt")
        store.update("vkSettings") { it.put("manual",JSONArray(values)) }
    }
    fun link(auth: VkRelayProtocol.Authorization, enableExistingCallDefault:Boolean=true,browserProof:String?=null,browserExpires:Long=0) {
        require(browserProof==null||Regex("[0-9a-f]{64}").matches(browserProof))
        require(browserExpires>=0&&(browserProof!=null||browserExpires==0L))
        val priorDefault=defaultExistingCallAccount()
        require(auth.token.isNotBlank() && auth.token.length<=8192 && auth.token.none { it.isISOControl() })
        require(Regex("[1-9][0-9]{0,31}").matches(auth.user)) { "VK не подтвердил идентификатор аккаунта" }
        // Save the consent boundary before a new token can make the legacy implicit default true.
        store.update("vkSettings") { if(!it.has("existingCallAccount"))it.put("existingCallAccount",enableExistingCallDefault||priorDefault) }
        store.update("vk") { s ->
            if(s.optString("user") != auth.user) {
                s.remove("hashes")
                s.remove("retryAfter")
            }
            s.put("token",auth.token).put("user",auth.user).put("expires",if(auth.expiresIn == 0L) Long.MAX_VALUE else System.currentTimeMillis()+auth.expiresIn.coerceAtMost(31_536_000)*1000)
            s.remove("browserSessionProof");s.remove("browserLoginRequired");s.remove("browserExpires")
            if(browserProof!=null)s.put("browserSessionProof",browserProof).put("browserExpires",browserExpires)
        }
    }
    fun unlink() { store.remove("vk");setDefaultSource(VkRelayProtocol.HashSource.MANUAL) }
    /** Manual input always wins and never performs a VK request. Six remains the legacy default. */
    fun resolve(manual: List<String>, automatic: Boolean, kind: String, cancelled: () -> Boolean = { false }): List<String> {
        return resolveFor("legacy-runtime",manual,automatic,kind,cancelled)
    }
    fun resolveFor(groupId: String,manual: List<String>,automatic: Boolean,kind: String,cancelled: () -> Boolean={false}): List<String> {
        return resolveCountFor(groupId,manual,automatic,kind,6,cancelled)
    }
    fun resolveCountFor(groupId: String,manual: List<String>,automatic: Boolean,kind: String,count: Int,cancelled: () -> Boolean={false}): List<String> {
        if(manual.isNotEmpty()) return VkRelayProtocol.calls(manual,kind)
        if(!automatic) return VkRelayProtocol.calls(manualDefaults(),kind)
        return callsFor(groupId,kind,count,cancelled)
    }
    /** Compatibility entry point; deployment and runtime MUST use their explicit operation/connection scope. */
    fun sixCalls(kind: String, cancelled: () -> Boolean = { false }): List<String> = sixCallsFor("legacy-runtime",kind,cancelled)
    /** Probe-process path: getters only. Never authorize, refresh, create calls or change any section. */
    fun cachedSixFor(groupId: String,kind: String): List<String> = cachedFor(groupId,kind,6)
    fun cachedFor(groupId: String,kind: String,count: Int): List<String> {
        VkRelayProtocol.count(count,kind)
        require(Regex("[A-Za-z0-9_.:-]{1,128}").matches(groupId)) { "Некорректный идентификатор группы звонков" }
        require(kind=="qwdtt") { "Автоматическая проверка поддерживает только сохранённую группу QWDTT" }
        val session=store.get("vk")
        check(session.optString("token").isNotBlank() && Regex("[1-9][0-9]{0,31}").matches(session.optString("user"))) { "Сначала включите подключение и привяжите VK; фоновая проверка не создаёт звонки" }
        val group=store.get("vkCallGroups").optJSONObject(groupId)
            ?: error("Сначала включите подключение, чтобы создать его звонки; фоновая проверка не создаёт звонки")
        check(group.optString("owner")==session.optString("user") && group.optString("kind")==kind) { "Сохранённая группа относится к другому аккаунту или протоколу; сначала включите подключение" }
        val a=group.optJSONArray("hashes")
        check(a!=null && a.length()==count && group.optInt("count",6)==count) { "Сначала включите подключение и завершите создание выбранного числа звонков; фоновая проверка не дополняет группу" }
        val calls=VkRelayProtocol.calls((0 until count).map(a::getString),kind)
        val latest=store.get("vk")
        check(latest.optString("token")==session.optString("token") && latest.optString("user")==session.optString("user")) { "Аккаунт VK изменился во время проверки; повторите после подключения" }
        return calls
    }
    fun sixCallsFor(groupId: String,kind: String,cancelled: () -> Boolean={false}): List<String> = callsFor(groupId,kind,6,cancelled)
    fun callsFor(groupId: String,kind: String,count: Int,cancelled: () -> Boolean={false}): List<String> = synchronized(groupLock) {
        VkRelayProtocol.count(count,kind)
        require(Regex("[A-Za-z0-9_.:-]{1,128}").matches(groupId)) { "Некорректный идентификатор группы звонков" }
        require(kind in listOf("qwdtt","wdtt","csqtt"))
        val session=store.get("vk"); val token=session.optString("token")
        check(token.isNotBlank()) { "Откройте VK и подтвердите вход" }
        check(Regex("[1-9][0-9]{0,31}").matches(session.optString("user"))) { "Перепривяжите VK: аккаунт не подтвердил идентификатор владельца звонков" }
        val groups=store.get("vkCallGroups")
        val group=groups.optJSONObject(groupId)
        if(group!=null) check(group.optString("owner")==session.optString("user") && group.optString("kind")==kind) { "Группа звонков относится к другому аккаунту или протоколу; создайте новый деплой" }
        if(group!=null) check(group.optInt("count",6)==count) { "Количество звонков изменилось; создайте новую группу" }
        val cached=group?.optJSONArray("hashes") ?: JSONArray()
        if(cached.length()==count) {
            val calls=VkRelayProtocol.calls((0 until count).map(cached::getString),kind)
            check(!cancelled() && !Thread.currentThread().isInterrupted) { "Подготовка звонков остановлена" }
            val latest=store.get("vk")
            check(latest.optString("token")==token && latest.optString("user")==session.optString("user")) {
                "Аккаунт VK изменился во время подготовки звонков. Подключитесь снова."
            }
            return@synchronized calls
        }
        check(session.optLong("expires") > System.currentTimeMillis()+60_000) { "Откройте VK и подтвердите вход" }
        check(session.optLong("retryAfter") <= System.currentTimeMillis()) { "VK ограничил запросы; используйте ручные ссылки или повторите позже" }
        check(!cancelled() && !Thread.currentThread().isInterrupted) { "Создание звонков остановлено" }
        if(group==null) {
            require(groups.length()<256) { "Достигнут лимит сохранённых групп звонков" }
            store.update("vkCallGroups") { it.put(groupId,JSONObject().put("owner",session.optString("user")).put("kind",kind).put("count",count).put("createdAt",System.currentTimeMillis()).put("hashes",JSONArray())) }
        }
        val hashes=(0 until cached.length()).map(cached::getString).toMutableList()
        fun checkRequestSession() {
            val latest=store.get("vk")
            check(latest.optString("token")==token&&latest.optString("user")==session.optString("user")) {"Аккаунт VK изменился; создание звонков остановлено"}
            check(latest.optLong("expires")>System.currentTimeMillis()+60_000) {"Откройте VK и подтвердите вход"}
            check(latest.optLong("retryAfter")<=System.currentTimeMillis()) {"VK ограничил запросы; используйте ручные ссылки или повторите позже"}
        }
        while(hashes.size < count) {
            check(!cancelled() && !Thread.currentThread().isInterrupted) { "Создание звонков остановлено" }
            if(hashes.isNotEmpty()) pause(2000)
            check(!cancelled() && !Thread.currentThread().isInterrupted) { "Создание звонков остановлено" }
            checkRequestSession()
            val first=callRequest?.invoke(token) ?: request(token)
            val json=if(callRequest==null)VkApiChallenge.continueOnce(first,{challenge->
                store.verifyCaptcha(challenge.url,cancelled)
            }) {fields->
                check(!cancelled()&&!Thread.currentThread().isInterrupted) {"Создание звонков остановлено"}
                checkRequestSession()
                request(token,fields)
            }else first
            json.optJSONObject("error")?.let { error ->
                val code=error.optInt("error_code")
                store.update("vk") { latest -> if(latest.optString("token")==token) {
                    if(code in listOf(4,5,27,28)) latest.put("expires",0)
                    if(code in listOf(6,9,14,29)) latest.put("retryAfter",System.currentTimeMillis()+3_600_000)
                } }
                throw IllegalStateException("VK не создал звонок: код $code. Запрос не повторялся")
            }
            val response=json.optJSONObject("response") ?: error("VK не вернул звонок")
            val hash=VkRelayProtocol.hash(response.optString("join_link"),kind)
            check(hash !in hashes) { "VK вернул повторный звонок; создание остановлено" };hashes.add(hash)
            val otherGroups=store.get("vkCallGroups")
            check(otherGroups.keys().asSequence().filter { it!=groupId }.none { id ->
                val a=otherGroups.getJSONObject(id).getJSONArray("hashes");(0 until a.length()).any { a.getString(it)==hash }
            }) { "VK вернул звонок другой группы; создание остановлено без повторного запроса" }
            store.update("vkCallGroups") { latest ->
                val latestSession=store.get("vk")
                check(latestSession.optString("token")==token&&latestSession.optString("user")==session.optString("user")) { "Аккаунт VK изменился во время создания звонков" }
                val current=latest.getJSONObject(groupId)
                check(current.optString("owner")==session.optString("user")) { "Аккаунт группы звонков изменился" }
                current.put("hashes",JSONArray(hashes))
            }
        }
        // CSQTT/WDTT compatibility is validated, never substitute ok_join_link/call_id lifecycle.
        VkRelayProtocol.calls(hashes.take(count),kind)
    }
    private fun request(token: String,continuation:Map<String,String> = emptyMap()): JSONObject {
        val connection=URL("https://api.vk.ru/method/calls.start").openConnection() as HttpURLConnection
        connection.requestMethod="POST";connection.connectTimeout=15000;connection.readTimeout=20000;connection.instanceFollowRedirects=false;connection.doOutput=true
        connection.setRequestProperty("Content-Type","application/x-www-form-urlencoded")
        try {
            val fields=mapOf("access_token" to token,"v" to "5.199")+continuation
            val body=fields.entries.joinToString("&"){URLEncoder.encode(it.key,"UTF-8")+"="+URLEncoder.encode(it.value,"UTF-8")}
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            check(connection.responseCode==200) { "VK: HTTP ${connection.responseCode}; запрос не повторялся" }
            val bytes=connection.inputStream.use { input ->
                val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
                while(true) { val n=input.read(buffer);if(n<0) break;check(out.size()+n<=1_048_576);out.write(buffer,0,n) };out.toByteArray()
            }
            return JSONObject(String(bytes,Charsets.UTF_8))
        } finally { connection.disconnect() }
    }
    companion object { private val groupLock=Any() }
}

