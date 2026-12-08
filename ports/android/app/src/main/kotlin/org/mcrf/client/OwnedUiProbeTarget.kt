package org.mcrf.client

import android.content.Context
import android.net.InetAddresses
import android.os.Build
import java.net.Inet4Address
import java.net.URI
import java.util.concurrent.atomic.AtomicReference

/** Local test origin shared by UI-started connections and the real catalogue measure. */
internal object OwnedUiProbeTarget {
    private val current=AtomicReference<String?>()
    val url:String? get()=current.get()

    fun install(context:Context,value:String):AutoCloseable {
        check(BuildConfig.DEBUG && context.packageName=="org.mcrf.client.onboardingfixture" && Build.HARDWARE=="ranchu")
        val uri=URI(value)
        val address=InetAddresses.parseNumericAddress(requireNotNull(uri.host))
        require(uri.scheme=="http" && address is Inet4Address && address.isSiteLocalAddress &&
            address.hostAddress==uri.host && uri.port in 1024..65535 && uri.userInfo==null && uri.rawQuery==null &&
            uri.rawFragment==null && uri.rawPath.matches(Regex("/[0-9a-f]{32}/ping")))
        check(current.compareAndSet(null,value))
        return AutoCloseable {current.compareAndSet(value,null)}
    }
}
