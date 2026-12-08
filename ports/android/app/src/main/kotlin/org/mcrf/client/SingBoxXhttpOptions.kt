package org.mcrf.client

import org.json.JSONObject

/** Xray share links wrap transport options in extra. sing-box-lx expects flat keys.
 * Keep the saved source intact for Xray, export and editors. */
internal object SingBoxXhttpOptions {
    private val fields=mapOf(
        "xPaddingBytes" to "x_padding_bytes", "noGRPCHeader" to "no_grpc_header",
        "noSSEHeader" to "no_sse_header", "sessionIDPlacement" to "session_placement",
        "sessionIDKey" to "session_key", "sessionKey" to "session_key",
        "sessionPlacement" to "session_placement", "sessionIDTable" to "session_table",
        "sessionIDLength" to "session_length", "seqPlacement" to "seq_placement",
        "seqKey" to "seq_key", "uplinkDataPlacement" to "uplink_data_placement",
        "uplinkDataKey" to "uplink_data_key", "uplinkChunkSize" to "uplink_chunk_size",
        "uplinkHTTPMethod" to "uplink_http_method", "xPaddingObfsMode" to "x_padding_obfs_mode",
        "xPaddingKey" to "x_padding_key", "xPaddingHeader" to "x_padding_header",
        "xPaddingPlacement" to "x_padding_placement", "xPaddingMethod" to "x_padding_method",
        "scMaxEachPostBytes" to "sc_max_each_post_bytes", "scMinPostsIntervalMs" to "sc_min_posts_interval_ms",
        "scMaxBufferedPosts" to "sc_max_buffered_posts", "scStreamUpServerSecs" to "sc_stream_up_server_secs",
        "serverMaxHeaderBytes" to "server_max_header_bytes", "headers" to "headers"
    )
    private val stringRanges=setOf("x_padding_bytes","session_length","uplink_chunk_size",
        "sc_max_each_post_bytes","sc_min_posts_interval_ms","sc_stream_up_server_secs")
    private val xmuxFields=mapOf("maxConcurrency" to "max_concurrency","maxConnections" to "max_connections",
        "cMaxReuseTimes" to "c_max_reuse_times","hMaxRequestTimes" to "h_max_request_times",
        "hMaxReusableSecs" to "h_max_reusable_secs","hKeepAlivePeriod" to "h_keep_alive_period")

    fun normalize(outbound:JSONObject) {
        val source=outbound.optJSONObject("transport")?.takeIf {it.optString("type")=="xhttp"}?:return
        val extra=source.optJSONObject("extra")?:return
        val mapped=JSONObject(source.toString()).apply {remove("extra")}
        for(key in extra.keys()){
            // Xray uses these three fields only from the outer transport object.
            if(key in setOf("host","path","mode"))continue
            if(extra.isNull(key))continue
            val value=extra.get(key)
            if(key=="xmux"){
                val options=value as? JSONObject?:return
                val normalized=rewriteLegacyXmux(options)?:return
                val mux=JSONObject()
                for(option in normalized.keys()){
                    val field=xmuxFields[option]?:return
                    if(!normalized.isNull(option))mux.put(field,normalized.get(option))
                }
                if(!putCompatible(mapped,"xmux",mux))return
            }else{
                val field=fields[key]?:return
                val converted=if(field in stringRanges&&value is Number)value.toString() else value
                if(!putCompatible(mapped,field,converted))return
            }
        }
        outbound.put("transport",mapped)
    }

    /** Xray 25.3.6 moved this limit from milliseconds to seconds. Preserve
     * the input if it cannot be represented without rounding or a conflict. */
    fun rewriteLegacyXmux(source:JSONObject):JSONObject? {
        val old="cMaxLifetimeMs"
        val nonstandardKeepAlive=source.opt("keepAlivePeriod")
        // This integer extension is not a setting understood by either engine.
        // Preserve the saved link and any real hKeepAlivePeriod in the runtime copy.
        val dropNonstandard=nonstandardKeepAlive is Int || nonstandardKeepAlive is Long
        if(!source.has(old)&&!dropNonstandard)return source
        val newer="hMaxReusableSecs"
        val copy=JSONObject(source.toString())
        if(dropNonstandard)copy.remove("keepAlivePeriod")
        val value=copy.remove(old)
        if(value==null||value==JSONObject.NULL)return copy
        val millis=value.toString().toLongOrNull()?:return null
        if(millis !in 0L..Int.MAX_VALUE.toLong()||millis%1000!=0L)return null
        val seconds=millis/1000
        if(copy.has(newer)&&!copy.isNull(newer)){
            if(seconds!=0L&&copy.get(newer).toString().toLongOrNull()!=seconds)return null
        }else copy.put(newer,seconds)
        return copy
    }

    private fun putCompatible(target:JSONObject,key:String,value:Any):Boolean {
        if(target.has(key))return target.get(key).toString()==value.toString()
        target.put(key,value)
        return true
    }
}
