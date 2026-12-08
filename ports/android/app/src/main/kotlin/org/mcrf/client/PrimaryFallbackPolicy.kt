package org.mcrf.client

/** Bounded retry without protocol substitution or a permanent preference change. */
object PrimaryFallbackPolicy {
    const val KEY="primaryFallbackEnabled"
    const val ORDER_KEY="primaryFallbackOrder"
    const val NO_RESERVE="none"
    private const val VPN_IDLE_CHECK_DELAY_MS = 2_000L
    private const val XRAY_EXIT_IDLE_CHECK_DELAY_MS = 3_000L
    private const val VPN_IDLE_RECHECK_MS = 5_000L

    internal fun idleCheckDue(now: Long, lastReceivedAt: Long, lastProbeAt: Long?, usesXrayExit: Boolean): Boolean {
        val idleDelay = if (usesXrayExit) XRAY_EXIT_IDLE_CHECK_DELAY_MS else VPN_IDLE_CHECK_DELAY_MS
        return now - lastReceivedAt >= idleDelay &&
            (lastProbeAt == null || now - lastProbeAt >= VPN_IDLE_RECHECK_MS)
    }

    private fun configuredReserves(saved: String): List<String>? {
        if (saved==NO_RESERVE) return emptyList()
        val configured = saved.split(',')
        val known = ClientPrimaryCorePolicy.Core.values().map { it.id }
        return configured.takeIf { it.size <= 2 && it.distinct() == it && it.all(known::contains) }
    }

    internal fun validStoredOrder(saved: String): Boolean = saved.isEmpty() || configuredReserves(saved)!=null

    fun order(primary: String, saved: String): List<String> {
        val main = ClientPrimaryCorePolicy.Core.parse(primary)
        val defaults = when (main) {
            ClientPrimaryCorePolicy.Core.SINGBOX -> listOf(ClientPrimaryCorePolicy.Core.STEER.id)
            ClientPrimaryCorePolicy.Core.STEER -> listOf(ClientPrimaryCorePolicy.Core.SINGBOX.id)
            else -> emptyList()
        }
        val reserve = configuredReserves(saved) ?: defaults
        return listOf(primary) + reserve.filter { it != primary }
    }
    /** An opted-in backup is not permission to bypass a rejected trust policy
     * or restart cancelled work. Preserve the original typed failure for UI. */
    fun canRetryFailure(error:Throwable):Boolean {
        var current:Throwable?=error;val seen=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable,Boolean>())
        repeat(16){
            val value=current?:return true
            if(!seen.add(value))return false
            if(value is NativeDefaultExit.RecoveryChanged)return false
            if(value is SecurityException||value is InterruptedException||value is java.util.concurrent.CancellationException)return false
            if(value is java.security.cert.CertificateException||value is java.security.cert.CertPathValidatorException||
                value is javax.net.ssl.SSLPeerUnverifiedException||ClientPrimaryPreparationFailure.blocksRetryCode(value.message)||
                CarrierFailureDetail.hasVkAuthenticationDenial(value.message.orEmpty()))return false
            current=value.cause
        }
        return current==null
    }
    internal fun failedVpnTraffic(results: List<DiagnosticResult>): Boolean =
        results.size == 2 && results.map { it.targetId }.toSet() == setOf("google-site", "cloudflare-site") &&
            results.all { result ->
                result.state == DiagnosticState.ERROR && result.issue in setOf(
                    DiagnosticIssue.DNS_FAILED, DiagnosticIssue.CONNECT_FAILED, DiagnosticIssue.TIMEOUT
                ) && result.evidence.any { evidence ->
                    evidence.state == DiagnosticState.ERROR &&
                        evidence.stage in setOf(DiagnosticStage.DNS, DiagnosticStage.CONNECT, DiagnosticStage.TLS, DiagnosticStage.HTTP)
                }
            }
    fun alternate(primary:String,enabled:Boolean,wireGuard:Boolean,fixture:Boolean,cancelled:Boolean,alreadyRetried:Boolean):String? {
        require(primary in setOf("singbox","steer"))
        val order = if (primary == "steer") listOf("steer", "singbox") else listOf("singbox", "steer")
        val attempted = if (alreadyRetried) order else listOf(primary)
        return next(order, attempted, enabled, wireGuard, fixture, cancelled)
    }

    /** The caller freezes the approved primary order for the session and verifies identity
     * and full profile compatibility before starting each returned candidate. */
    fun next(
        order: List<String>,
        attempted: List<String>,
        enabled: Boolean,
        wireGuard: Boolean,
        fixture: Boolean,
        cancelled: Boolean,
    ): String? {
        require(order.isNotEmpty() && order.distinct().size == order.size)
        order.forEach { ClientPrimaryCorePolicy.Core.parse(it) }
        require(attempted.isNotEmpty() && attempted == order.take(attempted.size))
        if (!enabled || wireGuard || fixture || cancelled) return null
        return order.getOrNull(attempted.size)
    }
    /** Retirement must really finish before a replacement may use the tunnel. */
    fun <T> handover(retire:()->Unit,cancelled:()->Boolean,start:()->T):T {
        retire()
        check(!cancelled()) {"Подключение отменено"}
        return start()
    }
}
