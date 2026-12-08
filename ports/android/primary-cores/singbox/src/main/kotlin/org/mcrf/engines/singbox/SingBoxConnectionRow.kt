package org.mcrf.engines.singbox

internal object SingBoxConnectionRow {
    private val endpoint=Regex("""(?:[A-Za-z0-9](?:[A-Za-z0-9.-]{0,251}[A-Za-z0-9.]?)?|\[[0-9A-Fa-f:.]{2,45}\]):[0-9]{1,5}""")

    fun encode(closedAt:Long,network:String,destination:String,sent:Long,received:Long):String? {
        if(closedAt!=0L||network!="tcp"&&network!="udp"||sent<0||received<0||
            destination.length>260||!endpoint.matches(destination)||
            (destination.substringAfterLast(':').toIntOrNull()?:0) !in 1..65535)return null
        return "$network\t$destination\t$sent\t$received"
    }
}
