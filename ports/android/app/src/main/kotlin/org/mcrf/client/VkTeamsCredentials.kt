package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** VK Teams guest → session → OK Calls token → anonymous session → TURN.
 * Protocol reference: SpaceNeuroX/proxy-turn-vk-android go_client/creds_teams.go (GPL-3.0).
 * Secrets stay in this session's memory. No account cookies, redirects or response logging.
 */
internal class VkTeamsCredentials(private val running: () -> Boolean,
    private val request: ((String, String, String, Map<String, String>) -> JSONObject)? = null,
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }) : AutoCloseable {
    private val connections = mutableSetOf<HttpURLConnection>()
    @Volatile private var closed = false
    private fun checkRunning() { if (closed || !running() || Thread.currentThread().isInterrupted) throw IOException("VK Teams: подключение остановлено") }

    private val usedKeys=mutableSetOf<String>()
    fun mint(cacheKey: String? = null): JSONObject {
        while (!gate.tryAcquire(200, TimeUnit.MILLISECONDS)) checkRunning()
        try {
            checkRunning()
            if(cacheKey!=null && usedKeys.add(cacheKey)) synchronized(cache) {
                cache[cacheKey]?.takeIf { it.until > System.nanoTime() }?.let { return JSONObject(it.value) }
            }
            lastGuestAt?.let { previous ->
                while(System.nanoTime()-previous<TimeUnit.SECONDS.toNanos(1)) {
                    checkRunning();Thread.sleep(100)
                }
            }
            synchronized(recent) {
                val now = System.nanoTime()
                lastGuestAt=now
                recent.removeAll { now - it >= TimeUnit.MINUTES.toNanos(10) }
                if (now < lockedUntil || recent.size >= 20) throw IOException("VK Teams: лимит создания гостей. Повторите позже.")
                recent.add(now)
            }
            val device = UUID.randomUUID().toString()
            fun json(step: String, path: String, body: JSONObject, headers: Map<String,String> = emptyMap()) =
                post(step, BASE + path, "application/json", body.toString(), headers)
            fun form(step: String, url: String, fields: Map<String,String>) =
                post(step, url, "application/x-www-form-urlencoded", fields.entries.joinToString("&") {
                    URLEncoder.encode(it.key,"UTF-8") + "=" + URLEncoder.encode(it.value,"UTF-8")
                }, emptyMap())
            val guest = json("гость", "/rapi/auth/guest", JSONObject().put("reqId", UUID.randomUUID().toString())
                .put("params", JSONObject().put("name", "Guest").put("scopes", JSONArray(listOf("calls/probe")))))
            val session = form("сессия", "$BASE/wim/aim/startSession", mapOf(
                "ts" to (System.currentTimeMillis()/1000).toString(), "a" to need(guest,"token"),
                "userSn" to need(guest,"sn"), "k" to "ic1zmlWFTdkiTnkL", "view" to "online",
                "clientName" to "webVKTeams", "language" to "en-US", "deviceId" to device,
                "sessionTimeout" to "2592000", "assertCaps" to "094613584C7F11D18222444553540000,0946135C4C7F11D18222444553540000",
                "events" to "myInfo,presence,webrtcMsg"))
            val aimsid = need(session,"aimsid")
            val auth = need(json("токен звонков", "/rapi/okcalls/getAuthToken",
                JSONObject().put("reqId",UUID.randomUUID().toString()).put("aimsid",aimsid), mapOf("X-Teams-Aimsid" to aimsid)),"token")
            val login = form("вход в звонки", OK, mapOf("method" to "auth.anonymLogin", "application_key" to APP,
                "format" to "JSON", "session_data" to JSONObject().put("version",3).put("device_id",device)
                    .put("client_version","1.1").put("client_type","SDK_JS").put("auth_token",auth).toString()))
            val call = form("создание звонка", OK, mapOf("method" to "vchat.startConversation", "application_key" to APP,
                "format" to "JSON", "session_key" to need(login,"session_key"), "anonymToken" to auth,
                "conversationId" to UUID.randomUUID().toString(), "isVideo" to "false", "protocolVersion" to "6", "createJoinLink" to "true"))
            checkRunning()
            val turn = find(call,"turn_server") as? JSONObject ?: throw IOException("VK Teams: сервер не вернул TURN-параметры")
            // Validate using exactly the same restrictions as the native bridge.
            val user=turn.opt("username") as? String ?: throw IOException("VK Teams: нет имени TURN")
            val password=turn.opt("credential") as? String ?: throw IOException("VK Teams: нет пароля TURN")
            val urls=turn.optJSONArray("urls") ?: throw IOException("VK Teams: нет адресов TURN")
            return JSONObject().put("username",user).put("credential",password)
                .put("urls",urls).also { value ->
                    require(VkCallTurnWire.validCredentials(value)) { "VK Teams: некорректные TURN-параметры" }
                    if(cacheKey!=null) synchronized(cache) {
                        val now=System.nanoTime()
                        cache.entries.removeAll { it.value.until<=now }
                        if(cache.size>=64)cache.remove(cache.keys.first())
                        cache[cacheKey]=Cached(value.toString(),now+TimeUnit.MINUTES.toNanos(2))
                    }
                }
        } finally { gate.release() }
    }

    private fun post(step: String, url: String, type: String, body: String, headers: Map<String,String>): JSONObject {
        checkRunning()
        try {
            request?.let { return it(url,type,body,headers) }
            val connection = open(URL(url))
            synchronized(connections) { checkRunning(); connections.add(connection) }
            try {
                connection.requestMethod="POST"; connection.instanceFollowRedirects=false
                connection.connectTimeout=20_000; connection.readTimeout=20_000; connection.doOutput=true
                connection.setRequestProperty("Content-Type",type)
                connection.setRequestProperty("User-Agent","Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
                connection.setRequestProperty("Accept","*/*")
                connection.setRequestProperty("Origin","https://myteam.mail.ru")
                connection.setRequestProperty("Referer","https://myteam.mail.ru/")
                headers.forEach { (key,value) -> connection.setRequestProperty(key,value) }
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code=connection.responseCode
                if(code==429) synchronized(recent) { lockedUntil=System.nanoTime()+TimeUnit.MINUTES.toNanos(1) }
                if(code !in 200..299) throw IOException("HTTP $code")
                val bytes=connection.inputStream.use { it.readBytesBounded() }
                checkRunning()
                return try { JSONObject(bytes.toString(Charsets.UTF_8)) } finally { bytes.fill(0) }
            } finally { synchronized(connections) { connections.remove(connection) }; connection.disconnect() }
        } catch (_: Exception) {
            checkRunning()
            // Do not include throwable messages or service response bodies: they may carry tokens.
            throw IOException("VK Teams: не удалось выполнить этап «$step». Повторите подключение позже.")
        }
    }
    override fun close() {
        closed=true
        synchronized(connections) { connections.forEach { it.disconnect() }; connections.clear() }
    }
    companion object {
        private const val BASE="https://u.myteam.vmailru.net/api/v149"
        private const val OK="https://calls.okcdn.ru/fb.do"
        private const val APP="CIAPPDKGDIHBABABA"
        private class Cached(val value:String,val until:Long) { override fun toString()="TeamsCredentials(redacted)" }
        private val cache=linkedMapOf<String,Cached>()
        private val gate=Semaphore(1,true)
        private val recent=mutableListOf<Long>()
        private var lockedUntil=0L
        private var lastGuestAt:Long?=null
        private fun java.io.InputStream.readBytesBounded(): ByteArray {
            val result=java.io.ByteArrayOutputStream(); val chunk=ByteArray(8192)
            while(true) { val size=read(chunk); if(size<0)break; if(result.size()+size>1_048_576)throw IOException("Response too large");result.write(chunk,0,size) }
            return result.toByteArray()
        }
        internal fun find(node: Any?, key: String, depth: Int=0): Any? {
            if(depth>16)return null
            if(node is JSONObject) {
                node.opt(key)?.takeUnless { it===JSONObject.NULL || it=="" }?.let { return it }
                node.keys().forEach { find(node.opt(it),key,depth+1)?.let { value -> return value } }
            } else if(node is JSONArray) for(i in 0 until node.length()) find(node.opt(i),key,depth+1)?.let { return it }
            return null
        }
        private fun need(node: JSONObject,key: String): String = (find(node,key) as? String)
            ?.takeIf { it.isNotBlank() && it.length<=8192 && it.none(Char::isISOControl) }
            ?: throw IOException("VK Teams: сервер не вернул поле $key")
    }
}
