package org.mcrf.client

import android.net.DnsResolver
import android.net.Network
import android.os.CancellationSignal
import android.os.SystemClock
import java.net.InetAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** The DNS query is bound to the owned VPN, the HTTPS socket to Xray's actual exit. */
internal object XrayExitHealth {
    val urls=listOf(ConnectionStartupProbe.PRIMARY,"https://cp.cloudflare.com/generate_204")

    fun measure(worker:ClientPrimaryWorker,network:Network,url:String,timeoutMs:Int,fakeIp:Boolean=false,current:()->Boolean):Long {
        val site=urls.indexOf(url)+1
        if(site==0||timeoutMs !in 1..10000||!current())return -1
        val started=SystemClock.elapsedRealtime()
        val addresses=resolve(network,java.net.URI(url).host,timeoutMs/2,fakeIp).take(2)
        addresses.forEachIndexed {index,address->
            if(!current())return -1
            val remaining=timeoutMs-(SystemClock.elapsedRealtime()-started)
            if(remaining<=0)return -1
            val delay=worker.xrayExitHealth(site,requireNotNull(address.hostAddress), (remaining/(addresses.size-index)).coerceAtLeast(1).toInt())
            if(delay>=0&&current())return SystemClock.elapsedRealtime()-started
        }
        return -1
    }

    // The public resolver API accepts the query flags as a bitmask.
    @android.annotation.SuppressLint("WrongConstant")
    private fun resolve(network:Network,host:String,timeoutMs:Int,fakeIp:Boolean):List<InetAddress> {
        if(timeoutMs<=0)return emptyList()
        val pending=CompletableFuture<List<InetAddress>>()
        val signal=CancellationSignal()
        return try{
            val flags=DnsResolver.FLAG_NO_RETRY or DnsResolver.FLAG_NO_CACHE_LOOKUP or DnsResolver.FLAG_NO_CACHE_STORE
            val callback=object:DnsResolver.Callback<List<InetAddress>> {
                    override fun onAnswer(answer:List<InetAddress>,rcode:Int){
                        pending.complete(if(rcode==0)answer.filterNot {it.isAnyLocalAddress||it.isLoopbackAddress||
                            it.isLinkLocalAddress||it.isMulticastAddress} else emptyList())
                    }
                    override fun onError(error:DnsResolver.DnsException){pending.complete(emptyList())}
                }
            val resolver=DnsResolver.getInstance()
            val executor=java.util.concurrent.Executor {it.run()}
            if(fakeIp)resolver.query(network,host,DnsResolver.TYPE_A,flags,executor,signal,callback)
            else resolver.query(network,host,flags,executor,signal,callback)
            pending.get(timeoutMs.toLong(),TimeUnit.MILLISECONDS)
        }catch(_:TimeoutException){emptyList()}
        catch(error:InterruptedException){Thread.currentThread().interrupt();throw error}
        finally{signal.cancel()}
    }
}
