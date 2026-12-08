package org.mcrf.client

import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One bounded run per engine generation. No direct fallback, VPN mutation or failover. */
internal class TrafficStartupDiagnostics(
    private val live: () -> Boolean,
    private val emit: (String) -> Unit,
    private val native: ((String, Int) -> TrafficProbeOutcome)?,
    private val proxy: () -> ServiceProbe?,
    startDelayMs: Long = 1500,
    private val carrier: ((Int) -> String?)? = null,
    private val systemVpn: (() -> ServiceProbe?)? = null,
    private val onVpnTrafficFailure: (() -> Unit)? = null,
    private val vpnOnly: Boolean = false,
    private val nativeCarrierCheck: ((Int) -> Long)? = null
) : AutoCloseable {
    private val token = DiagnosticCancellation(30_000)
    private val executor = Executors.newSingleThreadScheduledExecutor {task -> Thread(task,"mcrf-traffic-check").apply {isDaemon=true}}
    private val task = executor.schedule({try {run()} finally {executor.shutdown()}},startDelayMs,TimeUnit.MILLISECONDS)
    val running: Boolean get() = !task.isDone
    private fun current() {token.check();if(!live())throw java.util.concurrent.CancellationException()}
    private fun record(message:String) {current();emit(message)}
    private fun checkCarrier() {
        current()
        val evidence = carrier?.invoke(minOf(4000,token.remainingMs())) ?: return
        record("Контроль через локальный SOCKS транспорта · $evidence. Системный вход VPN проверяется отдельно.")
    }
    private fun checkSystemVpn(): Boolean {
        if(systemVpn==null)return false
        val bound=systemVpn.invoke()
        if(bound==null) {
            if(!vpnOnly)record("Вход системного VPN · проверка пропущена: у MCRF нет доступного активного VPN с подтверждённым владельцем.")
            return false
        }
        return checkVpnTargets(DiagnosticsPipeline(bound))
    }

    private fun checkVpnTargets(probe: ServiceProbe): Boolean {
        val targets = listOf("google-site", "cloudflare-site").mapNotNull(ServiceTestCatalog::find)
        val workers = Executors.newFixedThreadPool(2) { task ->
            Thread(task, "mcrf-failover-check").apply { isDaemon = true }
        }
        try {
            return withDiagnosticBudget(token, 6_000) { checks ->
                val completed = ExecutorCompletionService<DiagnosticResult>(workers)
                targets.forEach { target ->
                    completed.submit {
                        current()
                        withDiagnosticBudget(checks, 5_000) { child ->
                            probe.execute(DiagnosticRequest(target, DiagnosticPath.DIRECT), child)
                        }
                    }
                }
                val results = mutableListOf<DiagnosticResult>()
                repeat(targets.size) {
                    current()
                    val result = completed.poll(checks.remainingMs().toLong(), TimeUnit.MILLISECONDS)?.get()
                        ?: return@withDiagnosticBudget false
                    if (result.state == DiagnosticState.CANCELLED || result.issue == DiagnosticIssue.PATH_CHANGED) {
                        return@withDiagnosticBudget false
                    }
                    if(!vpnOnly)record("Вход системного VPN · ${diagnosticEvidence(result)}")
                    if (result.state == DiagnosticState.AVAILABLE) {
                        if(!vpnOnly)record("Итог проверки сайтов: системный VPN передал HTTPS-запрос и получил ответ.")
                        return@withDiagnosticBudget true
                    }
                    results += result
                }
                if(!vpnOnly)record("Итог проверки сайтов: ошибка через системный VPN; уточняем этап на входе и выходе движка.")
                if (PrimaryFallbackPolicy.failedVpnTraffic(results)) {
                    current()
                    onVpnTrafficFailure?.invoke()
                }
                false
            }
        } finally {
            workers.shutdownNow()
        }
    }

    private fun run() {
        try {
            if(vpnOnly) { checkSystemVpn(); return }
            record("Проверка передачи данных после запуска. Контрольные запросы не доказывают работу всех сайтов или отсутствие утечек.")
            if(checkSystemVpn())return
            nativeCarrierCheck?.let { check ->
                current()
                val delay = try { check(minOf(4000, token.remainingMs())) }
                    catch(_:InterruptedException) { throw java.util.concurrent.CancellationException() }
                    catch(error:java.util.concurrent.CancellationException) { throw error }
                    catch(_:Exception) { -1L }
                record(if(delay>=0) "Выход через БС · HTTPS по IP ответил за $delay мс. Разрешение имён проверяется отдельно."
                    else "Выход через БС · HTTPS по IP не подтверждён.")
            }
            if(native != null) {
                record("Проверяем выход по умолчанию движка; это не проверка входа TUN и отдельных правил маршрутизации.")
                for((index,url) in listOf("https://www.gstatic.com/generate_204","https://www.cloudflare.com/cdn-cgi/trace").withIndex()) {
                    current()
                    val outcome = try {native.invoke(url,minOf(5000,token.remainingMs()))}
                        catch(_:InterruptedException) {throw java.util.concurrent.CancellationException()}
                        catch(_:java.util.concurrent.CancellationException) {throw java.util.concurrent.CancellationException()}
                        catch(_:Exception) {TrafficProbeOutcome("UNKNOWN")}
                    record("Контрольный узел ${index+1}, выход по умолчанию: ${if(outcome.successful)"успех" else "ошибка"} · ${outcome.description}.")
                    if(outcome.successful)break
                }
            }
            current()
            val currentProxy = proxy()
            if(currentProxy == null) {
                record("Путь приложений через текущие правила отдельно не проверен: локальный диагностический вход не открыт. Проверка TUN не выполнена; прямой запрос вместо VPN не использовался.")
                checkCarrier()
                return
            }
            val probe = DiagnosticsPipeline(currentProxy)
            for(id in listOf("google-site","cloudflare-site")) {
                current()
                val target = ServiceTestCatalog.find(id) ?: continue
                val result = withDiagnosticBudget(token,5000) {child ->
                    probe.execute(DiagnosticRequest(target,DiagnosticPath.CURRENT_MCRF),child)
                }
                if(result.state == DiagnosticState.CANCELLED || result.issue == DiagnosticIssue.PATH_CHANGED)return
                record("Текущие правила через локальный вход · ${diagnosticEvidence(result)}. Вход TUN и выход именно через выбранный сервер этим не проверены.")
                if(result.state == DiagnosticState.AVAILABLE)return
            }
            checkCarrier()
        } catch(_:java.util.concurrent.CancellationException) {
            // Session retired: an old result must never describe its replacement.
        } catch(_:java.net.SocketTimeoutException) {
            if(!vpnOnly&&live())emit("Проверка передачи данных: истекло общее время проверки; причина отсутствия ответа не установлена.")
        } catch(_:Exception) {
            if(!vpnOnly&&live())emit("Проверка передачи данных не завершена: диагностический путь недоступен; причина отсутствия трафика не установлена.")
        }
    }
    override fun close() {token.cancel();task.cancel(true);executor.shutdownNow()}

    companion object {
        internal fun diagnosticEvidence(result:DiagnosticResult):String = buildString {
            append(result.targetId).append(" · ")
            append(if(result.state==DiagnosticState.AVAILABLE)"ответ получен" else "ошибка")
            append(" · ").append(result.state.name).append('/').append(result.issue.name)
            result.elapsedMs?.let {append(" · всего ").append(it).append(" мс")}
            result.dnsScope?.let {append(" · DNS ").append(it.name)}
            result.dnsFailure?.let {append(" · DNS ").append(it.name)}
            result.proxyFailure?.let {append(" · SOCKS ").append(it.name)}
            for(item in result.evidence.take(16)) {
                append(" | ").append(item.stage.name).append('=').append(item.state.name)
                if(item.issue!=DiagnosticIssue.NONE)append('/').append(item.issue.name)
                item.elapsedMs?.let {append(" ").append(it).append(" мс")}
                item.httpStatus?.let {append(" HTTP ").append(it)}
                item.ipv4Answers?.let {append(" A=").append(it)}
                item.ipv6Answers?.let {append(" AAAA=").append(it)}
                item.dnsRcode?.let {append(" RCODE=").append(it)}
            }
        }
    }
}
