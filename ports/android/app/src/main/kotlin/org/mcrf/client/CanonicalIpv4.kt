package org.mcrf.client

import java.net.InetAddress

/** Fast path ONLY for canonical dotted-decimal IPv4. Null means use the owner's existing fallback.
 * ASCII, exactly four octets, no leading zeros. No resolver, hostname, reverse lookup or cache.
 */
internal object CanonicalIpv4 {
    fun parse(value: String): InetAddress? {
        val packed=packed(value,value.length)
        if(packed<0)return null
        return InetAddress.getByAddress(byteArrayOf(
            (packed ushr 24).toByte(), (packed ushr 16).toByte(), (packed ushr 8).toByte(), packed.toByte()
        ))
    }

    /** Recognition only: preserve the original CIDR text and the owner's fallback for every other form. */
    fun cidr(value:String):Boolean {
        if(value.isEmpty()||value[0] !in '0'..'9')return false
        val slash=value.indexOf('/')
        if(slash<0||packed(value,slash)<0)return false
        return value.substring(slash+1).toIntOrNull()?.let {it in 0..32}==true
    }

    private fun packed(value:String,end:Int):Long {
        // Reject domain/IPv6/non-ASCII starts before any byte-array allocation.
        if (value.isEmpty() || value[0] !in '0'..'9') return -1
        if (end !in 7..15) return -1
        var index = 0
        var packed = 0L
        repeat(4) { part ->
            val start = index
            var octet = 0
            while (index < end && value[index] in '0'..'9') {
                if (index - start == 3) return -1
                octet = octet * 10 + (value[index] - '0')
                index++
            }
            if (index == start || octet > 255 || (index - start > 1 && value[start] == '0')) return -1
            packed = (packed shl 8) or octet.toLong()
            if (part < 3) {
                if (index == end || value[index] != '.') return -1
                index++
            } else if (index != end) return -1
        }
        return packed
    }
}
