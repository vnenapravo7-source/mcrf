package org.mcrf.client

import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** sing-box shares a worker. Steer uses one fresh process per active check. */
internal object ProbeConcurrency {
    const val ORDINARY=28
    const val STEER=8
    const val INDEPENDENT_CARRIERS=4
    const val INDEPENDENT_CARRIER_START_MILLIS=15_000L
    const val LIVE_CONTROLS=4
    const val NATIVE_HEALTH_MILLIS=10_000
    const val HEALTH_REPLY_MARGIN_MILLIS=3_000L
    fun controls(probe:Boolean)=if(probe)ORDINARY else LIVE_CONTROLS
    private fun waves(count:Int,parallelism:Int):Long {
        require(count>=0)
        return (count.toLong()+parallelism-1)/parallelism
    }
    fun budgetMillis(count:Int):Long =
        (NATIVE_HEALTH_MILLIS+HEALTH_REPLY_MARGIN_MILLIS+1_000)*waves(count,ORDINARY)

    fun steerWorkers(parallel: Boolean) = if (parallel) STEER else 1
    // Include physical DNS, cold process startup, HTTPS and the worker death barrier.
    fun steerBudgetMillis(count: Int, parallel: Boolean) = 45_000L * waves(count, steerWorkers(parallel))

    fun carrierBudgetMillis(count:Int):Long =90_000L*waves(count,INDEPENDENT_CARRIERS)

    /** Each slot has a single owner until its last worker has actually exited.
     * Drain submitted jobs even on partial submission, failure or interruption. */
    fun <T> runQueue(pool: ExecutorService, items: List<T>, width: Int, cancelled: () -> Boolean,
                     measure: (Int, T) -> Unit) {
        require(width > 0)
        val next = AtomicInteger()
        val failed = AtomicBoolean()
        val jobs = ArrayList<Future<*>>()
        try {
            repeat(minOf(width, items.size)) { slot ->
                jobs.add(pool.submit {
                    try {
                        while (!failed.get() && !cancelled()) {
                            val index = next.getAndIncrement()
                            if (index >= items.size) break
                            measure(slot, items[index])
                        }
                    } catch (error: Throwable) {
                        failed.set(true)
                        throw error
                    }
                })
            }
        } catch (error: Throwable) {
            failed.set(true)
            throw error
        } finally {
            var failure: Exception? = null
            var interrupted = Thread.interrupted()
            for (job in jobs) while (true) {
                try { job.get(); break }
                catch (_: InterruptedException) { interrupted = true }
                catch (error: Exception) { failure = failure ?: error; break }
            }
            if (interrupted) Thread.currentThread().interrupt()
            failure?.let { throw it }
        }
    }
}
