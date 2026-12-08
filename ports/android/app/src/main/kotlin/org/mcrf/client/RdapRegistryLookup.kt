package org.mcrf.client

import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.URL
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/** One explicitly requested, bounded lookup through IANA's IP RDAP bootstrap. */
internal object RdapRegistryLookup {
    private const val BOOTSTRAP_HOST = "data.iana.org"
    private const val BOOTSTRAP_MAX_BYTES = 256 * 1024
    private const val RESPONSE_MAX_BYTES = 512 * 1024
    private const val TIMEOUT_MS = 8_000
    private val cacheForMs = TimeUnit.HOURS.toMillis(6)
    private val rirHosts = setOf(
        "rdap.afrinic.net",
        "rdap.apnic.net",
        "rdap.arin.net",
        "rdap.db.ripe.net",
        "rdap.lacnic.net",
    )
    @Volatile private var cached: Bootstrap? = null

    data class Result(
        val registryHost: String,
        val networkName: String?,
        val type: String?,
        val country: String?,
        val prefixList: List<String>,
        val startAddress: String,
        val endAddress: String,
    ) {
        fun summary(): String = buildList {
            add("Реестр: ${RdapRegistryLookup.registryName(registryHost)}")
            if (prefixList.isNotEmpty()) add("Префикс из RDAP: ${prefixList.joinToString(", ")}")
            else add("Реестр не вернул явный CIDR-префикс; догадки не строились.")
            add("Зарегистрированный диапазон: $startAddress – $endAddress")
            networkName?.let { add("Сеть: $it") }
            type?.let { add("Тип записи: $it") }
            country?.let { add("Код страны в записи: $it") }
            add("Это регистрационная запись, не проверка доступности, контроля адреса или репутации.")
        }.joinToString("\n")
    }

    fun lookup(ipLiteral: InetAddress): Result {
        require(ipLiteral.address.size == 4 || ipLiteral.address.size == 16)
        require(isCandidate(ipLiteral)) { "RDAP доступен только для внешнего unicast IP-литерала." }
        val address = ipLiteral.hostAddress.substringBefore('%')
        val selected = serviceFor(ipLiteral)
            ?: throw IOException("В IANA bootstrap нет разрешённой HTTPS-службы для этого диапазона.")
        val query = URI(selected.base).resolve("ip/$address")
        require(query.scheme == "https" && query.host == selected.host && query.host in rirHosts &&
            query.rawUserInfo == null && query.rawFragment == null) {
            "Адрес RDAP вышел за пределы разрешённой службы реестра."
        }
        val record = requestJson(query.toURL(), RESPONSE_MAX_BYTES)
        require(record.optString("objectClassName") == "ip network") { "Реестр вернул объект другого типа." }
        val start = canonicalIp(record.optString("startAddress"))
            ?: throw IOException("В ответе RDAP нет корректной начальной границы диапазона.")
        val end = canonicalIp(record.optString("endAddress"))
            ?: throw IOException("В ответе RDAP нет корректной конечной границы диапазона.")
        require(start.address.size == ipLiteral.address.size && end.address.size == ipLiteral.address.size &&
            compare(start.address, end.address) <= 0 && compare(start.address, ipLiteral.address) <= 0 &&
            compare(ipLiteral.address, end.address) <= 0) {
            "Диапазон RDAP не содержит запрошенный адрес."
        }
        val prefixes = validatedPrefixes(record.optJSONArray("cidr0_cidrs"), ipLiteral)
        return Result(
            registryHost = selected.host,
            networkName = cleanField(record.optString("name")).takeIf(String::isNotBlank),
            type = cleanField(record.optString("type")).takeIf(String::isNotBlank),
            country = cleanField(record.optString("country")).takeIf(String::isNotBlank),
            prefixList = prefixes,
            startAddress = start.hostAddress.substringBefore('%'),
            endAddress = end.hostAddress.substringBefore('%'),
        )
    }

    internal fun isCandidate(address: InetAddress): Boolean = !address.isAnyLocalAddress &&
        !address.isLoopbackAddress && !address.isLinkLocalAddress && !address.isMulticastAddress &&
        !address.isSiteLocalAddress && when (address.address.size) {
            4 -> {
                val b = address.address.map { it.toInt() and 0xff }
                val a = b[0]; val second = b[1]; val third = b[2]
                !(a == 0 || a == 100 && second in 64..127 ||
                    a == 192 && (second == 0 || second == 88 && third == 99) ||
                    a == 198 && (second in 18..19 || second == 51 && third == 100) ||
                    a == 203 && second == 0 && third == 113 || a >= 224)
            }
            16 -> (address.address[0].toInt() and 0xe0) == 0x20 &&
                !isIpv6Documentation(address.address)
            else -> false
        }

    private data class NetworkPrefix(val bytes: ByteArray, val length: Int) {
        fun contains(address: ByteArray): Boolean {
            if (bytes.size != address.size) return false
            val whole = length / 8
            val remaining = length % 8
            for (index in 0 until whole) if (bytes[index] != address[index]) return false
            if (remaining == 0) return true
            val mask = (0xff shl (8 - remaining)) and 0xff
            return (bytes[whole].toInt() and mask) == (address[whole].toInt() and mask)
        }
    }

    private data class PrefixService(val prefix: NetworkPrefix, val host: String, val base: String)
    private data class Bootstrap(val expiresAt: Long, val ipv4: List<PrefixService>, val ipv6: List<PrefixService>)
    private data class SelectedService(val host: String, val base: String)

    private fun serviceFor(address: InetAddress): SelectedService? {
        val data = synchronized(this) {
            cached?.takeIf { it.expiresAt > SystemClock.elapsedRealtime() } ?: loadBootstrap().also { cached = it }
        }
        val services = if (address.address.size == 4) data.ipv4 else data.ipv6
        val match = services.asSequence().filter { it.prefix.contains(address.address) }
            .maxByOrNull { it.prefix.length } ?: return null
        return SelectedService(match.host, match.base)
    }

    private fun loadBootstrap(): Bootstrap {
        val ipv4 = parseBootstrap(requestJson(URL("https://$BOOTSTRAP_HOST/rdap/ipv4.json"), BOOTSTRAP_MAX_BYTES))
        val ipv6 = parseBootstrap(requestJson(URL("https://$BOOTSTRAP_HOST/rdap/ipv6.json"), BOOTSTRAP_MAX_BYTES))
        if (ipv4.isEmpty() || ipv6.isEmpty()) throw IOException("Файл IANA RDAP bootstrap пуст или некорректен.")
        return Bootstrap(SystemClock.elapsedRealtime() + cacheForMs, ipv4, ipv6)
    }

    private fun parseBootstrap(root: JSONObject): List<PrefixService> {
        val services = root.optJSONArray("services") ?: throw IOException("В IANA bootstrap нет служб.")
        val result = mutableListOf<PrefixService>()
        repeat(services.length()) { index ->
            val service = services.optJSONArray(index) ?: return@repeat
            val prefixes = service.optJSONArray(0) ?: return@repeat
            val bases = service.optJSONArray(1) ?: return@repeat
            val allowedBase = (0 until bases.length()).asSequence().mapNotNull { bases.optString(it).takeIf(String::isNotBlank) }
                .mapNotNull(::allowedBase).firstOrNull() ?: return@repeat
            (0 until prefixes.length()).forEach { prefixIndex ->
                parsePrefix(prefixes.optString(prefixIndex))?.first?.let { network ->
                    result += PrefixService(network, allowedBase.host, allowedBase.base)
                }
            }
        }
        return result
    }

    private fun parsePrefix(value: String): Pair<NetworkPrefix, Int>? {
        val addressText = value.substringBefore('/')
        val length = value.substringAfter('/', "").toIntOrNull() ?: return null
        val address = RouteRules.literal(addressText) ?: return null
        val bitCount = address.address.size * 8
        if (length !in 0..bitCount) return null
        return NetworkPrefix(address.address, length) to address.address.size
    }

    private data class AllowedBase(val host: String, val base: String)

    private fun allowedBase(value: String): AllowedBase? = runCatching {
        val uri = URI(value)
        val host = uri.host?.lowercase() ?: return null
        if (uri.scheme != "https" || host !in rirHosts || uri.rawUserInfo != null ||
            uri.port != -1 && uri.port != 443 || uri.rawQuery != null || uri.rawFragment != null ||
            uri.path.isNullOrBlank() || !uri.path.startsWith('/') || uri.path.contains("..")) return null
        val base = if (uri.path.endsWith('/')) uri.toASCIIString() else uri.toASCIIString() + "/"
        if (host !in rirHosts) return null
        AllowedBase(host, base)
    }.getOrNull()

    private fun requestJson(url: URL, maxBytes: Int): JSONObject {
        val connection = url.openConnection() as? HttpsURLConnection
            ?: throw IOException("Для RDAP разрешён только HTTPS.")
        try {
            require(url.host == BOOTSTRAP_HOST || url.host in rirHosts) { "Недоверенный узел RDAP." }
            connection.instanceFollowRedirects = false
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", "application/rdap+json, application/json")
            connection.setRequestProperty("Accept-Encoding", "identity")
            val code = connection.responseCode
            if (code in 300..399) throw IOException("Реестр попытался перенаправить запрос; перенаправления отключены.")
            if (code !in 200..299) throw IOException(when (code) {
                404 -> "Официальный реестр не вернул запись для адреса."
                429 -> "Реестр ограничил частоту запросов. Попробуйте позже."
                in 500..599 -> "Официальный реестр временно недоступен."
                else -> "Официальный реестр ответил кодом HTTP $code."
            })
            val size = connection.getHeaderFieldLong("Content-Length", -1L)
            if (size > maxBytes) throw IOException("Ответ RDAP превышает допустимый размер.")
            val payload = connection.inputStream.use { input ->
                val out = ByteArrayOutputStream(minOf(maxBytes, size.takeIf { it in 0..maxBytes.toLong() }?.toInt() ?: 8192))
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException("RDAP request cancelled")
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) throw IOException("Ответ RDAP превышает допустимый размер.")
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
            return JSONObject(String(payload, Charsets.UTF_8))
        } finally {
            connection.disconnect()
        }
    }

    private fun validatedPrefixes(values: JSONArray?, requested: InetAddress): List<String> {
        if (values == null) return emptyList()
        val result = mutableListOf<String>()
        repeat(values.length()) { index ->
            val row = values.optJSONObject(index) ?: return@repeat
            val isV4 = requested.address.size == 4
            val text = row.optString(if (isV4) "v4prefix" else "v6prefix")
            val length = row.optInt("length", -1)
            val address = RouteRules.literal(text) ?: return@repeat
            if (address.address.size != requested.address.size || length !in 0..address.address.size * 8) return@repeat
            val prefix = NetworkPrefix(address.address, length)
            if (prefix.contains(requested.address)) result += "${address.hostAddress.substringBefore('%')}/$length"
        }
        return result.distinct().take(16)
    }

    private fun canonicalIp(value: String): InetAddress? = RouteRules.literal(value)

    private fun compare(left: ByteArray, right: ByteArray): Int {
        require(left.size == right.size)
        left.indices.forEach { index ->
            val difference = (left[index].toInt() and 0xff) - (right[index].toInt() and 0xff)
            if (difference != 0) return difference
        }
        return 0
    }

    private fun isIpv6Documentation(bytes: ByteArray): Boolean = bytes.size == 16 &&
        (bytes[0].toInt() and 0xff) == 0x20 && (bytes[1].toInt() and 0xff) == 0x01 &&
        (bytes[2].toInt() and 0xff) == 0x0d && (bytes[3].toInt() and 0xff) == 0xb8

    private fun cleanField(value: String): String = value.filterNot(Char::isISOControl).trim().take(160)

    private fun registryName(host: String) = when (host) {
        "rdap.afrinic.net" -> "AFRINIC"
        "rdap.apnic.net" -> "APNIC"
        "rdap.arin.net" -> "ARIN"
        "rdap.db.ripe.net" -> "RIPE NCC"
        "rdap.lacnic.net" -> "LACNIC"
        else -> host
    }
}
