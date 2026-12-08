package org.mcrf.client

/** Measurement scope is independent of the marked automatic-selection pool. */
object ProbePlan {
    private val independentKinds=setOf("csqtt","qwdtt","wdtt","openflux","olcrtc")
    internal fun independentCarrier(profile:org.json.JSONObject?)=profile?.optString("type") in independentKinds
    internal fun independentBatch(entries:List<ServerImport.Server>)=
        entries.isNotEmpty()&&entries.all {it.configuration==null&&independentCarrier(it.carrier)}
    internal fun usesIndependentCarriers(scheme:String?,providerDiagnostic:Boolean) =
        scheme=="https"&&!providerDiagnostic
    fun supports(entry: ServerImport.Server) = entry.protocol !in AutoSelection.AUTOMATIC_EXCLUDED && entry.configuration == null && (!entry.needsEngine() || entry.carrier != null)
    fun all(entries: List<ServerImport.Server>) = entries.filter(::supports)
    fun all(entries:List<ServerImport.Server>,choice:String?)=
        all(entries,choice,explicit=false)
    internal fun all(entries:List<ServerImport.Server>,choice:String?,explicit:Boolean):List<ServerImport.Server> {
        val allowed=if(explicit&&independentBatch(entries))entries else all(entries)
        return if(choice=="steer")allowed.filter {independentCarrier(it.carrier)||SteerAutomaticPool.compatible(it)}else allowed
    }
    fun automatic(entries: List<ServerImport.Server>, policy: String): List<ServerImport.Server> {
        require(policy in setOf(AutoSelection.LATENCY,AutoSelection.BS_ENGINES))
        // Policy limits selection, never the initial measurement of the catalogue.
        return all(entries)
    }
}

/** Keep the catalogue's independent HTTPS checks usable when either engine path is unavailable. */
internal object CatalogueProbe {
    enum class Batch(val failure: String) {
        PRIMARY("Проверка через основной движок не завершилась"),
        CARRIER("Проверка через дополнительные движки не завершилась")
    }

    data class Result(val delays: Map<String, Long>, val unavailable: Set<Batch> = emptySet())

    fun measure(entries: List<ServerImport.Server>, run: (List<ServerImport.Server>) -> Map<String, Long>): Result {
        val (carriers, primary) = entries.partition { ProbePlan.independentCarrier(it.carrier) }
        if (carriers.isEmpty() || primary.isEmpty()) return Result(run(entries))
        val unavailable = linkedSetOf<Batch>()
        fun sample(batch: Batch, nodes: List<ServerImport.Server>): Map<String, Long> = try {
            run(nodes)
        } catch (error: java.util.concurrent.CancellationException) {
            throw error
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw error
        } catch (_: Exception) {
            unavailable.add(batch)
            emptyMap()
        }
        val primaryDelays = sample(Batch.PRIMARY, primary)
        val carrierDelays = sample(Batch.CARRIER, carriers)
        require(unavailable.size < 2) { unavailable.joinToString(". ") { it.failure } + ". Предыдущие результаты сохранены." }
        val delays = if (primaryDelays is SteerProbeDelays) SteerCatalogueProbeDelays(primaryDelays, carrierDelays)
            else primaryDelays + carrierDelays
        return Result(delays, unavailable)
    }
}

/** A completed result, including failure, is counted once for its requested server ID. */
class ProbeProgress(ids: Set<String>, results: Map<String, Long> = emptyMap()) {
    val ids:Set<String> = java.util.Collections.unmodifiableSet(LinkedHashSet(ids))
    val results:Map<String,Long> = java.util.Collections.unmodifiableMap(LinkedHashMap(results))
    init {require(this.results.keys.all {it in this.ids}&&this.results.values.all {it>=PingStatus.SLOW_RESPONSE}) {"Некорректный результат проверки серверов."}}
    val total get() = ids.size
    val completed get() = results.size
    val passed get() = results.values.count { it >= 0 }
    fun record(id: String, delay: Long): ProbeProgress {
        require(id in ids) { "Получен результат для неизвестного сервера." }
        require(delay>=PingStatus.SLOW_RESPONSE) {"Некорректная задержка сервера."}
        return ProbeProgress(ids, results + (id to delay))
    }
    fun label() = "Проверено: $completed из $total · отвечают: $passed"
}
