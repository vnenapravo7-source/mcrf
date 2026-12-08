package org.mcrf.client

import java.util.concurrent.ConcurrentHashMap

/** Retains the exact retiring run until its owner has acknowledged death and every
 * dependent close has returned. Exceptions are pending cleanup, never success.
 * The caller supplies a surviving off-UI retry loop; this class owns no threads.
 */
class ClientPrimaryRetirement<T : Any>(
    val owner: T?,
    private val requestStop: () -> Unit,
    private val retireCallbacks: () -> Unit,
    private val closeOwner: (T) -> Unit,
    dependents: List<() -> Unit>,
    private val completed: () -> Unit
) {
    private val dependents=dependents.toList()
    private var stopRequested=false
    private var callbacksRetired=false
    private var ownerClosed=false
    private var dependentIndex=0
    @Volatile var complete=false
        private set
    @Volatile var attempts=0
        private set
    @Volatile var pendingStep="request_stop"
        private set
    @Volatile var failureType:String?=null
        private set
    init { pending.add(this) }

    /** A close step must be idempotent/retryable when it throws. No subsequent
     * resource, completion callback or global admission is released on failure.
     */
    @Synchronized fun attempt():Boolean {
        if(complete)return true
        attempts++
        try {
            if(!stopRequested){pendingStep="request_stop";requestStop();stopRequested=true}
            if(!callbacksRetired){pendingStep="callbacks";retireCallbacks();callbacksRetired=true}
            if(!ownerClosed){pendingStep="owner";owner?.let(closeOwner);ownerClosed=true}
            while(dependentIndex<dependents.size){pendingStep="dependent_$dependentIndex";dependents[dependentIndex]();dependentIndex++}
            pendingStep="completion"
            completed()
            complete=true
            pending.remove(this)
            failureType=null
            return true
        }catch(error:Exception){
            failureType=error.javaClass.simpleName
            if(error is InterruptedException)Thread.currentThread().interrupt()
            return false
        }
    }

    fun retryDelayMillis():Long=100L.shl((attempts-1).coerceIn(0,5)).coerceAtMost(3200L)

    companion object {
        // Process-wide: a replacement Service cannot start while a destroyed
        // instance still owns an unacknowledged worker or dependent resources.
        private val pending=ConcurrentHashMap.newKeySet<ClientPrimaryRetirement<*>>()
        @JvmStatic fun hasPending():Boolean=pending.isNotEmpty()
    }
}
