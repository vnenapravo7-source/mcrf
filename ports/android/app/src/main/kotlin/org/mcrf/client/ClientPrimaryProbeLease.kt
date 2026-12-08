package org.mcrf.client

import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.TimeUnit

/** Both the app and :probe can bind the single :primaryProbe component. */
internal object ClientPrimaryProbeLease {
    private val owned=hashMapOf<File,FileChannel>()

    fun acquire(directory:File):AutoCloseable {
        val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3)
        do {
            tryAcquire(directory)?.let {return it}
            Thread.sleep(25)
        }while(System.nanoTime()<deadline)
        error("PRIMARY_WORKER_COMPONENT_BUSY")
    }

    @Synchronized internal fun tryAcquire(directory:File):AutoCloseable? {
        val file=File(directory.canonicalFile,"primary-probe-slot.lock")
        // Avoid opening a second channel for the same lock in this process.
        if(file in owned)return null
        val channel=FileChannel.open(file.toPath(),StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)
        try {
            if(channel.tryLock()==null){channel.close();return null}
            owned[file]=channel
            return AutoCloseable {release(file,channel)}
        }catch(error:Throwable){channel.close();throw error}
    }

    @Synchronized private fun release(file:File,channel:FileChannel) {
        if(owned[file]!==channel)return
        try {
            channel.close()
        } finally {
            if(!channel.isOpen)owned.remove(file)
        }
    }
}
