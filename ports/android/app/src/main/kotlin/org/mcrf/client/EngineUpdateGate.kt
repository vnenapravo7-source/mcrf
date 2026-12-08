package org.mcrf.client

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Nonblocking cross-process runtime/mutation gate. Pending Android installs outlive process locks. */
object EngineUpdateGate {
    data class Pending(val token:String,val owner:String,val action:String,val kind:String,val digest:String,val bytes:Long,val requestCode:Int=0) {
        init {
            require(token.matches(Regex("[0-9a-f-]{36}"))&&owner.matches(Regex("[A-Za-z0-9_-]{1,64}")))
            require(action in setOf("apk","remove","flux")&&kind.matches(Regex("[a-z][a-z0-9-]{1,20}")))
            require(if(action=="apk")digest.matches(Regex("[0-9a-f]{64}"))&&bytes in 1..EnginePackage.MAX_BYTES else digest.isEmpty()&&bytes==0L)
            require(if(action in setOf("apk","remove"))isInstallerRequest(requestCode)else requestCode==0)
        }
        fun json()=JSONObject().put("version",1).put("token",token).put("owner",owner).put("action",action).put("kind",kind).put("digest",digest).put("bytes",bytes).put("requestCode",requestCode)

        internal fun supportsReceiptKind(knownKinds:Set<String>):Boolean =
            action in setOf("apk","remove")&&
                (kind in knownKinds||action=="remove"&&kind==EngineStorage.LEGACY_REMOVAL_KIND)

        internal fun matchesImport(request: Int, expected: EnginePackage): Boolean =
            owner == "engine_import" && action == "apk" && requestCode == request &&
                kind == expected.engine && digest == expected.sha256 && bytes == expected.bytes
    }
    private data class Shared(val channel:FileChannel,val lock:FileLock,var references:Int)
    private val shared=hashMapOf<String,Shared>()
    private val mutations=hashMapOf<String,Mutation>()
    class Usage internal constructor(private val key:String):AutoCloseable {
        private val closed=AtomicBoolean(false)
        private val retirement=RetryingEngineRelease {releaseUsage(key,closed)}
        override fun close()=retirement.close()
    }
    class Mutation internal constructor(internal val directory:File,internal val channel:FileChannel,internal val lock:FileLock,val pending:Pending):AutoCloseable {
        private val closed=AtomicBoolean(false)
        private val retirement=RetryingEngineRelease {releaseMutation(this,closed)}
        override fun close()=retirement.close()
    }
    private fun root(directory:File):File {
        // Another process may create the directory between the initial check and mkdir.
        if (!directory.isDirectory) directory.mkdir()
        require(Files.isDirectory(directory.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
        return directory.canonicalFile
    }
    private fun directory(context:Context)=root(File(context.noBackupFilesDir.canonicalFile,"engine-update-gate")).also {
        android.system.Os.chmod(it.path,0x1c0)
        val lock=File(it,"usage.lock");if(!lock.exists())lock.createNewFile()
        require(!Files.isSymbolicLink(lock.toPath()));android.system.Os.chmod(lock.path,0x180)
    }
    private fun channel(base:File):FileChannel {
        val file=File(base,"usage.lock");require(!Files.isSymbolicLink(file.toPath()))
        return FileChannel.open(file.toPath(),StandardOpenOption.CREATE,StandardOpenOption.READ,StandardOpenOption.WRITE)
    }
    private fun marker(base:File):Pending? {
        val file=File(base,"pending.json")
        require(!Files.isSymbolicLink(file.toPath()))
        if(!file.exists())return null
        require(file.isFile&&file.length() in 1..2048)
        val data=JSONObject(file.readText(Charsets.UTF_8))
        require(data.keys().asSequence().toSet()==setOf("version","token","owner","action","kind","digest","bytes","requestCode")&&data.getInt("version")==1)
        return Pending(data.getString("token"),data.getString("owner"),data.getString("action"),data.getString("kind"),data.getString("digest"),data.getLong("bytes"),data.getInt("requestCode"))
    }
    fun isInstallerRequest(request:Int)=request in 36000..65534
    private fun nextRequest(base:File):Int {
        val file=File(base,"request-sequence.json");require(!Files.isSymbolicLink(file.toPath()))
        val next=if(file.exists()){require(file.length() in 1..128);JSONObject(file.readText()).getInt("next")}else 36000
        require(isInstallerRequest(next)){"Диапазон квитанций установщика исчерпан; повторное использование старых кодов запрещено."}
        val temp=File(base,"request-sequence-${UUID.randomUUID()}.tmp");require(temp.createNewFile())
        try{FileChannel.open(temp.toPath(),StandardOpenOption.WRITE).use{out->val buffer=ByteBuffer.wrap(JSONObject().put("next",next+1).toString().toByteArray(Charsets.UTF_8));while(buffer.hasRemaining())out.write(buffer);out.force(true)}
            Files.move(temp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        }finally{temp.delete()}
        return next
    }
    private fun writeMarker(base: File, pending: Pending, prepareFile: (File) -> Unit) {
        val bytes=pending.json().toString().toByteArray(Charsets.UTF_8);require(bytes.size<=2048)
        val temp=File(base,"pending-${pending.token}.tmp");require(temp.createNewFile())
        try {
            FileChannel.open(temp.toPath(),StandardOpenOption.WRITE).use{out->val buffer=ByteBuffer.wrap(bytes);while(buffer.hasRemaining())out.write(buffer);out.force(true)}
            prepareFile(temp)
            Files.move(temp.toPath(),File(base,"pending.json").toPath(),StandardCopyOption.ATOMIC_MOVE)
        }finally{temp.delete()}
    }
    @Synchronized private fun rawUsage(base:File):Usage? {
        val key=base.path
        shared[key]?.let{if(!it.channel.isOpen||!it.lock.isValid)return null;it.references++;return Usage(key)}
        if(mutations.containsKey(key))return null
        val ch=channel(base)
        val lock=try{ch.tryLock(0,Long.MAX_VALUE,true)}catch(_:OverlappingFileLockException){null}
        if(lock==null){ch.close();return null}
        shared[key]=Shared(ch,lock,1);return Usage(key)
    }
    @Synchronized private fun releaseUsage(key:String,closed:AtomicBoolean) {
        if(closed.get())return
        val entry=shared[key]
        if(entry!=null) {
            if(entry.references>1)entry.references-- else {
                // Channel.close releases the kernel lock too. Keep the exact
                // lease registered/retryable if the close throws.
                entry.channel.close()
                check(!entry.channel.isOpen&&!entry.lock.isValid) {"ENGINE_USAGE_RELEASE_PENDING"}
                shared.remove(key)
            }
        }
        closed.set(true)
    }
    @Synchronized private fun releaseMutation(lease:Mutation,closed:AtomicBoolean) {
        if(closed.get())return
        if(mutations[lease.directory.path]===lease){
            lease.channel.close()
            check(!lease.channel.isOpen&&!lease.lock.isValid) {"ENGINE_MUTATION_RELEASE_PENDING"}
            mutations.remove(lease.directory.path)
        }
        closed.set(true)
        // Closing a process lease never removes pending.json.
    }
    @Synchronized fun acquireUsage(directory:File):Usage? {
        val base=root(directory);val lease=rawUsage(base)?:return null
        try{if(marker(base)!=null){lease.close();return null};return lease}catch(e:Exception){lease.close();throw e}
    }
    fun acquireUsage(context:Context)=acquireUsage(directory(context))
    /** Caller must hold this lease through native stop/cleanup; shared same-process calls refcount one kernel lock. */
    fun beginMutation(directory: File, owner: String, action: String, kind: String, digest: String = "", bytes: Long = 0): Mutation? =
        beginMutation(directory, owner, action, kind, digest, bytes) { }

    @Synchronized internal fun beginMutation(
        directory: File, owner: String, action: String, kind: String, digest: String, bytes: Long,
        prepareFile: (File) -> Unit
    ): Mutation? {
        val base=root(directory);if(shared.containsKey(base.path)||mutations.containsKey(base.path))return null
        val ch=channel(base);val lock=try{ch.tryLock()}catch(_:OverlappingFileLockException){null}
        if(lock==null){ch.close();return null}
        try{
            if(marker(base)!=null){lock.release();ch.close();return null}
            val pending=Pending(UUID.randomUUID().toString(),owner,action,kind,digest,bytes,if(action in setOf("apk","remove"))nextRequest(base)else 0)
            writeMarker(base, pending, prepareFile)
            return Mutation(base,ch,lock,pending).also{mutations[base.path]=it}
        }catch(e:Exception){lock.release();ch.close();throw e}
    }
    fun beginMutation(context: Context, owner: String, action: String, kind: String, digest: String = "", bytes: Long = 0) =
        beginMutation(directory(context), owner, action, kind, digest, bytes) { file ->
            android.system.Os.chmod(file.path, 0x180)
        }
    /** Reacquire an interrupted mutation's kernel lease without removing or replacing its barrier. */
    @Synchronized fun resumeMutation(directory:File,token:String):Mutation? {
        val base=root(directory)
        if(shared.containsKey(base.path)||mutations.containsKey(base.path))return null
        val ch=channel(base);val lock=try{ch.tryLock()}catch(_:OverlappingFileLockException){null}
        if(lock==null){ch.close();return null}
        try{
            val pending=marker(base)
            if(pending==null||pending.token!=token){lock.release();ch.close();return null}
            return Mutation(base,ch,lock,pending).also{mutations[base.path]=it}
        }catch(e:Exception){lock.release();ch.close();throw e}
    }
    fun resumeMutation(context:Context,token:String)=resumeMutation(directory(context),token)
    @Synchronized fun pending(directory:File):Pending? {
        val base=root(directory)
        mutations[base.path]?.let{return marker(base)}
        val usage=rawUsage(base)?:throw IllegalStateException("Движок занят изменением в другом процессе.")
        return try{marker(base)}finally{usage.close()}
    }
    fun pending(context:Context)=pending(directory(context))
    internal fun skipEngineImport(context:Context,token:String,minimumAgeMillis:Long):Boolean {
        val base=directory(context)
        return finish(base,false,{ it.token==token&&it.owner=="engine_import"&&it.action=="apk" }) { operation ->
            val created=File(base,"pending.json").lastModified()
            created>0&&System.currentTimeMillis()-created>=minimumAgeMillis&&
                EnginePackages.missing(context,setOf(operation.kind)).isEmpty()
        }!=null
    }
    fun blocksUsage(context:Context):Boolean=try{val lease=acquireUsage(context);if(lease==null)true else{lease.close();false}}catch(_:Exception){true}
    private class CompletionBusy : IllegalStateException("Движок занят изменением в другом процессе.")

    /** Only an exact verified receipt or an authoritative installer result may release the barrier. */
    @Synchronized private fun finish(
        directory: File,
        waitForLock: Boolean,
        matches: (Pending) -> Boolean,
        verified: (Pending) -> Boolean
    ): Pending? {
        val base = root(directory)
        val owned = mutations[base.path]
        if (owned != null && !matches(owned.pending)) return null
        // An old callback can arrive during a new connection with no pending marker.
        // Do not open/close a second descriptor to the inode while the shared lock is live.
        if (owned == null && shared.containsKey(base.path)) {
            if (waitForLock && marker(base)?.let(matches) == true) throw CompletionBusy()
            return null
        }
        val ch = owned?.channel ?: channel(base)
        val lock = owned?.lock ?: try {
            ch.tryLock()
        } catch (_: OverlappingFileLockException) {
            null
        }
        if (lock == null) {
            ch.close()
            if (waitForLock) throw CompletionBusy()
            return null
        }
        try {
            val pending = marker(base) ?: return null
            if (!matches(pending) || !verified(pending)) return null
            require(File(base, "pending.json").delete())
            return pending
        } finally {
            if (owned != null) owned.close() else {
                lock.release()
                ch.close()
            }
        }
    }

    fun complete(directory: File, token: String, verified: (Pending) -> Boolean): Boolean =
        finish(directory, false, { it.token == token }, verified) != null

    fun complete(context: Context, token: String, verified: (Pending) -> Boolean) =
        complete(directory(context), token, verified)

    // Called off the UI thread. Release the monitor between attempts so a
    // competing read or mutation can finish. Check the request under the lock.
    internal fun completeInstaller(directory: File, request: Int, verified: (Pending) -> Boolean): Pending? {
        require(isInstallerRequest(request))
        repeat(20) { attempt ->
            try {
                return finish(directory, true, { it.requestCode == request && it.action in setOf("apk", "remove") }, verified)
            } catch (busy: CompletionBusy) {
                if (attempt == 19) throw busy
                Thread.sleep(30)
            }
        }
        error("Unreachable installer completion")
    }

    internal fun completeInstaller(context: Context, request: Int, verified: (Pending) -> Boolean) =
        completeInstaller(directory(context), request, verified)
}

/** Operational callbacks live outside backups and survive a process restart. */
internal object EngineInstallerResults {
    private fun file(directory: File) = File(directory, "installer-results.json")
    @Synchronized fun read(directory: File): List<Pair<Int, Int>> {
        val path = file(directory)
        require(!Files.isSymbolicLink(path.toPath()))
        if (!path.exists()) return emptyList()
        require(path.isFile && path.length() in 1..16384)
        val array = org.json.JSONArray(path.readText(Charsets.UTF_8))
        require(array.length() <= 64)
        return (0 until array.length()).map { index ->
            val row = array.getJSONObject(index)
            require(row.keys().asSequence().toSet() == setOf("request", "result"))
            val request = row.getInt("request")
            require(EngineUpdateGate.isInstallerRequest(request))
            request to row.getInt("result")
        }.also { require(it.distinct().size == it.size) }
    }
    private fun write(directory: File, rows: List<Pair<Int, Int>>) {
        require(rows.size <= 64 && directory.isDirectory && !Files.isSymbolicLink(directory.toPath()))
        val destination = file(directory)
        require(!Files.isSymbolicLink(destination.toPath()))
        val array = org.json.JSONArray()
        rows.forEach { (request, result) -> array.put(JSONObject().put("request", request).put("result", result)) }
        val temporary = File(directory, "installer-results-${UUID.randomUUID()}.tmp")
        require(temporary.createNewFile())
        try {
            FileChannel.open(temporary.toPath(), StandardOpenOption.WRITE).use { channel ->
                val bytes = ByteBuffer.wrap(array.toString().toByteArray(Charsets.UTF_8))
                while (bytes.hasRemaining()) channel.write(bytes)
                channel.force(true)
            }
            Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { temporary.delete() }
    }
    @Synchronized fun add(directory: File, result: Pair<Int, Int>) {
        require(EngineUpdateGate.isInstallerRequest(result.first))
        val rows = read(directory)
        if (result !in rows) write(directory, rows + result)
    }
    @Synchronized fun remove(directory: File, result: Pair<Int, Int>) {
        write(directory, read(directory).filterNot { it == result })
    }
}
