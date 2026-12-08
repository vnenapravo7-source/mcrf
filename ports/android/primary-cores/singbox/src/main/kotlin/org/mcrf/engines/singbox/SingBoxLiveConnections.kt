package org.mcrf.engines.singbox

import io.nekohasekai.libbox.ConnectionEvents
import io.nekohasekai.libbox.Libbox

/** Only the bounded live subset of libbox's initial reset is eligible for the host. */
internal object SingBoxLiveConnections {
    private const val MAX_ROWS=64
    private const val MAX_EVENTS=2048

    fun reset(events:ConnectionEvents):Array<String> {
        require(events.getReset())
        val rows=ArrayList<String>(MAX_ROWS+1)
        rows.add("complete")
        val iterator=events.iterator()
        var read=0
        while(iterator.hasNext()&&read<MAX_EVENTS) {
            read++
            val event=iterator.next()
            if(event.getType().toLong()!=Libbox.ConnectionEventNew||event.getClosedAt()!=0L)continue
            val connection=event.getConnection()?:continue
            // The native reset also includes the manager's recently closed ring.
            val closedAt=connection.getClosedAt()
            if(closedAt!=0L)continue
            val row=SingBoxConnectionRow.encode(closedAt,connection.getNetwork(),connection.getDestination(),
                connection.getUplinkTotal(),connection.getDownlinkTotal())
            if(row==null) {
                rows[0]="truncated"
                continue
            }
            if(rows.size>MAX_ROWS) {
                rows[0]="truncated"
                break
            }
            rows.add(row)
        }
        if(read>=MAX_EVENTS&&iterator.hasNext())rows[0]="truncated"
        return rows.toTypedArray()
    }

}
