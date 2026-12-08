package org.mcrf.client

import android.system.Os
import android.system.OsConstants
import java.io.File

/** Single-process QWDTT/WDTT owner. Never interprets provider output as a PID.
 * Discovery is read-only and requires the exact private argv and OS identity;
 * signalling rechecks the captured birth, UID, parent, executable and argv.
 * These Go transports may chdir into a child of their private runtime folder. */
internal class CarrierOwnedRoot private constructor(
    private val child:Process,
    private val root:CarrierProcessGroupProof.Root,
    private val executable:String,
    private val directory:String,
    private val arguments:List<String>
) {
    private fun current()=inspect(root.pid,executable,directory,arguments)
    fun terminate() {
        if(!child.isAlive)return
        val now=checkNotNull(current()){"CARRIER_ROOT_IDENTITY_CHANGED"}
        check(now.birth==root.birth){"CARRIER_ROOT_IDENTITY_CHANGED"}
        if(child.isAlive)Os.kill(root.pid,OsConstants.SIGKILL)
    }
    companion object {
        internal fun matches(root:CarrierProcessGroupProof.Root,hostPid:Int,uid:Int,hostUid:Int,
            actualExecutable:String,expectedExecutable:String,actualDirectory:String,expectedDirectory:String,
            actualArguments:List<String>,expectedArguments:List<String>):Boolean =
            root.pid!=hostPid&&root.parent==hostPid&&uid==hostUid&&
                actualExecutable==expectedExecutable&&
                (actualDirectory==expectedDirectory||actualDirectory.startsWith("$expectedDirectory/"))&&
                actualArguments==expectedArguments

        private fun inspect(pid:Int,executable:String,directory:String,arguments:List<String>):CarrierProcessGroupProof.Root? {
            return try {
                val uid=Os.stat("/proc/$pid").st_uid
                if(uid!=android.os.Process.myUid())return null
                val root=CarrierProcessGroupProof.stat(pid,File("/proc/$pid/stat").readText())
                if(root.parent!=android.os.Process.myPid())return null
                val argv=File("/proc/$pid/cmdline").readBytes()
                if(argv.size !in 1..16384)return null
                val actual=argv.toString(Charsets.UTF_8).split('\u0000').filter(String::isNotEmpty)
                if(matches(root,android.os.Process.myPid(),uid,android.os.Process.myUid(),
                    Os.readlink("/proc/$pid/exe"),executable,File(Os.readlink("/proc/$pid/cwd")).canonicalPath,directory,actual,arguments))root else null
            }catch(_:Exception){null} // Unreadable/vanished identity never grants permission to signal.
        }
        fun capture(child:Process,executable:File,directory:File,arguments:List<String>):CarrierOwnedRoot? {
            val exe=executable.canonicalPath;val folder=directory.canonicalPath
            // ProcessBuilder has completed exec before returning. Only our UID,
            // parent and one unique runtime/config argv can match this child.
            val found=File("/proc").listFiles().orEmpty().mapNotNull {entry->
                val pid=entry.name.toIntOrNull()?:return@mapNotNull null
                inspect(pid,exe,folder,arguments)
            }
            check(found.size<=1){"CARRIER_ROOT_AMBIGUOUS"}
            if(!child.isAlive)return null
            return CarrierOwnedRoot(child,checkNotNull(found.singleOrNull()){"CARRIER_ROOT_NOT_VERIFIED"},exe,folder,arguments.toList())
        }
    }
}
