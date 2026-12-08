package org.mcrf.client

import android.content.Context
import android.net.ConnectivityManager
import android.net.InetAddresses
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.SystemClock
import java.net.Inet4Address
import java.net.InetSocketAddress
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Runs while the isolated fixture's allowlisted SOCKS relay is healthy. */
internal object SteerLiveTcpDeviceCheck {
    private const val HTTPS_PORT=443

    fun run(context:Context,server:String,address:Inet4Address,report:Bundle) {
        check(BuildConfig.ISOLATED_UI_FIXTURE&&McrfVpnService.status.startsWith("VPN подключён · Steer")) {
            "An isolated Steer-owned VPN is required"
        }
        val connectivity=context.getSystemService(ConnectivityManager::class.java)
        val vpn=checkNotNull(connectivity.activeNetwork)
        check(connectivity.getNetworkCapabilities(vpn)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)==true) {
            "Fixture default network is not the VPN"
        }
        val session=checkNotNull(McrfVpnService.liveConnectionSession())
        awaitRow(session,address,expectedOpen=false)
        vpn.socketFactory.createSocket().use {tcp->
            tcp.connect(InetSocketAddress(address,HTTPS_PORT),8_000)
            val factory=SSLSocketFactory.getDefault() as SSLSocketFactory
            (factory.createSocket(tcp,server,HTTPS_PORT,true) as SSLSocket).use {tls->
                tls.sslParameters=tls.sslParameters.apply {endpointIdentificationAlgorithm="HTTPS"}
                tls.soTimeout=8_000
                tls.startHandshake()
                awaitRow(session,address,expectedOpen=true)
            }
        }
        awaitRow(session,address,expectedOpen=false)
        report.putBoolean("steerLiveTcpOpenedWithoutCounters",true)
        report.putBoolean("steerLiveTcpDisappearedAfterClose",true)
    }

    private fun awaitRow(session:LiveConnectionSession,address:Inet4Address,expectedOpen:Boolean) {
        val deadline=SystemClock.elapsedRealtime()+7_000
        do {
            val snapshot=McrfVpnService.activeConnections(session)
            check(snapshot!=LiveConnectionSnapshot.Inactive) {"Steer fixture session changed"}
            check(snapshot!=LiveConnectionSnapshot.Unsupported) {"Steer fixture module has no live TCP API"}
            if(snapshot is LiveConnectionSnapshot.Available&&!snapshot.truncated) {
                val matching=snapshot.rows.filter {row->
                    row.network=="tcp"&&row.destination.endsWith(":$HTTPS_PORT")&&runCatching {
                        InetAddresses.parseNumericAddress(row.destination.substringBeforeLast(':'))==address
                    }.getOrDefault(false)
                }
                if(expectedOpen&&matching.isNotEmpty()) {
                    check(matching.size==1&&matching.single().sent==null&&matching.single().received==null) {
                        "Expected one exact Steer TCP row with absent counters"
                    }
                    return
                }
                if(!expectedOpen&&matching.isEmpty())return
            }
            SystemClock.sleep(150)
        }while(SystemClock.elapsedRealtime()<deadline)
        error(if(expectedOpen)"Exact fixture TCP destination is absent while the TLS socket is open"
            else "Exact fixture TCP destination remains in the active snapshot")
    }
}
