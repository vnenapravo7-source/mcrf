package org.mcrf.client

import org.json.JSONObject
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/** Explicit single-target lookup. The network scanner API is a separate capability. */
internal object GuardBlocklistLookup {
    private const val HOST = "cheburcheck.ru"
    private const val PROBE_HOST = "xn--90aoalmfj.xn--p1ai"
    private const val MAX_BYTES = 512 * 1024

    data class Result(val listed:Boolean, val matchingSubnets:Int) {
        fun summary():String = when {
            matchingSubnets>0 -> "В списках найдены совпадающие подсети: $matchingSubnets."
            listed -> "Адрес найден в списках блокировки Cheburcheck."
            else -> "Совпадений в списках Cheburcheck нет."
        }+" Доступность из сетей операторов этим запросом не измерялась."
    }

    data class ProbeResult(val summary:String, val concern:Boolean, val locations:List<String>)

    internal fun assessment(lists: kotlin.Result<Result>, points: kotlin.Result<ProbeResult>): GuardDiagnostics.Row {
        val listed = lists.getOrNull()?.let { it.listed || it.matchingSubnets > 0 } == true
        val probe = points.getOrNull()
        val complete = lists.isSuccess && points.isSuccess
        val concern = listed || probe?.concern == true || !complete
        val summary = when {
            listed -> "Найдены совпадения со списками блокировки."
            probe?.concern == true -> probe.summary
            !complete -> "Проверка завершена частично."
            else -> "Совпадений и признаков блокировки не найдено."
        }
        fun error(service: String, failure: Throwable?): String = when (failure) {
            is java.net.SocketTimeoutException -> "$service: сервис не ответил вовремя."
            is IOException -> "$service: ${failure.message ?: "ошибка связи"}"
            else -> "$service: результат не подтверждён."
        }
        val details = listOf(
            lists.fold({ "Cheburcheck: " + if (it.listed || it.matchingSubnets > 0) "есть совпадения." else "совпадений нет." },
                { error("Cheburcheck", it) }),
            points.fold({ "побрили.рф: ${it.summary}" }, { error("побрили.рф", it) }),
        )
        return GuardDiagnostics.Row("Бан IP", (listOf(summary) + details).joinToString("\n"), concern, complete && !concern)
    }

    private fun canonical(value:String):String? = runCatching {
        if('/' in value) {
            val range=ClientTunCidr.parse(value)
            require(range.prefix>0)
            range.toString()
        } else {
            requireNotNull(RouteRules.literal(value)?.hostAddress)
        }
    }.getOrNull()

    fun parse(body:JSONObject, target:String):Result {
        val echoed=canonical(body.optString("target"))
        require(echoed!=null&&echoed==canonical(target)) {"Ответ Cheburcheck относится к другому адресу."}
        val listed=body.opt("blocked") as? Boolean
            ?:throw IOException("Cheburcheck не вернул итог по спискам.")
        return Result(listed,body.optJSONArray("blocked_subnets")?.length()?:0)
    }

    fun lookup(target:String, profileAddress:String):Result {
        val address=requireNotNull(RouteRules.literal(profileAddress))
        require(RdapRegistryLookup.isCandidate(address)) {"Нужен публичный IP выбранного профиля."}
        val normalized=requireNotNull(canonical(target))
        if('/' in normalized){
            val point=ClientTunCidr.parse("${address.hostAddress}/${address.address.size*8}")
            require(ClientTunCidr.parse(normalized).overlaps(point)) {"Подсеть не содержит IP выбранного профиля."}
        } else require(normalized==address.hostAddress) {"IP выбранного профиля изменился."}
        val query=URLEncoder.encode(normalized,Charsets.UTF_8.name())
        val body=request(URI("https://$HOST/api/v1/check?target=$query"),"Cheburcheck",6000)
        return parse(body,normalized)
    }

    fun probe(profileAddress:String,port:Int=443):ProbeResult {
        val address=requireNotNull(RouteRules.literal(profileAddress))
        require(RdapRegistryLookup.isCandidate(address)) {"Нужен публичный IP выбранного профиля."}
        require(port in 1..65535)
        val host=requireNotNull(address.hostAddress)
        val target=when {
            port==443->host
            ':' in host->"[$host]:$port"
            else->"$host:$port"
        }
        val payload=JSONObject().put("ip",target)
        val body=request(URI("https://$PROBE_HOST/api/check"),"побрили.рф",22000,payload)
        return parseProbe(body,host,port)
    }

    fun parseProbe(body:JSONObject, target:String,port:Int=443):ProbeResult {
        val echoed=canonical(body.optString("ip"))
        require(echoed!=null&&echoed==canonical(target) && body.opt("port")==port) {
            "Результат внешних проб относится к другому адресу или порту."
        }
        val ru=body.optJSONArray("ru")
        val world=body.optJSONObject("world")
        fun hasMeasurement(node:JSONObject?)=node!=null&&!node.optBoolean("failed")&&
            (node.optJSONObject("icmp")?.opt("alive") is Boolean||node.optJSONObject("tls")?.opt("tcp_open") is Boolean||
                node.optJSONObject("tls")?.opt("handshake") is Boolean)
        val points=(0 until minOf(ru?.length()?:0,16)).map {ru?.optJSONObject(it)}
        val verdict=if(points.any(::hasMeasurement)&&hasMeasurement(world))body.optString("verdict") else "unknown"
        val summary=when(verdict){
            "clean" -> "Признаков блокировки на опрошенных точках не обнаружено."
            "blocked" -> "Сервис сообщает о признаках блокировки IP на российских точках."
            "blocked_tls" -> "Сервис сообщает о признаках ограничения TLS на порту $port."
            "partial" -> "Точки дали разные результаты."
            else -> "Данных для вывода о блокировке недостаточно."
        }
        fun location(probe:JSONObject?,fallback:String):String {
            val label=probe?.opt("label") as? String
            val title=label?.filterNot(Char::isISOControl)?.trim()?.take(40).orEmpty().ifBlank {fallback}
            if(probe==null||probe.optBoolean("failed"))return "$title · нет данных"
            fun flag(result:Any?)=when(result) {true->"да";false->"нет";else->"нет данных"}
            val tcp=probe.optJSONObject("tls")
            return "$title · пинг ${flag(probe.optJSONObject("icmp")?.opt("alive"))} · TCP ${flag(tcp?.opt("tcp_open"))} · TLS ${flag(tcp?.opt("handshake"))}"
        }
        val locations=points.mapIndexed {index,point->location(point,"Россия ${index+1}")}
            .plus(location(world,"Зарубежный контроль"))
        return ProbeResult(summary,verdict!="clean",locations)
    }

    private fun request(uri:URI,service:String,timeout:Int,payload:JSONObject?=null):JSONObject {
        val connection=uri.toURL().openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects=false
            connection.useCaches=false
            connection.connectTimeout=6000
            connection.readTimeout=timeout
            connection.setRequestProperty("Accept","application/json")
            connection.setRequestProperty("Accept-Encoding","identity")
            if(payload!=null){
                val data=payload.toString().toByteArray(Charsets.UTF_8)
                connection.requestMethod="POST"
                connection.setRequestProperty("Content-Type","application/json")
                connection.setFixedLengthStreamingMode(data.size)
                connection.doOutput=true
                connection.outputStream.use {it.write(data)}
            }
            when(val code=connection.responseCode) {
                200 -> Unit
                429 -> throw IOException("$service ограничил частоту запросов. Повторите позже.")
                else -> throw IOException("$service не завершил проверку (HTTP $code).")
            }
            val text=connection.inputStream.use {input->
                val sink=ByteArrayOutputStream()
                val buffer=ByteArray(8192)
                val until=SystemClock.elapsedRealtime()+timeout
                while(true){
                    if(Thread.currentThread().isInterrupted)throw InterruptedException()
                    if(SystemClock.elapsedRealtime()>until)throw java.net.SocketTimeoutException()
                    val count=input.read(buffer)
                    if(count<0)break
                    if(sink.size()+count>MAX_BYTES)throw IOException("Ответ $service превысил допустимый размер.")
                    sink.write(buffer,0,count)
                }
                sink.toString(Charsets.UTF_8.name())
            }
            CompatibilityImportFormats.validateJsonDepth(text)
            return JSONObject(text)
        } finally {
            connection.disconnect()
        }
    }
}
