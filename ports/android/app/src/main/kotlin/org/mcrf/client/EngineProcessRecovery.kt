package org.mcrf.client

import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Local owned handles only. No package-name PID sweeps or live-lock deletion. */
internal object EngineProcessRecovery {
    private val pending=AtomicInteger()
    private val failed=AtomicBoolean()
    private val epoch=java.util.concurrent.atomic.AtomicLong()
    private val executor=Executors.newFixedThreadPool(2) {job->Thread(job,"engine-recovery").apply {isDaemon=true}}
    fun running()=pending.get()!=0
    fun failure()=failed.get()
    fun ticket():Long=epoch.get().also {check(!running()){"ENGINE_PROCESS_RECOVERY_ACTIVE"}}
    fun permits(ticket:Long)=ticket==epoch.get()&&!running()
    @Synchronized fun request(context:android.content.Context) {
        if(running())return
        val app=context.applicationContext
        epoch.incrementAndGet();failed.set(false);pending.set(3)
        for(action in listOf<()->Unit>({ClientPrimaryWorker.stopAllOwned()},{NativeCarrier.stopAllOwned()}))executor.execute {
            try {action()}catch(_:Exception){failed.set(true)}finally{
                if(pending.decrementAndGet()==1) {
                    // Confirm the exact installed receipt only after owned
                    // workers dropped their kernel leases. A different APK
                    // keeps its installer barrier and real update request.
                    try {EngineUpdates.confirmPendingReceipt(app)}catch(_:Exception){failed.set(true)}
                    finally {pending.decrementAndGet()}
                }
            }
        }
    }
}
