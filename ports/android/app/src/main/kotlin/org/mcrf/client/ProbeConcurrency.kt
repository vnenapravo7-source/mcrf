package org.mcrf.client

/** Network-bound URL tests share one probe worker; live connection control keeps its own budget. */
internal object ProbeConcurrency {
    const val ORDINARY=28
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

    fun carrierBudgetMillis(count:Int):Long =90_000L*waves(count,INDEPENDENT_CARRIERS)
}
