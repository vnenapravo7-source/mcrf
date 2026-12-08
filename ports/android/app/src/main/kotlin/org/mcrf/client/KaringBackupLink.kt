package org.mcrf.client

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CodingErrorAction
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import javax.net.ssl.HttpsURLConnection
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Imports the portable subset of a Karing ZIP. Archive bytes never leave this reader. */
internal object KaringBackupLink {
    private const val PREFIX = "karing://restore-backup"
    private const val PROFILES = "karing_subscribe.json"
    private const val ROUTING = "karing_routing_group.json"
    private const val USE = "karing_subscribe_use.json"
    private const val SETTINGS = "karing_setting.json"
    private const val ISP = "isp_config.json"
    private val convertedEntries = setOf(PROFILES, ROUTING, USE, SETTINGS)
    private val knownEntries = convertedEntries + ISP
    internal const val MAX_ARCHIVE_BYTES = 4 * 1024 * 1024
    internal const val MAX_EXPANDED_BYTES = 12 * 1024 * 1024
    private const val MAX_ENTRIES = 32
    private const val MAX_NODES = 1000
    private const val BAD_LINK = "Некорректная ссылка Karing. Нужен HTTPS-адрес ZIP-архива."
    private const val BAD_ZIP = "ZIP-архив Karing повреждён или имеет неподдерживаемый формат."
    private const val ZIP_LIMIT = "ZIP-архив Karing превышает допустимый размер или число файлов."

    internal fun interface Opener { fun open(address: URI): HttpsURLConnection }

    internal class Sections(
        val settings: JSONObject? = null,
        val routing: JSONObject? = null,
        val use: JSONObject? = null,
        val unsupportedFiles: Int = 0,
        val hasProviderPanel: Boolean = false,
    ) {
        val hasConfiguration get() = settings != null || routing != null || use != null || hasProviderPanel
    }

    internal data class ServerRef(val group: String, val name: String)

    internal class Preview(
        val manual: List<ServerImport.Server>,
        val subscriptions: Map<String, SubscriptionClient.Downloaded>,
        val skippedNodes: Int,
        val skippedSubscriptions: Int,
        val existingSubscriptions: Int,
        val sections: Sections = Sections(),
        val serverRefs: Map<ServerRef, String> = emptyMap(),
        val disabledNodes: Int = 0,
        val disabledGroups: Set<String> = emptySet(),
    ) {
        val entries: List<ServerImport.Server> = (manual + subscriptions.values.flatMap { it.servers }).distinctBy { it.id }
        val requiresConfigurationTransfer get() = sections.hasConfiguration || subscriptions.values.any { it.servers.isEmpty() }
        val summary: String get() = buildList {
            add("Подключения: ${entries.size}. Новые подписки: ${subscriptions.size}.")
            if (skippedNodes > 0) add("Пропущено неподдерживаемых серверов: $skippedNodes.")
            if (disabledNodes > 0 || disabledGroups.isNotEmpty()) add("В Karing отключено серверов: $disabledNodes, групп: ${disabledGroups.size}. Они не будут активированы в MCRF.")
            if (skippedSubscriptions > 0) add("Пропущено ссылок на подписки: $skippedSubscriptions.")
            if (existingSubscriptions > 0) add("Уже есть в MCRF: $existingSubscriptions подписок.")
            if (sections.hasProviderPanel) add("Панель оператора из isp_config.json доступна только в Karing. Ссылки панели и настройки её доступа не применяются.")
            if (sections.unsupportedFiles > 0) add("Дополнительные файлы ZIP без формата переноса: ${sections.unsupportedFiles}.")
            if (subscriptions.isNotEmpty()) add("Новые подписки смогут обновляться по своим адресам.")
            val uncached = subscriptions.values.count { it.servers.isEmpty() }
            if (uncached > 0) add("Подписок без сохранённых серверов: $uncached. Откройте подписку и обновите её, чтобы получить серверы.")
        }.joinToString("\n")
    }

    fun matches(value: String?): Boolean = value?.let {
        it.startsWith(PREFIX, ignoreCase = true) && (it.length == PREFIX.length || it[PREFIX.length] in "?/#")
    } == true

    fun address(link: String): URI = try {
        require(link.length <= 32768 && link.none(Char::isISOControl))
        val request = URI(link)
        require(request.scheme.equals("karing", true) && request.rawAuthority.equals("restore-backup", true) &&
            request.rawPath.isNullOrEmpty() && request.rawFragment == null)
        val query = requireNotNull(request.rawQuery)
        require(query.startsWith("url=") && '&' !in query)
        https(URLDecoder.decode(query.substring(4), "UTF-8"))
    } catch (_: Exception) { throw IllegalArgumentException(BAD_LINK) }

    private fun https(value: String): URI {
        require(value.length in 1..8192 && value.none(Char::isISOControl))
        val uri = URI(value)
        require(uri.scheme.equals("https", true) && uri.host != null && uri.rawUserInfo == null &&
            uri.rawFragment == null && (uri.port == -1 || uri.port in 1..65535) &&
            !uri.rawAuthority.endsWith(':') && '%' !in uri.host)
        return uri
    }

    internal fun redirect(current: URI, location: String): URI = try {
        require(location.isNotBlank() && location.length <= 8192)
        https(current.resolve(location).toString())
    } catch (_: Exception) { throw IllegalArgumentException("Небезопасное перенаправление ZIP-архива Karing.") }

    fun fetch(
        address: URI,
        existingSubscriptions: Set<String>,
        cancelled: () -> Boolean,
        opener: Opener = Opener { it.toURL().openConnection() as HttpsURLConnection },
    ): Preview {
        val bytes = download(https(address.toString()), cancelled, opener)
        return try { read(bytes, existingSubscriptions, cancelled) } finally { bytes.fill(0) }
    }

    private fun download(origin: URI, cancelled: () -> Boolean, opener: Opener): ByteArray {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25)
        fun timeout(): Int {
            checkActive(cancelled)
            val left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            require(left > 0) { "Истекло время загрузки ZIP-архива Karing." }
            return left.coerceAtMost(7000).toInt()
        }
        var address = origin
        try {
            repeat(4) { hop ->
                val requestTimeout = timeout()
                val connection = opener.open(address)
                try {
                    connection.instanceFollowRedirects = false
                    connection.useCaches = false
                    connection.connectTimeout = requestTimeout
                    connection.readTimeout = requestTimeout
                    connection.setRequestProperty("Accept-Encoding", "identity")
                    // Each hop starts a fresh request with no credentials or provider metadata.
                    connection.setRequestProperty("Cookie", "")
                    connection.setRequestProperty("Authorization", "")
                    val code = connection.responseCode
                    if (code in setOf(301, 302, 303, 307, 308)) {
                        require(hop < 3) { "Слишком много перенаправлений ZIP-архива Karing." }
                        address = redirect(address, connection.getHeaderField("Location").orEmpty())
                        return@repeat
                    }
                    require(code == 200) { "Сервер ZIP-архива Karing вернул HTTP $code." }
                    require(connection.contentEncoding.let { it == null || it.equals("identity", true) }) { BAD_ZIP }
                    require(connection.contentLengthLong <= MAX_ARCHIVE_BYTES) { ZIP_LIMIT }
                    val data = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    connection.inputStream.use { input ->
                        while (true) {
                            connection.readTimeout = timeout()
                            val count = input.read(buffer)
                            timeout()
                            if (count < 0) break
                            require(count <= MAX_ARCHIVE_BYTES - data.size()) { ZIP_LIMIT }
                            data.write(buffer, 0, count)
                        }
                    }
                    return data.toByteArray()
                } finally { connection.disconnect() }
            }
        } catch (_: java.net.SocketTimeoutException) {
            throw IllegalArgumentException("Истекло время загрузки ZIP-архива Karing.")
        } catch (_: javax.net.ssl.SSLException) {
            throw IllegalArgumentException("Не удалось проверить HTTPS-соединение для ZIP-архива Karing.")
        } catch (_: IOException) {
            throw IllegalArgumentException("Не удалось загрузить ZIP-архив Karing.")
        }
        error("Не удалось загрузить ZIP-архив Karing.")
    }

    private class Record(val name: String, val checksum: Long, val size: Long, val packed: Long)

    private fun zipDirectory(archive: ByteArray): List<Record> {
        require(archive.size <= MAX_ARCHIVE_BYTES) { ZIP_LIMIT }
        require(archive.size >= 22) { BAD_ZIP }
        val bytes = ByteBuffer.wrap(archive).order(ByteOrder.LITTLE_ENDIAN)
        fun ushort(index: Int) = bytes.getShort(index).toInt() and 0xffff
        fun uint(index: Int) = bytes.getInt(index).toLong() and 0xffffffffL
        require(bytes.getInt(0) == 0x04034b50) { BAD_ZIP }
        val end = (archive.size - 22 downTo (archive.size - 65557).coerceAtLeast(0)).firstOrNull { index ->
            bytes.getInt(index) == 0x06054b50 && index + 22 + ushort(index + 20) == archive.size
        } ?: throw IllegalArgumentException(BAD_ZIP)
        val count = ushort(end + 10)
        require(count <= MAX_ENTRIES) { ZIP_LIMIT }
        require(count > 0 && ushort(end + 4) == 0 && ushort(end + 6) == 0 && ushort(end + 8) == count) { BAD_ZIP }
        val offset = uint(end + 16)
        require(offset + uint(end + 12) == end.toLong()) { BAD_ZIP }
        var index = offset.toInt()
        var expanded = 0L
        val names = hashSetOf<String>()
        return List(count) {
            require(index <= end - 46 && bytes.getInt(index) == 0x02014b50 && ushort(index + 34) == 0) { BAD_ZIP }
            val length = ushort(index + 28)
            val next = index + 46 + length + ushort(index + 30) + ushort(index + 32)
            require(length in 1..256 && next <= end) { BAD_ZIP }
            val name = utf8(ByteBuffer.wrap(archive, index + 46, length))
            require(safePath(name) && names.add(name)) { BAD_ZIP }
            val size = uint(index + 24)
            expanded += size
            require(expanded <= MAX_EXPANDED_BYTES && (name !in knownEntries || size <= ServerImport.MAX_BYTES)) { ZIP_LIMIT }
            val entry = Record(name, uint(index + 16), size, uint(index + 20))
            index = next
            entry
        }.also { require(index == end) { BAD_ZIP } }
    }

    private fun safePath(value: String): Boolean = value.none { it.isISOControl() || it == '\\' || it == ':' } &&
        value.removeSuffix("/").split('/').none { it.isEmpty() || it == "." || it == ".." }

    private fun utf8(buffer: ByteBuffer): String = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(buffer).toString()

    private class Archive(val documents: Map<String, String>, val unsupportedFiles: Int, val hasProviderPanel: Boolean)

    private fun readZip(archive: ByteArray, cancelled: () -> Boolean): Archive {
        val directory = zipDirectory(archive).associateBy { it.name }.toMutableMap()
        require(directory.keys.any { it in knownEntries }) { "В ZIP-архиве нет известных разделов Karing." }
        val unsupported = directory.keys.count { it !in knownEntries && !it.endsWith('/') }
        val providerPanel = ISP in directory
        val documents = linkedMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
            val buffer = ByteArray(8192)
            var expanded = 0L
            while (true) {
                checkActive(cancelled)
                val entry = zip.nextEntry ?: break
                val record = requireNotNull(directory.remove(entry.name)) { BAD_ZIP }
                val selected = if (entry.name in convertedEntries) ByteArrayOutputStream(record.size.toInt()) else null
                var size = 0L
                while (true) {
                    checkActive(cancelled)
                    val count = zip.read(buffer)
                    if (count < 0) break
                    size += count
                    expanded += count
                    require(expanded <= MAX_EXPANDED_BYTES) { ZIP_LIMIT }
                    require(size <= record.size) { BAD_ZIP }
                    selected?.write(buffer, 0, count)
                }
                require(size == record.size && entry.crc == record.checksum && entry.compressedSize == record.packed) { BAD_ZIP }
                if (selected != null) {
                    val bytes = selected.toByteArray()
                    documents[entry.name] = try { utf8(ByteBuffer.wrap(bytes)).removePrefix("\uFEFF") } finally { bytes.fill(0) }
                }
            }
        }
        require(directory.isEmpty()) { BAD_ZIP }
        return Archive(documents, unsupported, providerPanel)
    }

    internal fun read(archive: ByteArray, existingSubscriptions: Set<String> = emptySet(), cancelled: () -> Boolean = { false }): Preview {
        val source = try { readZip(archive, cancelled) } catch (_: IOException) { throw IllegalArgumentException(BAD_ZIP) }
        val result = try {
            val sections = Sections(source.documents[SETTINGS]?.let(::json), source.documents[ROUTING]?.let(::json),
                source.documents[USE]?.let(::json), source.unsupportedFiles, source.hasProviderPanel)
            profiles(source.documents[PROFILES]?.let(::json), existingSubscriptions, sections, cancelled)
        } catch (_: org.json.JSONException) { throw IllegalArgumentException("Повреждён раздел конфигурации в ZIP-архиве Karing.") }
        require(result.entries.isNotEmpty() || result.requiresConfigurationTransfer) {
            if (result.existingSubscriptions == 0) "В архиве Karing нет поддерживаемых подключений."
            else "Подписки из архива уже есть в MCRF. Новых поддерживаемых подключений нет."
        }
        return result
    }

    private fun json(source: String): JSONObject {
        CompatibilityImportFormats.validateJsonDepth(source)
        val token = JSONTokener(source)
        val root = token.nextValue() as? JSONObject ?: throw IllegalArgumentException(BAD_ZIP)
        require(token.nextClean() == '\u0000') { BAD_ZIP }
        return root
    }

    private fun profiles(root: JSONObject?, existing: Set<String>, sections: Sections, cancelled: () -> Boolean): Preview {
        val groups = root?.getJSONArray("items") ?: JSONArray()
        require(groups.length() <= MAX_NODES) { ZIP_LIMIT }
        val subscriptions = linkedMapOf<String, SubscriptionClient.Downloaded>()
        val manual = mutableListOf<ServerImport.Server>()
        val sourceUrls = hashSetOf<String>()
        val refs = linkedMapOf<ServerRef, String?>()
        val disabledGroups = linkedSetOf<String>()
        val disabled = sections.use?.optJSONArray("disable")?.let { values ->
            require(values.length() <= MAX_NODES) { ZIP_LIMIT }
            (0 until values.length()).mapNotNull { values.opt(it) as? String }.toSet()
        }.orEmpty()
        val budget = SubscriptionPayloadBudget()
        var nodes = 0
        var skippedNodes = 0
        var skippedSubscriptions = 0
        var existingSubscriptions = 0
        var disabledNodes = 0
        repeat(groups.length()) { index ->
            checkActive(cancelled)
            val group = groups.getJSONObject(index)
            val groupId = group.opt("groupid") as? String ?: ""
            val servers = if (group.isNull("servers")) JSONArray() else group.getJSONArray("servers")
            require(servers.length() <= MAX_NODES - nodes) { ZIP_LIMIT }
            nodes += servers.length()
            if (group.opt("enable") == false) {
                disabledNodes += servers.length()
                if (groupId.isNotEmpty()) disabledGroups += groupId
                return@repeat
            }
            val location = group.opt("urlOrPath") as? String ?: ""
            val looksRemote = location.startsWith("https://", true) || location.startsWith("http://", true)
            val url = if (looksRemote) subscriptionUrl(location) else null
            if (url != null) {
                require(sourceUrls.add(url)) { "В ZIP-архиве Karing повторяется адрес подписки." }
            }
            val alreadyPresent = url != null && url in existing
            if (alreadyPresent) existingSubscriptions++
            val entries = buildList {
                repeat(servers.length()) { i ->
                    checkActive(cancelled)
                    val raw = servers.getJSONObject(i)
                    val entry = if (alreadyPresent) try { node(raw) } catch (_: IllegalArgumentException) { null } else node(raw)
                    val disabledKey = if (entry == null) null else "${raw.getString("type")};${entry.host};${entry.port}"
                    if (disabledKey != null && disabledKey in disabled) disabledNodes++
                    else if (entry == null) { if (!alreadyPresent) skippedNodes++ }
                    else {
                        add(entry)
                        val tag = raw.opt("tag") as? String
                        if (groupId.length in 1..256 && tag != null && safeTitle(tag)) {
                            val key = ServerRef(groupId, tag)
                            refs[key] = if (key !in refs || refs[key] == entry.id) entry.id else null
                        }
                    }
                }
            }.distinctBy { it.id }
            // Keep persisted membership/metadata, but retain exact references for routes
            // pointing to a server that is already present under the same subscription URL.
            if (alreadyPresent) return@repeat
            if (url != null) {
                require(subscriptions.size < ConnectionCatalogue.MAX_SUBSCRIPTIONS) { "Слишком много подписок в ZIP-архиве Karing." }
                val metadata = JSONObject()
                (group.opt("remark") as? String)?.takeIf(::safeTitle)?.let { metadata.put("title", it) }
                val snapshot = SubscriptionClient.Downloaded(entries, metadata)
                budget.accept(url, snapshot)
                subscriptions[url] = snapshot
            } else {
                if (looksRemote) skippedSubscriptions++
                budget.acceptManual(entries)
                manual.addAll(entries)
            }
        }
        return Preview(manual.distinctBy { it.id }, subscriptions, skippedNodes, skippedSubscriptions, existingSubscriptions,
            sections, refs.mapNotNull { (key, value) -> value?.let { key to it } }.toMap(), disabledNodes, disabledGroups)
    }

    private fun subscriptionUrl(source: String): String? = try {
        val uri = https(source)
        SubscriptionClient.address(uri.toString()).toString()
    } catch (_: IllegalArgumentException) { null } catch (_: java.net.URISyntaxException) { null }

    private fun safeTitle(value: String): Boolean = value.isNotBlank() && value.length <= 256 && value.none(Char::isISOControl)

    private val metadataKeys = listOf("groupid", "latency", "attach", "outlet_ip", "outlet_region")
    private val ordinaryTypes = setOf("vless", "vmess", "trojan", "shadowsocks", "socks", "http", "hysteria", "hysteria2", "tuic", "anytls", "ssh", "naive")
    private val profileKeys = setOf("profiles", "servers", "outbounds", "endpoints", "inbounds", "route", "experimental", "mcrf_name")
    private val referenceKeys = setOf("detour", "domain_resolver", "download_detour", "bind_interface", "ssh_agent")
    private const val BAD_NODE = "Повреждено подключение в ZIP-архиве Karing."

    private fun node(source: JSONObject): ServerImport.Server? {
        val type = source.opt("type") as? String ?: throw IllegalArgumentException(BAD_NODE)
        if (type !in ordinaryTypes && type != "wireguard") return null
        val outbound = JSONObject(source.toString())
        metadataKeys.forEach { outbound.remove(it) }
        if (profileKeys.any(outbound::has) || contextDependent(outbound)) return null
        val title = (outbound.opt("tag") as? String)?.takeIf(::safeTitle)
        if (title == null) outbound.remove("tag")
        if (type == "wireguard") {
            if (!outbound.has("peers") || outbound.optJSONArray("peers")?.length() != 1 || outbound.optBoolean("system")) return null
            val profile = try { WireGuardProfile.fromEndpoint(outbound, title.orEmpty()) } catch (_: IllegalArgumentException) { return null }
            return ServerImport.read(profile.link()).single()
        }
        require(outbound.opt("server") is String && outbound.opt("server_port") is Int) { BAD_NODE }
        return try { ServerImport.read(outbound.toString()).single() } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException(BAD_NODE)
        }
    }

    private fun contextDependent(value: Any?): Boolean = when (value) {
        is JSONObject -> value.keys().asSequence().any { key ->
            val field = value.opt(key)
            val reference = key in referenceKeys ||
                key.endsWith("_path") || key.endsWith("_file")
            (reference && field != null && field != JSONObject.NULL && field != "" && field != false &&
                !(field is JSONArray && field.length() == 0)) || contextDependent(field)
        }
        is JSONArray -> (0 until value.length()).any { contextDependent(value.opt(it)) }
        else -> false
    }

    private fun checkActive(cancelled: () -> Boolean) {
        if (cancelled() || Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException()
    }
}
