package org.mcrf.client

import android.content.Context
import java.io.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ClientEvents {
    // Keep a bounded append reserve so reaching the read limit cannot cause an
    // atomic rewrite of the entire journal for each new event.
    private const val COMPACT_AT_BYTES=LogRetention.MAX_BYTES+128*1024
    private val profile = Regex("(?i)(?:socks|socks5|tuic|anytls|naive|ssh|sstp|s3bypass|s3-bypass|fedarisha|vless|vmess|trojan|ss|openflux|csqtt|wdtt|qwdtt|dnstt|olcrtc|mcrf|happ|wireguard|wg|awg|v2raytun)://[^\\s]+")
    private val authorization = Regex("(?i)(authorization[\\\"']?\\s*[:=]\\s*[\\\"']?)(?:Bearer|Basic)\\s+[^\\s,;\\\"']+")
    private val userInfo = Regex("(?i)(https?://)[^/\\s@]+@")
    private val secret = Regex("(?i)(password|token|secret|uuid|private_key|authorization)([\\\"']?\\s*[=:]\\s*[\\\"']?)[^\\s,;\\\"']+")
    private val query = Regex("(https?://[^\\s?]+)\\?[^\\s]+")
    private val dnsKey = Regex("""(?i)(encryption_key["']?\s*[:=]\s*)(?:"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|[^\r\n,;]+)""")
    private val storageSecret=Regex("""(?i)(access_?key(?:_?id)?|secret_?key|aws_?secret_?access_?key|aws_?access_?key_?id|socks_pass|pass|credential|signature|x-amz-(?:credential|signature|security-token))(["']?\s*[=:]\s*["']?)[^\s,;"']+""")
    private var lastPrunedAt=0L
    private var lastPrunedPath=""
    private val logMonitor=Any()
    private fun <T> locked(context:Context,operation:()->T):T=synchronized(logMonitor) {
        // FileChannel serializes processes. Static and instance writers also need one JVM monitor.
        RandomAccessFile(File(context.filesDir,"client.log.lock"),"rw").use {lock->
            lock.channel.lock().use {operation()}
        }
    }
    private fun tail(file:File):String {
        if(!file.exists())return ""
        return RandomAccessFile(file,"r").use {input->
            val offset=(input.length()-LogRetention.MAX_BYTES).coerceAtLeast(0);input.seek(offset)
            val bytes=ByteArray((input.length()-offset).toInt());input.readFully(bytes)
            val text=bytes.toString(Charsets.UTF_8)
            if(offset>0)text.substringAfter('\n',"")else text
        }
    }
    private fun pruneLocked(context:Context,force:Boolean,now:Long):String {
        val file=File(context.filesDir,"client.log")
        val retained=LogRetention.retain(tail(file),LogRetention.selected(context),now)
        if(file.exists()&&(force||needsCompaction(file,now))){
            val atomic=android.util.AtomicFile(file);val output=atomic.startWrite()
            try{output.write(retained.toByteArray(Charsets.UTF_8));atomic.finishWrite(output)}catch(error:Exception){atomic.failWrite(output);throw error}
            lastPrunedAt=now;lastPrunedPath=file.path
        }
        return retained
    }
    private fun needsCompaction(file:File,now:Long)=file.length()>COMPACT_AT_BYTES||
        lastPrunedPath!=file.path||now<lastPrunedAt||now-lastPrunedAt>=60_000
    @JvmStatic fun prune(context:Context){locked(context){pruneLocked(context,true,System.currentTimeMillis())}}
    @JvmStatic fun redact(text: String?): String = (text ?: "")
        .replace(profile, "[профиль скрыт]")
        .let(DiagnosticSecrets::redact)
        .replace(authorization, "\$1[скрыто]")
        .replace(userInfo, "\$1[скрыто]@")
        .replace(dnsKey){match->match.groupValues[1]+"[скрыто]"}
        .replace(secret, "\$1\$2[скрыто]")
        .replace(storageSecret){match->match.groupValues[1]+match.groupValues[2]+"[скрыто]"}
        .replace(query, "\$1?[параметры скрыты]")
    @JvmStatic fun record(context: Context, source: String, message: String?) {
        try {
            val clean = redact(message).replace('\r', ' ').replace('\n', ' ').take(2000)
            val safeSource = redact(source).replace('\r', ' ').replace('\n', ' ').take(80)
            val line = "${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date())} [$safeSource] $clean\n"
            append(context,line)
        } catch (_: IOException) { }
    }
    private fun append(context:Context,lines:String) {
        val file=File(context.filesDir,"client.log")
        val bytes=lines.toByteArray(Charsets.UTF_8)
        locked(context) {
            FileOutputStream(file,true).use {it.write(bytes)}
            val now=System.currentTimeMillis()
            if(needsCompaction(file,now))pruneLocked(context,true,now)
        }
    }
    @JvmStatic @Throws(IOException::class) fun read(context: Context): String {
        return locked(context){pruneLocked(context,false,System.currentTimeMillis())}
    }
    /** One bounded append for an ordered routing snapshot, rather than hundreds of file locks. */
    internal fun recordBatch(context:Context,source:String,messages:List<String>) {
        try {
            val stamp=SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.ROOT).format(Date())
            val safeSource=redact(source).replace('\r',' ').replace('\n',' ').take(80)
            val batch=buildString {
                for(message in messages.take(2048)) {
                    if(length>=256_000)break
                    append(stamp).append(" [").append(safeSource).append("] ")
                    append(redact(message).replace('\r',' ').replace('\n',' ').take(2000)).append('\n')
                }
            }
            if(batch.isNotEmpty())append(context,batch)
        } catch(_:IOException) { }
    }
}
