package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Disposable native snapshots only; never mutate a saved profile or publish a user proxy. */
internal object ClientPrimaryProbeConfig {
    data class Admission(val accepted:Set<String>,val rejected:Map<String,String>)

    /** Each hint refers to the exact snapshot that was just rejected. Fall
     * back to full isolation for older modules, changed shapes or ambiguous errors. */
    fun admitIndexed(source:JSONObject,tags:List<String>,initialField:String,
                     validate:(JSONObject)->String?):Map<String,String>? {
        var candidate=source
        var field=initialField
        val rejected=linkedMapOf<String,String>()
        repeat(minOf(8,tags.size-1).coerceAtLeast(0)){
            val index=PrimaryValidationDiagnostic.outboundIndex(field)?:return null
            val node=candidate.optJSONArray("outbounds")?.optJSONObject(index)?:return null
            val tag=node.optString("tag")
            if(tag !in tags||tag in rejected)return null
            val reason=when {
                node.optJSONObject("transport")?.optString("type")=="xhttp" -> "CONFIG_XHTTP"
                node.optJSONObject("tls")?.optJSONObject("reality")?.optBoolean("enabled")==true -> "CONFIG_REALITY"
                else -> return null
            }
            rejected[tag]=reason
            candidate=subset(source,rejected.keys)
            field=validate(candidate)?:return rejected
        }
        return null
    }

    /**
     * Raw XHTTP extra in the exact envelope sent to sing-box is only a search hint.
     * Use it only if the retained configuration passes and every suspect fails alone.
     * A null validation is inconclusive and sends admission back to its normal search.
     */
    fun admitRawXhttpExtra(source: JSONObject, normalized: JSONObject, tags: List<String>,
                           validate: (JSONObject) -> Boolean?): Map<String,String>? {
        val scope = tags.toSet()
        if (scope.size != tags.size || scope.size < 2) return null
        val outbounds = normalized.optJSONArray("outbounds") ?: return null
        val suspects = mutableSetOf<String>()
        for (index in 0 until outbounds.length()) {
            val outbound = outbounds.getJSONObject(index)
            val tag = outbound.optString("tag")
            val transport = outbound.optJSONObject("transport")
            if (tag in scope && transport?.optString("type") == "xhttp" && !transport.isNull("extra")) {
                suspects.add(tag)
                if (suspects.size > 4) return null
            }
        }
        if (suspects.isEmpty() || suspects.size == scope.size) return null
        if (validate(subset(source,suspects)) != true) return null
        for (tag in suspects) {
            if (validate(subset(source,scope - tag)) != false) return null
        }
        return suspects.associateWith { "CONFIG_XHTTP" }
    }

    /** Dispatch likely long-running checks first while giving every check its full budget. */
    // One unusually quick failure must not move a repeatedly slow profile to the back.
    fun mergeRecentDurations(latest: Map<String, Long>, previous: Map<String, Long>): Map<String, Long> =
        latest.mapValues { (id, duration) -> maxOf(duration, previous[id] ?: 0) }

    fun prioritizeHandshakes(source:JSONObject,servers:List<Pair<String,String>>,
                             recentMillis:Map<String,Long> = emptyMap()):List<Pair<String,String>> {
        val slow=mutableSetOf<String>()
        val outbounds=source.optJSONArray("outbounds") ?: JSONArray()
        for(index in 0 until outbounds.length()){
            val output=outbounds.getJSONObject(index)
            val transport=output.optJSONObject("transport")?.optString("type")
            if(output.optString("type") in setOf("hysteria","hysteria2","tuic","masque") ||
                transport in setOf("quic","xhttp") ||
                output.optJSONObject("tls")?.optJSONObject("reality")?.optBoolean("enabled")==true) {
                slow.add(output.optString("tag"))
            }
        }
        return servers.sortedByDescending { (id,tag) ->
            recentMillis[id] ?: if(tag in slow) 2_000L else 1_000L
        }
    }

    /** Validate subsets in the same worker before it starts. Never rewrite a server's transport. */
    fun admit(source:JSONObject,tags:List<String>,validate:(JSONObject)->Boolean):Admission {
        val scope=tags.toSet()
        require(scope.size==tags.size&&scope.isNotEmpty()) {"PROBE_ADMISSION_SCOPE"}
        val nodes=listOf("outbounds","endpoints").flatMap {key->
            val array=source.optJSONArray(key)?:JSONArray()
            (0 until array.length()).map {array.getJSONObject(it)}
        }.associateBy {it.getString("tag")}
        require(scope.all(nodes::containsKey)) {"PROBE_ADMISSION_TAG"}
        val accepted=linkedSetOf<String>()
        val rejected=linkedMapOf<String,String>()
        fun inspect(batch:List<String>) {
            if(validate(subset(source,scope-batch.toSet()))){accepted.addAll(batch);return}
            if(batch.size==1){
                val tag=batch.single()
                val node=nodes.getValue(tag)
                rejected[tag]=when {
                    node.optJSONObject("transport")?.optString("type")=="xhttp" -> "CONFIG_XHTTP"
                    node.optJSONObject("tls")?.optJSONObject("reality")?.optBoolean("enabled")==true -> "CONFIG_REALITY"
                    else -> "CONFIG"
                }
                return
            }
            val midpoint=batch.size/2
            inspect(batch.take(midpoint))
            inspect(batch.drop(midpoint))
        }
        // The full configuration was already rejected by the engine.
        if(tags.size>1){
            val midpoint=tags.size/2
            inspect(tags.take(midpoint))
            inspect(tags.drop(midpoint))
        }else inspect(tags)
        return Admission(accepted,rejected)
    }

    fun subset(source:JSONObject,excluded:Set<String>):JSONObject =
        JSONObject(source.toString()).apply {
            for(key in listOf("outbounds","endpoints")) {
                val array=optJSONArray(key)?:continue
                val retained=JSONArray()
                for(index in 0 until array.length()) {
                    val node=array.getJSONObject(index)
                    if(node.getString("tag") in excluded)continue
                    if(node.optString("type") in setOf("selector","urltest")){
                        val members=node.getJSONArray("outbounds")
                        node.put("outbounds",JSONArray((0 until members.length()).map(members::getString)
                            .filterNot(excluded::contains)))
                        if(node.optString("default") in excluded)node.remove("default")
                    }
                    retained.put(node)
                }
                put(key,retained)
            }
        }

    fun isolated(source: JSONObject, port: Int): JSONObject {
        require(port in 1..65535) { "PROBE_LISTENER_PORT" }
        return JSONObject(source.toString()).apply {
            remove("experimental")
            remove("services")
            remove("ntp")
            // Strict native proxy preflight requires an ingress. Its random loopback port and
            // per-run credentials stay private to this snapshot; tests use module URLTest.
            put("inbounds", JSONArray().put(JSONObject().put("type", "mixed")
                .put("tag", "mcrf-private-probe").put("listen", "127.0.0.1").put("listen_port", port)
                .put("users", JSONArray().put(JSONObject().put("username", UUID.randomUUID().toString())
                    .put("password", UUID.randomUUID().toString())))))
        }
    }

    fun carrier(source: JSONObject, tag: String, port: Int, username: String, password: String): JSONObject {
        require(port in 1..65535) { "PROBE_CARRIER_PORT" }
        val copy = JSONObject(source.toString())
        val outputs = copy.getJSONArray("outbounds")
        val nodes = (0 until outputs.length()).map { outputs.getJSONObject(it) }.filter { it.optString("tag") == tag }
        require(nodes.size == 1 && nodes.single().optString("type") == "socks" &&
            nodes.single().optString("server") == "127.0.0.1") { "PROBE_CARRIER_OUTBOUND" }
        nodes.single().put("server_port", port).put("username", username).put("password", password)
        return copy
    }
}
