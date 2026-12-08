package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/** Offloads large inline address matches without changing the sing-box SPI envelope. */
internal object SingBoxLargeRuleSets {
    const val ENVELOPE_LIMIT = 4 * 1024 * 1024
    // Small batches stay inline. Each local source set may have a native file watcher.
    private const val MIN_SOURCE_BYTES = 128 * 1024
    private val domains = listOf("domain", "domain_suffix", "domain_keyword", "domain_regex")
    private val addresses = domains + "ip_cidr"
    private val routeOptions = setOf("type", "invert", "action", "outbound", "method", "reject_method", "no_drop")
    private val dnsOptions = setOf("type", "invert", "action", "server", "query_type", "rcode", "disable_cache", "rewrite_ttl", "client_subnet")

    private data class Match(val fields: JSONObject, val rule: JSONObject, val guarded: Boolean, val ip: Boolean) {
        fun shape() = rule.toString()
        fun attach(tag: String): JSONObject {
            val predicate = if (guarded) rule.getJSONArray("rules").getJSONObject(1) else rule
            predicate.put("rule_set", JSONArray().put(tag))
            return rule
        }
    }

    fun oversized(envelope: String): Boolean =
        envelope.length > ENVELOPE_LIMIT / 3 && envelope.toByteArray(Charsets.UTF_8).size > ENVELOPE_LIMIT

    /** The callback publishes immutable source bytes in the worker's private, owned directory. */
    fun compact(envelope: String, writeSource: (Int, ByteArray) -> String): String {
        if (!oversized(envelope)) return envelope
        val result = JSONObject(envelope)
        val config = result.getJSONObject("config")
        val route = config.optJSONObject("route") ?: error("PRIMARY_CORE_CONFIG_SIZE")
        val sets = if (route.has("rule_set")) route.getJSONArray("rule_set") else JSONArray()
        val prefix = "mcrf-runtime-${UUID.randomUUID()}"
        val tags = HashMap<String, String>()
        fun tagFor(fields: JSONObject): String? {
            val bytes = JSONObject().put("version", 3).put("rules", JSONArray().put(fields)).toString().toByteArray(Charsets.UTF_8)
            if (bytes.size < MIN_SOURCE_BYTES) return null
            val key = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
            return tags.getOrPut(key) {
                val index = tags.size
                val tag = "$prefix-$index"
                val path = writeSource(index, bytes)
                sets.put(JSONObject().put("type", "local").put("format", "source").put("tag", tag).put("path", path))
                tag
            }
        }
        route.optJSONArray("rules")?.let { route.put("rules", compactRules(it, false, ::tagFor)) }
        config.optJSONObject("dns")?.let { dns ->
            dns.optJSONArray("rules")?.let { dns.put("rules", compactRules(it, true, ::tagFor)) }
        }
        if (tags.isNotEmpty()) route.put("rule_set", sets)
        return result.toString().also { require(!oversized(it)) { "PRIMARY_CORE_CONFIG_SIZE" } }
    }

    private fun compactRules(source: JSONArray, dns: Boolean, tagFor: (JSONObject) -> String?): JSONArray {
        val candidates = (0 until source.length()).map { match(source.optJSONObject(it), dns) }
        val result = JSONArray()
        var index = 0
        while (index < source.length()) {
            val first = candidates[index]
            if (first == null) {
                result.put(source.get(index++))
                continue
            }
            val second = candidates.getOrNull(index + 1)?.takeIf { dns && pairedDns(first, it) }
            val stride = if (second == null) 1 else 2
            val shape = first.shape()
            val secondShape = second?.shape()
            var end = index + stride
            if (!first.rule.optBoolean("invert")) {
                while (end < source.length()) {
                    val next = candidates[end] ?: break
                    if (next.ip != first.ip || next.shape() != shape) break
                    if (second != null) {
                        val nextPair = candidates.getOrNull(end + 1) ?: break
                        if (nextPair.shape() != secondShape || !pairedDns(next, nextPair)) break
                    }
                    end += stride
                }
            }
            val fields = JSONObject()
            // A default rule's destination address fields are alternatives. Only like
            // IP or domain predicates with the same terminal outcome share a set.
            for (field in addresses) {
                val values = JSONArray()
                for (row in index until end step stride) {
                    val list = candidates[row]!!.fields.optJSONArray(field) ?: continue
                    for (item in 0 until list.length()) values.put(list.get(item))
                }
                if (values.length() != 0) fields.put(field, values)
            }
            val tag = tagFor(fields)
            if (tag == null) {
                for (row in index until end) result.put(source.get(row))
            } else {
                result.put(first.attach(tag))
                if (second != null) result.put(second.attach(tag))
            }
            index = end
        }
        return result
    }

    /** Advanced DNS emits an AAAA-only empty answer immediately before the same domain rule. */
    private fun pairedDns(first: Match, second: Match): Boolean =
        !first.rule.has("invert") && !second.rule.has("invert") &&
            first.rule.optString("action") == "predefined" && first.rule.optString("rcode") == "NOERROR" &&
            first.rule.optJSONArray("query_type")?.let { it.length() == 1 && it.opt(0) == "AAAA" } == true &&
            second.rule.optString("action") == "route" && !second.rule.has("query_type") &&
            first.fields.toString() == second.fields.toString()

    private fun match(rule: JSONObject?, dns: Boolean): Match? {
        rule ?: return null
        val action = rule.opt("action")
        if (dns) {
            if (action != "route" && (action != "predefined" || rule.opt("rcode") !in setOf("NXDOMAIN", "NOERROR"))) return null
        } else if (action != "route" && action != "reject") return null

        val guarded = !dns && rule.opt("type") == "logical"
        val predicate = if (guarded) {
            if (rule.opt("mode") != "and" || rule.keys().asSequence().any { it !in routeOptions && it != "mode" && it != "rules" }) return null
            val children = rule.optJSONArray("rules") ?: return null
            if (children.length() != 2 || !HappRouteDomainPolicy.isAddressTypeGuard(children.optJSONObject(0))) return null
            children.optJSONObject(1) ?: return null
        } else rule
        if (predicate.has("type") && predicate.opt("type") != "default") return null
        // DNS match semantics for destination CIDRs differ from domain matching. Leave
        // address-limit/response rules and rules already referencing other sets inline.
        val allowed = if (guarded) setOf("type") else if (dns) dnsOptions else routeOptions
        val supported = if (dns) domains else addresses
        if (predicate.keys().asSequence().any { it !in allowed && it !in supported }) return null
        if (rule.has("invert") && rule.opt("invert") !is Boolean) return null
        val fields = JSONObject()
        for (key in supported) {
            if (!predicate.has(key)) continue
            val list = predicate.optJSONArray(key) ?: return null
            if (list.length() == 0 || (0 until list.length()).any { list.opt(it) !is String }) return null
            fields.put(key, list)
        }
        val ip = fields.has("ip_cidr")
        if (fields.length() == 0 || ip && fields.length() != 1 || guarded && !ip) return null
        val remainder = JSONObject().apply {
            rule.keys().forEach { key -> if (guarded || !fields.has(key)) put(key, rule.get(key)) }
        }
        if (guarded) remainder.put("rules", JSONArray().put(rule.getJSONArray("rules").get(0)).put(JSONObject().apply {
            if (predicate.has("type")) put("type", predicate.get("type"))
        }))
        return Match(fields, remainder, guarded, ip)
    }
}
