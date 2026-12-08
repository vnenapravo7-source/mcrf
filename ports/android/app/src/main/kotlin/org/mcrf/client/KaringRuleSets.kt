package org.mcrf.client

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/** Built-in Karing SRS data from the pinned app release. A backup supplies selectors only. */
internal object KaringRuleSets {
    private const val COMMIT = "178d4a0cb9b2bda1644c04cdab229ff4adbf8231"
    private const val PREFIX = "mcrf-karing-2934-"
    private const val MAX_SETS = 512
    private val sourceSelector = Regex("(acl|geoip|geosite):([A-Za-z0-9._@!+-]{1,120})")
    private val trustedTag = Regex("mcrf-karing-2934-(acl|geoip|geosite)-[A-Za-z0-9._@!+-]{1,120}")
    private val sha256 = Regex("[0-9a-f]{64}")

    internal data class Item(val selector: String, val tag: String, val bytes: Int, val sha: String) {
        val kind: String get() = selector.substringBefore(':')
        val url: URI get() = URI("https://raw.githubusercontent.com/KaringX/karing/$COMMIT/assets/datas/$kind/${selector.substringAfter(':')}.srs")
    }

    @Volatile private var cached: Map<String, Item>? = null
    @Synchronized internal fun catalogue(context: Context): Map<String, Item> {
        cached?.let { return it }
        val items = context.assets.open("karing-rules-2934.tsv").bufferedReader(Charsets.US_ASCII).use { input ->
            require(input.readLine() == "# Karing v1.2.26.2934, $COMMIT")
            input.lineSequence().map { line ->
                val fields = line.split('\t')
                require(fields.size == 3 && fields[2].matches(sha256))
                val tag = requireNotNull(tag(fields[0]))
                val bytes = fields[1].toInt()
                require(bytes in 5..4 * 1024 * 1024)
                Item(fields[0], tag, bytes, fields[2])
            }.toList()
        }
        require(items.size == 2433 && items.map(Item::tag).distinct().size == items.size)
        return items.associateBy(Item::tag).also { cached = it }
    }

    fun tag(selector: String): String? = sourceSelector.matchEntire(selector)?.let { match ->
        val (kind, code) = match.destructured
        if (code in setOf(".", "..")) null else "$PREFIX$kind-$code"
    }

    private fun tags(match: JSONObject, into: MutableSet<String>) {
        fun add(value: Any?) {
            if (value is String && value.startsWith(PREFIX)) {
                require(trustedTag.matches(value)) { "Повреждена ссылка на встроенный набор Karing." }
                into += value
                require(into.size <= MAX_SETS) { "Маршруты используют слишком много наборов Karing." }
            }
        }
        when (val references = match.opt("rule_set")) {
            is JSONArray -> repeat(references.length()) { add(references.opt(it)) }
            else -> add(references)
        }
        match.optJSONArray("rules")?.let { children -> repeat(children.length()) { tags(children.getJSONObject(it), into) } }
    }

    internal fun needed(settings: JSONObject, activeOnly: Boolean = true): Set<String> = linkedSetOf<String>().apply {
        val rules = settings.optJSONArray("rules") ?: return@apply
        repeat(rules.length()) { index ->
            val rule = rules.getJSONObject(index)
            if (!activeOnly || rule.optBoolean("enabled", true)) rule.optJSONObject("nativeMatch")?.let { tags(it, this) }
        }
    }

    internal fun required(context: Context, tags: Set<String>): List<Item> {
        if (tags.isEmpty()) return emptyList()
        val catalogue = catalogue(context)
        return tags.map { requireNotNull(catalogue[it]) { "Набор Karing отсутствует в данных этой версии MCRF." } }
    }

    internal fun attach(config: JSONObject, settings: JSONObject, paths: Map<String, String>) {
        val needed = needed(settings)
        if (needed.isEmpty()) return
        val route = config.getJSONObject("route")
        val sets = route.optJSONArray("rule_set") ?: JSONArray().also { route.put("rule_set", it) }
        val used = (0 until sets.length()).mapTo(hashSetOf()) { sets.getJSONObject(it).getString("tag") }
        needed.forEach { tag ->
            require(used.add(tag)) { "Профиль уже использует служебный тег набора Karing." }
            sets.put(JSONObject().put("type", "local").put("format", "binary").put("tag", tag)
                .put("path", requireNotNull(paths[tag]) { "Сначала загрузите встроенные наборы Karing." }))
        }
    }

    private fun location(context: Context, item: Item): File {
        val root = File(context.filesDir, "karing-rule-sets")
        require(!Files.isSymbolicLink(root.toPath()) && root.canonicalFile.parentFile == context.filesDir.canonicalFile)
        val file = File(root, item.sha + ".srs")
        require(!Files.isSymbolicLink(file.toPath()) && file.canonicalFile.parentFile == root.canonicalFile)
        return file
    }

    private fun verified(context: Context, item: Item): Boolean {
        val file = location(context, item)
        if (!file.isFile || file.length() != item.bytes.toLong()) return false
        return try {
            file.inputStream().use { Prefetched.read(it, item.bytes) }.let { PresetAssets.sha256(it) == item.sha }
        } catch (_: IOException) { false }
    }

    internal fun missing(context: Context, needed: List<Item>): List<Item> = needed.filterNot { verified(context, it) }
    internal fun paths(context: Context, needed: List<Item>): Map<String, String> =
        needed.associate { it.tag to location(context, it).absolutePath }

    private object Prefetched {
        fun read(input: java.io.InputStream, size: Int, deadline: Long = Long.MAX_VALUE): ByteArray {
            val data = ByteArray(size)
            var offset = 0
            while (offset < size) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                if (System.nanoTime() > deadline) throw IOException("Karing rule set timed out")
                val count = input.read(data, offset, size - offset)
                if (count <= 0) throw IOException("Incomplete Karing rule set")
                offset += count
            }
            if (input.read() != -1) throw IOException("Oversized Karing rule set")
            return data
        }
    }

    private fun load(context: Context, item: Item, deadline: Long) {
        val connection = RemoteRoutingNetwork.open(context, item.url.toURL()) as HttpsURLConnection
        val bytes = try {
            val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (remaining < 1) throw IOException("Karing rule set timed out")
            connection.connectTimeout = minOf(10_000L, remaining).toInt()
            connection.readTimeout = connection.connectTimeout
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (connection.responseCode != 200 || (connection.contentLengthLong != -1L && connection.contentLengthLong != item.bytes.toLong())) {
                throw IOException("Karing rule set unavailable")
            }
            connection.inputStream.use { Prefetched.read(it, item.bytes, deadline) }
        } finally { connection.disconnect() }
        require(PresetAssets.sha256(bytes) == item.sha) { "Контрольная сумма набора Karing не совпадает." }
        val file = location(context, item)
        val root = checkNotNull(file.parentFile)
        if (!root.isDirectory) check(root.mkdir() || root.isDirectory)
        for (suffix in listOf(".new", ".bak")) require(!Files.isSymbolicLink(File(root, file.name + suffix).toPath()))
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try { output.write(bytes); atomic.finishWrite(output) }
        catch (error: Exception) { atomic.failWrite(output); throw error }
    }

    /** Called from the existing geodata download confirmation. A profile never supplies a URL. */
    internal fun download(context: Context, requested: List<Item>) {
        require(requested.size <= MAX_SETS)
        val missing = missing(context, requested).distinctBy(Item::sha)
        if (missing.isEmpty()) return
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120)
        val worker = Executors.newFixedThreadPool(minOf(missing.size, 6))
        try {
            val results = worker.invokeAll(missing.map { item -> Callable { load(context, item, deadline) } }, 120, TimeUnit.SECONDS)
            results.forEach { it.get() }
        } finally { worker.shutdownNow() }
    }
}
