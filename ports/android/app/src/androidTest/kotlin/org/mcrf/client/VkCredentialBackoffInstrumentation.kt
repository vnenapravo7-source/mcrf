package org.mcrf.client

import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.SystemClock
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Offline sidecar fixture: fresh private cache directory ONLY. No Activity,
 * profiles, VK session, VPN, native engine or provider operations. */
class VkCredentialBackoffInstrumentation:Instrumentation() {
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);start()}
    override fun onStart() {
        val result=Bundle();var root:File?=null;var code=0
        try {
            check(targetContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE!=0)
            val sandbox=File(targetContext.cacheDir,"vk-backoff-fixture-${UUID.randomUUID()}")
            check(sandbox.mkdir());root=sandbox
            val isolated=object:ContextWrapper(targetContext){
                override fun getFilesDir()=sandbox
                override fun getApplicationContext():Context=this
            }
            val store=VkCredentialBackoffStore(isolated)
            val file=File(sandbox,"vk-credential-backoff-v1")
            // First-ever observation interrupted before publication: no base or
            // backup exists. A lone .new must NOT mean permission to retry VK.
            val first=AtomicFile(file).startWrite();first.write(byteArrayOf(1,2,3));first.close()
            if(android.os.Build.VERSION.SDK_INT>=30) {
                check(!file.exists()&&!File(file.path+".bak").exists()&&File(file.path+".new").exists())
            }
            try{store.current();error("first-write crash failed open")}catch(_:IOException){}
            result.putBoolean("firstWriteCrashFailsClosed",true)
            RandomAccessFile(file,"rw").use {it.seek(16);it.writeLong(SystemClock.elapsedRealtime()-1)}
            check(store.current()==null)
            store.observe(VkCredentialLimit(VkCredentialLimit.Kind.FLOOD,60))
            check(requireNotNull(store.current()).seconds in 590..600)
            // Emulate a crash before atomic commit. Previously valid pause wins.
            val abandoned=AtomicFile(file).startWrite()
            abandoned.write(byteArrayOf(1,2,3));abandoned.close()
            check(requireNotNull(store.current()).seconds in 590..600)
            result.putBoolean("atomicPreviousPausePreserved",true)

            // Corrupt metadata is a bounded local repair pause, NOT permission
            // to make another VK request, and NOT reported as an actual VK reply.
            file.writeBytes(byteArrayOf(1,2,3))
            try{store.current();error("corrupt state failed open")}catch(_:IOException){}
            check(file.length()==28L)
            RandomAccessFile(file,"r").use {it.seek(2);check(it.readUnsignedShort()==1)}
            result.putBoolean("corruptStateFailsClosed",true)
            // Expire only the owned fixture pause to prove recovery is bounded.
            RandomAccessFile(file,"rw").use {it.seek(16);it.writeLong(SystemClock.elapsedRealtime()-1)}
            check(store.current()==null)
            result.putBoolean("recoveryExpires",true)

            store.observe(VkCredentialLimit(VkCredentialLimit.Kind.RATE,30))
            RandomAccessFile(file,"rw").use {it.seek(4);val old=it.readInt();it.seek(4);it.writeInt(old+1)}
            check(requireNotNull(store.current()).seconds in 590..600)
            result.putBoolean("changedBootRebased",true)

            val held=CountDownLatch(1);val release=CountDownLatch(1)
            val holder=Thread {
                RandomAccessFile(File(sandbox,"vk-credential-backoff-v1.lock"),"rw").use {owner->
                    owner.channel.lock().use {held.countDown();release.await(2,TimeUnit.SECONDS)}
                }
            }.apply {isDaemon=true;start()}
            check(held.await(1,TimeUnit.SECONDS))
            val started=SystemClock.elapsedRealtime()
            try {
                try{store.current();error("contended state failed open")}catch(_:IOException){}
                check(SystemClock.elapsedRealtime()-started<1500)
            }finally {release.countDown();holder.join(1000)}
            result.putBoolean("contendedLockBounded",true)
            result.putBoolean("providerTraffic",false)
            result.putString("result","PASS_OFFLINE_SIDECAR")
            code=-1
        }catch(_:Throwable){
            result.putString("result","FAILED_OFFLINE_SIDECAR")
            code=0 // Never emit exception/file contents.
        }finally {
            // Exact files created above, confined to the fresh fixture root.
            root?.let {directory->
                for(name in listOf("vk-credential-backoff-v1","vk-credential-backoff-v1.bak","vk-credential-backoff-v1.new","vk-credential-backoff-v1.lock")) {
                    val owned=File(directory,name)
                    if(owned.canonicalFile.parentFile==directory.canonicalFile)owned.delete()
                }
                directory.delete()
            }
        }
        finish(code,result)
    }
}
