package org.mcrf.client

import android.os.Bundle

internal data class LiveConnectionSession(val owner:Long,val epoch:Long,val generation:Long)

/** A read-only sample from the current primary worker. It is never written to the journal. */
internal sealed interface LiveConnectionSnapshot {
    data object Inactive:LiveConnectionSnapshot
    data object Unsupported:LiveConnectionSnapshot
    data object Unavailable:LiveConnectionSnapshot
    data class Available(val rows:List<Row>,val truncated:Boolean,val observedTcp:Boolean=false,val protectedTcp:Boolean=false):LiveConnectionSnapshot
    data class Row(val network:String,val destination:String,val sent:Long?,val received:Long?)

    companion object {
        private const val MAX_ROWS=64
        private const val UNSAMPLED=-1L
        private val endpoint=Regex("""(?:[A-Za-z0-9](?:[A-Za-z0-9.-]{0,251}[A-Za-z0-9.]?)?|\[[0-9A-Fa-f:.]{2,45}\]):[0-9]{1,5}""")

        fun fromBsTcp(reply: BsLiveTcpReply?): LiveConnectionSnapshot {
            return when (reply) {
                is BsLiveTcpReply.Available -> {
                    if (reply.destinations.size > MAX_ROWS) return Unavailable
                    val rows = reply.destinations.map { row("tcp", it, UNSAMPLED, UNSAMPLED) ?: return Unavailable }
                    Available(rows, reply.truncated, protectedTcp=true)
                }
                BsLiveTcpReply.Unavailable, null -> Unavailable
            }
        }

        fun fromAdapter(value:Any?,allowUnknownCounters:Boolean=false):LiveConnectionSnapshot {
            val rows=value as? Array<*> ?:return Unavailable
            if(rows.size !in 1..MAX_ROWS+1)return Unavailable
            val state=rows.first()
            if(state!="complete"&&state!="truncated")return Unavailable
            val parsed=rows.drop(1).map {raw->
                val fields=(raw as? String)?.takeIf {it.length<=308}?.split('\t')?:return Unavailable
                if(fields.size!=4)return Unavailable
                val missing=allowUnknownCounters&&fields[2]=="-"&&fields[3]=="-"
                val sent=if(missing)UNSAMPLED else fields[2].toLongOrNull()?.takeIf {it>=0}?:return Unavailable
                val received=if(missing)UNSAMPLED else fields[3].toLongOrNull()?.takeIf {it>=0}?:return Unavailable
                row(fields[0],fields[1],sent,received)?:return Unavailable
            }
            return Available(parsed,state=="truncated")
        }

        fun fromPacketTcp(value:Any?):LiveConnectionSnapshot {
            val parsed=fromAdapter(value,allowUnknownCounters=true) as? Available ?: return Unavailable
            if(parsed.rows.any { row ->
                    row.network!="tcp"||row.sent!=null||row.received!=null||
                        RouteRules.literal(row.destination.substringBeforeLast(':').removeSurrounding("[","]"))==null
                })return Unavailable
            return parsed.copy(observedTcp=true)
        }

        fun read(reply:Bundle):LiveConnectionSnapshot = when(reply.getString("liveState")) {
            "inactive"->Inactive
            "unsupported"->Unsupported
            "available"->readRows(reply)
            else->Unavailable
        }

        private fun readRows(reply:Bundle):LiveConnectionSnapshot {
            val networks=reply.getStringArray("liveNetworks")?:return Unavailable
            val endpoints=reply.getStringArray("liveDestinations")?:return Unavailable
            val sent=reply.getLongArray("liveSent")?:return Unavailable
            val received=reply.getLongArray("liveReceived")?:return Unavailable
            val size=networks.size
            if(size>MAX_ROWS||size!=endpoints.size||size!=sent.size||size!=received.size)return Unavailable
            val rows=networks.indices.map {row(networks[it],endpoints[it],sent[it],received[it])?:return Unavailable}
            return Available(rows,reply.getBoolean("liveTruncated"),reply.getBoolean("liveObservedTcp"),reply.getBoolean("liveProtectedTcp"))
        }

        fun write(result:LiveConnectionSnapshot,reply:Bundle) {
            when(result) {
                Inactive->reply.putString("liveState","inactive")
                Unsupported->reply.putString("liveState","unsupported")
                is Available->{
                    reply.putString("liveState","available")
                    reply.putStringArray("liveNetworks",result.rows.map {it.network}.toTypedArray())
                    reply.putStringArray("liveDestinations",result.rows.map {it.destination}.toTypedArray())
                    reply.putLongArray("liveSent",result.rows.map {it.sent?:UNSAMPLED}.toLongArray())
                    reply.putLongArray("liveReceived",result.rows.map {it.received?:UNSAMPLED}.toLongArray())
                    reply.putBoolean("liveTruncated",result.truncated)
                    reply.putBoolean("liveObservedTcp",result.observedTcp)
                    reply.putBoolean("liveProtectedTcp",result.protectedTcp)
                }
                else->reply.putString("liveState","unavailable")
            }
        }

        private fun row(network:String,destination:String,sent:Long,received:Long):Row? {
            val missing=sent==UNSAMPLED&&received==UNSAMPLED
            if(network!="tcp"&&network!="udp"||!missing&&(sent<0||received<0)||
                destination.length>260||!endpoint.matches(destination)||
                (destination.substringAfterLast(':').toIntOrNull()?:0) !in 1..65535)return null
            return if(missing)Row(network,destination,null,null)else Row(network,destination,sent,received)
        }
    }
}
