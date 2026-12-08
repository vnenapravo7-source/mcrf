package org.mcrf.client

import org.json.JSONObject
import org.json.JSONArray

/** Coordinator calls these before SwgProfile validates the effective runtime copy. */
object VkRelayRuntime {
    internal const val EXPLICIT_GUEST = "vk_explicit_guest"

    internal fun copyGuestChoice(source:JSONObject, target:JSONObject, guestCompatible:Boolean) {
        if(!source.has(EXPLICIT_GUEST))return
        require(source.get(EXPLICIT_GUEST)==true && guestCompatible) { "Некорректный выбор анонимного входа VK." }
        target.put(EXPLICIT_GUEST,true)
    }

    fun defaultsForNewQwdtt(raw: JSONObject,account: VkRelayAccount): JSONObject {
        val out=JSONObject(raw.toString())
        if(out.optString("type")!="qwdtt" || out.has("hash_source")) return out
        val existing=values(out)
        if(existing.isNotEmpty()) return out.put("hash_source","manual")
        out.put("hash_source","manual")
        if(account.supplementAll())out.put("hashes",JSONArray(account.manualDefaults().map { VkRelayProtocol.hash(it) }))
        return out
    }
    fun withManualSupplements(source:JSONObject,account:VkRelayAccount):JSONObject {
        val raw=account.effectiveProfile(source)
        if(VkTeamsProfile.uses(raw))return VkTeamsProfile.runtime(raw)
        if(account.existingCallMode(raw)!=null)return JSONObject(raw.toString())
        // Subnet selection is independent of the manual supplement checkbox.
        // The helper only handles modern CSQTT and preserves explicit server IPs.
        val out=if(Csqtt25Profile.isProfile(raw))account.withTurnSubnets(raw)else JSONObject(raw.toString())
        if(out.optString("type") !in SwgProfile.TYPES||!account.supplementAll())return out
        // These modes own paired account credentials/calls inside the native
        // client; arbitrary guest hashes cannot be mixed into that session.
        if(out.optString("vk_anon_path")=="auto_js"||out.optString("vk_hash_mode")=="auto_js")return out
        return out.put("hashes",JSONArray(VkHashPool.append(values(out),account.manualDefaults()).map {VkHashPool.key(it)}))
    }
    /** Saved profile is never mutated. Manual fields have precedence even if hash_source=auto. */
    fun prepare(raw: JSONObject,account: VkRelayAccount,cancelled: () -> Boolean={ false }): JSONObject {
        return prepareForConnection(connectionGroup(raw),raw,account,cancelled)
    }
    private fun connectionGroup(raw: JSONObject): String {
        val fields=listOf("type","id","name","server","server_port","password","device_id") + if(raw.optInt("vk_call_count",6)!=6) listOf("vk_call_count") else emptyList()
        val identity=fields.joinToString("|") { k -> raw.optString(k).let { "${it.length}:$it" } }
        val digest=java.security.MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
        return "runtime:$digest"
    }
    fun prepareForProbe(raw: JSONObject,account: VkRelayAccount,cancelled: () -> Boolean={false}): JSONObject =
        prepareForProbeConnection(connectionGroup(raw),raw,account,cancelled)
    /** Manual hashes work without any account read. Auto requires an already-complete owner-bound group. */
    fun prepareForProbeConnection(connectionId: String,raw: JSONObject,account: VkRelayAccount,cancelled: () -> Boolean={false}): JSONObject {
        check(!cancelled() && !Thread.currentThread().isInterrupted) { "Проверка остановлена" }
        val out=account.effectiveProfile(raw);val type=out.optString("type")
        if(type !in listOf("qwdtt","wdtt","csqtt")) return out
        if(VkTeamsProfile.uses(out))throw IllegalArgumentException("VK Teams создаёт гостя при подключении; фоновая проверка недоступна.")
        if(out.opt(EXPLICIT_GUEST)==true)return ConnectionEdits.anonymousVkCarrier(out)
        require(type!="csqtt"||out.optString("vk_anon_path")!="auto_js") {"Авто VK создаёт звонки только при подключении; фоновая проверка аккаунт не использует."}
        val manual=VkHashPool.unique(values(out))
        if(manual.isNotEmpty()) { out.put("hashes",JSONArray(manual.map { VkRelayProtocol.hash(it,type) })).put("hash_source","manual");return out }
        require(type=="qwdtt" && out.optString("hash_source")=="auto") { "Для проверки нужны ручные хеши или ранее созданная группа QWDTT" }
        val calls=account.cachedFor(connectionId,type,out.optInt("vk_call_count",6))
        check(!cancelled() && !Thread.currentThread().isInterrupted) { "Проверка остановлена" }
        return out.put("hashes",JSONArray(calls.map { VkRelayProtocol.hash(it,type) })).put("hash_source","manual")
    }
    fun prepareForConnection(connectionId: String,raw: JSONObject,account: VkRelayAccount,cancelled: () -> Boolean={false}): JSONObject {
        val out=account.effectiveProfile(raw);val type=out.optString("type")
        if(type !in listOf("qwdtt","wdtt","csqtt")) return out
        if(VkTeamsProfile.uses(out))return VkTeamsProfile.runtime(out)
        val existingCallMode=account.existingCallMode(out)
        if(existingCallMode==false) {
            check(!cancelled() && !Thread.currentThread().isInterrupted) { "Подключение остановлено" }
            return ConnectionEdits.anonymousVkCarrier(out)
        }
        if(existingCallMode==true)out.remove(EXPLICIT_GUEST)
        if(type=="csqtt"&&out.optString("vk_anon_path")=="auto_js") {
            check(!cancelled()&&!Thread.currentThread().isInterrupted) {"Подключение остановлено"}
            return out.put("vk_runtime_token",account.runtimeToken())
        }
        val manual=VkHashPool.unique(values(out))
        if(manual.isNotEmpty()) { out.put("hashes",JSONArray(manual.map { VkRelayProtocol.hash(it,type) }));out.put("hash_source","manual");return out }
        require(type=="qwdtt" && out.optString("hash_source")=="auto") { "Для подключения нужны ручные хеши звонков" }
        val calls=account.resolveCountFor(connectionId,emptyList(),true,type,out.optInt("vk_call_count",6),cancelled)
        out.put("hashes",JSONArray(calls.map { VkRelayProtocol.hash(it,type) })).put("hash_source","manual")
        return out
    }
    private fun values(raw: JSONObject): List<String> = SwgProfile.callFields(raw)
}
