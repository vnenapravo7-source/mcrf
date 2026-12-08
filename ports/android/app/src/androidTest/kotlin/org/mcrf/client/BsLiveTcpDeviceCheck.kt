package org.mcrf.client

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.SystemClock
import java.net.InetSocketAddress
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Observes an already running ordinary BS VPN; never imports or starts a profile. */
internal object BsLiveTcpDeviceCheck {
    fun run(context:Context,report:Bundle) {
        val connectivity=context.getSystemService(ConnectivityManager::class.java)
        val network=checkNotNull(connectivity.activeNetwork)
        check(connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true)
        val session=checkNotNull(McrfVpnService.liveConnectionSession())
        val host="speed.cloudflare.com"
        val address=network.getAllByName(host).first()
        fun matches(row:LiveConnectionSnapshot.Row)=row.network=="tcp"&&
            row.destination.substringAfterLast(':')=="443"&&runCatching {
                android.net.InetAddresses.parseNumericAddress(row.destination.substringBeforeLast(':').removeSurrounding("[","]"))==address
            }.getOrDefault(false)
        fun await(open:Boolean) {
            val deadline=SystemClock.elapsedRealtime()+7_000
            do {
                val sample=McrfVpnService.activeConnections(session)
                check(sample!=LiveConnectionSnapshot.Inactive&&sample!=LiveConnectionSnapshot.Unsupported)
                if(sample is LiveConnectionSnapshot.Available) {
                    check(sample.protectedTcp&&!sample.observedTcp)
                    val wire=Bundle()
                    LiveConnectionSnapshot.write(sample,wire)
                    check(LiveConnectionSnapshot.read(wire)==sample)
                    val rows=sample.rows.filter(::matches)
                    check(rows.all {it.sent==null&&it.received==null})
                    if(open&&rows.isNotEmpty()||!open&&!sample.truncated&&rows.isEmpty())return
                }
                Thread.sleep(150)
            }while(SystemClock.elapsedRealtime()<deadline)
            error(if(open)"BS_LIVE_TCP_MISSING"else "BS_LIVE_TCP_NOT_RETIRED")
        }
        await(false)
        network.socketFactory.createSocket().use {tcp->
            tcp.connect(InetSocketAddress(address,443),9_000)
            val factory=SSLSocketFactory.getDefault() as SSLSocketFactory
            (factory.createSocket(tcp,host,443,true) as SSLSocket).use {tls->
                tls.sslParameters=tls.sslParameters.apply {endpointIdentificationAlgorithm="HTTPS"}
                tls.soTimeout=9_000
                tls.startHandshake()
                tls.outputStream.write("GET /__down?bytes=8388608 HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                val status=tls.inputStream.bufferedReader().readLine().orEmpty()
                check(status.startsWith("HTTP/1.1 200 ")||status.startsWith("HTTP/1.0 200 "))
                await(true)
            }
        }
        await(false)
        report.putBoolean("bsLiveTcpHttps200",true)
        report.putBoolean("bsLiveTcpRetiredAfterClose",true)
    }
}
