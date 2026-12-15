package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class ProbePlanTest {
    private fun node(index: Int) = ServerImport.read("socks://127.0.0.1:${18000+index}#Fixture-$index").single()
    @Test fun allTwentyOneEvenWhenOnlyTwoAreMarked() {
        val catalogue=ConnectionCatalogue("")
        val entries=(0 until 21).map(::node)
        entries.forEach { catalogue.add(it.original) }
        catalogue.setAuto(entries[0].id,true);catalogue.setAuto(entries[1].id,true)
        assertEquals(2,catalogue.autoIds().size)
        assertEquals(entries.map { it.id },ProbePlan.all(catalogue.entries()).map { it.id })
        assertEquals(21,ProbePlan.automatic(catalogue.entries(),AutoSelection.LATENCY).size)
    }
    @Test fun unstartedClearsOnlyTheRelevantBackendAndCannotProveLatency() {
        val catalogue = ConnectionCatalogue("")
        val server = node(1)
        catalogue.add(server.original)
        catalogue.recordProbe(server.id, 100, 1_000)
        catalogue.recordProbe(server.id, 200, 1_000, timedSteer = true)
        catalogue.clearProbe(server.id, timedSteer = true)
        assertFalse(catalogue.timedSteerProbes().has(server.id))
        assertEquals(100L, catalogue.probeDelay(server.id))
        catalogue.clearProbe(server.id, timedSteer = false)
        val restored = ConnectionCatalogue(catalogue.serialize())
        assertNull(restored.probeDelay(server.id))
        assertTrue(AutoSelection.proven(listOf(server), setOf(server.id), restored.probes(), 1_001).isEmpty())
    }

    @Test fun manualSingleIsNotRestrictedByAutomaticPolicy() {
        val ordinary=node(1)
        assertEquals(listOf(ordinary),ProbePlan.automatic(listOf(ordinary),AutoSelection.BS_ENGINES))
        assertEquals(listOf(ordinary),ProbePlan.all(listOf(ordinary)))
    }
    @Test fun automaticMeasuresSeventeenOrdinaryAndFourOptionalEnginesInEitherPolicy() {
        val entries=(0 until 17).map(::node)+AutoSelection.ENGINE_PRIORITY.map {kind ->ServerImport.Server("$kind://fixture",kind,kind,"fixture.invalid",443,null,null,null,JSONObject().put("type",kind))}
        for(policy in listOf(AutoSelection.LATENCY,AutoSelection.BS_ENGINES))assertEquals(21,ProbePlan.automatic(entries,policy).size)
    }
    @Test fun standaloneJsonIsExplicitlyExcludedNotReportedUnreachable() {
        val json=ServerImport.Server("json-fixture","JSON","sing-box","",0,null,null,JSONObject())
        assertEquals(listOf(node(1).id),ProbePlan.all(listOf(json,node(1))).map { it.id })
    }
    @Test fun p2ExcludedEngineNeverEntersManualOrAutomaticCatalogueProbe(){
        val excluded=ServerImport.Server("openflux://fixture","Excluded","openflux","fixture.invalid",443,null,null,null,JSONObject().put("type","openflux"))
        val ordinary=node(1)
        assertEquals(listOf(ordinary),ProbePlan.all(listOf(excluded,ordinary)))
        for(policy in listOf(AutoSelection.LATENCY,AutoSelection.BS_ENGINES))assertEquals(listOf(ordinary),ProbePlan.automatic(listOf(excluded,ordinary),policy))
    }
    @Test fun explicitly_probed_carriers_are_independent_of_the_primary_engine(){
        val entries=listOf("csqtt","qwdtt","wdtt","olcrtc","openflux").map {kind->
            ServerImport.Server("$kind://fixture",kind,kind,"fixture.invalid",443,null,null,null,JSONObject().put("type",kind))
        }
        for(primary in listOf(null,"singbox","steer")){
            assertEquals(entries,ProbePlan.all(entries,primary,explicit=true))
            assertTrue(ProbePlan.independentBatch(ProbePlan.all(entries,primary)))
            assertFalse(ProbePlan.all(entries,primary).any {it.protocol=="openflux"})
        }
        assertFalse(ProbePlan.independentBatch(entries+node(1)))
        assertFalse(ProbePlan.independentBatch(emptyList()))
    }
    @Test fun mixedVlessAndSwgRemainEligibleWithEitherPrimaryEngine(){
        val vless=ServerImport.read("vless://00000000-0000-4000-8000-000000000001@fixture.invalid:443?type=tcp#VLESS").single()
        val carriers=listOf("csqtt","qwdtt","wdtt").map {kind->
            ServerImport.Server("$kind://fixture",kind,kind,"fixture.invalid",443,null,null,null,JSONObject().put("type",kind))
        }
        val entries=listOf(vless)+carriers
        for(primary in listOf("singbox","steer"))assertEquals(entries,ProbePlan.all(entries,primary,explicit=true))
        assertFalse(ProbePlan.independentCarrier(vless.carrier))
        assertTrue(carriers.all {ProbePlan.independentCarrier(it.carrier)})
        assertTrue(ProbePlan.usesIndependentCarriers("https",false))
        assertFalse(ProbePlan.usesIndependentCarriers("http",false))
        assertFalse(ProbePlan.usesIndependentCarriers("https",true))
    }
    @Test fun mixedSteerResultsExposeOnlyCarrierDelaysForPersistence(){
        val native=SteerProbeDelays(mapOf("native" to 27L),mapOf("native" to 1L),"a".repeat(64),1L)
        val carrier=mutableMapOf("carrier" to 49L)
        val mixed=SteerCatalogueProbeDelays(native,carrier)
        carrier["carrier"]=-1L
        assertEquals(mapOf("native" to 27L,"carrier" to 49L),mixed.toMap())
        assertEquals(mapOf("carrier" to 49L),mixed.independentCarriers)
        assertThrows(IllegalArgumentException::class.java){SteerCatalogueProbeDelays(native,mapOf("native" to 49L))}
    }
    private fun carrier() = ServerImport.Server("wdtt://fixture","Carrier","wdtt","fixture.invalid",443,
        null,null,null,JSONObject().put("type","wdtt"))

    @Test fun catalogueMeasuresCarriersEvenIfPrimaryPreparationFails() {
        val ordinary = node(1)
        val carrier = carrier()
        val batches = mutableListOf<List<ServerImport.Server>>()
        val result = CatalogueProbe.measure(listOf(ordinary, carrier)) { batch ->
            batches.add(batch)
            if (batch == listOf(ordinary)) throw java.io.IOException("private diagnostic")
            mapOf(carrier.id to -1L)
        }
        assertEquals(listOf(listOf(ordinary), listOf(carrier)), batches)
        assertEquals(mapOf(carrier.id to -1L), result.delays)
        assertEquals(setOf(CatalogueProbe.Batch.PRIMARY), result.unavailable)
    }

    @Test fun catalogueKeepsNativeSteerProvenanceWhenCarrierPreparationFails() {
        val ordinary = node(1)
        val carrier = carrier()
        val native = SteerProbeDelays(mapOf(ordinary.id to 27L),mapOf(ordinary.id to 1L),"a".repeat(64),1L)
        val result = CatalogueProbe.measure(listOf(ordinary, carrier)) { batch ->
            if (batch == listOf(carrier)) throw java.io.IOException("private diagnostic")
            native
        }
        assertEquals(mapOf(ordinary.id to 27L), result.delays.toMap())
        assertTrue((result.delays as SteerCatalogueProbeDelays).independentCarriers.isEmpty())
        assertEquals(setOf(CatalogueProbe.Batch.CARRIER), result.unavailable)
    }

    @Test fun catalogueCancellationStopsTheNextBatchAndKeepsItsType() {
        val ordinary = node(1)
        val carrier = carrier()
        val stopped = java.util.concurrent.CancellationException("fixture")
        var runs = 0
        val thrown = assertThrows(java.util.concurrent.CancellationException::class.java) {
            CatalogueProbe.measure(listOf(ordinary, carrier)) {
                runs++
                throw stopped
            }
        }
        assertSame(stopped, thrown)
        assertEquals(1, runs)
    }

    @Test fun catalogueBothBatchesFailWithOnlyFixedLabels() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            CatalogueProbe.measure(listOf(node(1), carrier())) { throw java.io.IOException("private diagnostic") }
        }
        assertFalse(error.message.orEmpty().contains("private diagnostic"))
        CatalogueProbe.Batch.entries.forEach { assertTrue(error.message.orEmpty().contains(it.failure)) }
    }

    @Test fun progressCountsEveryIdOnlyOnceIncludingZeroAndFailures() {
        val ids=(0 until 21).map(::node).map { it.id }.toSet()
        var progress=ProbeProgress(ids)
        ids.forEachIndexed { index,id ->progress=progress.record(id,if(index==20)-1 else index.toLong()) }
        progress=progress.record(ids.first(),25)
        assertEquals(21,progress.total);assertEquals(21,progress.completed);assertEquals(20,progress.passed)
        assertEquals("Проверено: 21 из 21 · отвечают: 20",progress.label())
        assertThrows(IllegalArgumentException::class.java){progress.record("unrequested",1)}
    }
    @Test fun liveSnapshotsNeverChangePreviousResults() {
        val id=node(0).id
        val old=ProbeProgress(setOf(id));val next=old.record(id,37)
        assertTrue(old.results.isEmpty());assertEquals(37L,next.results[id])
    }
    @Test fun publishedProgressCannotBeChangedByItsCaller(){
        val ids=mutableSetOf("first");val values=mutableMapOf("first" to 12L)
        val progress=ProbeProgress(ids,values)
        ids.add("other");values["first"]=-1
        assertEquals(1,progress.total);assertEquals(1,progress.passed)
        assertThrows(UnsupportedOperationException::class.java){(progress.ids as MutableSet).clear()}
        assertThrows(UnsupportedOperationException::class.java){(progress.results as MutableMap).clear()}
    }
    @Test fun malformedProgressCannotInflateTheCompletedCount(){
        assertThrows(IllegalArgumentException::class.java){ProbeProgress(setOf("first"),mapOf("other" to 12L))}
        assertThrows(IllegalArgumentException::class.java){ProbeProgress(setOf("first"),mapOf("first" to -3L))}
        assertThrows(IllegalArgumentException::class.java){ProbeProgress(setOf("first")).record("first",-3)}
        val slow=ProbeProgress(setOf("first")).record("first",PingStatus.SLOW_RESPONSE)
        assertEquals(1,slow.completed)
        assertEquals(0,slow.passed)
    }
    @Test fun numericResultsSurviveReloadWithoutChangingTheMarkedPool() {
        val catalogue=ConnectionCatalogue("");val entries=(0 until 21).map(::node)
        entries.forEach { catalogue.add(it.original) };entries.take(2).forEach { catalogue.setAuto(it.id,true) }
        ProbePlan.all(catalogue.entries()).forEachIndexed { index,entry ->catalogue.recordProbe(entry.id,index.toLong(),1000) }
        val restored=ConnectionCatalogue(catalogue.serialize())
        assertEquals(21,restored.probes().length());assertEquals(2,restored.autoIds().size)
        restored.entries().forEachIndexed { index,entry ->assertEquals("$index мс",PingStatus.label(restored.probes().getJSONObject(entry.id).getLong("delay"))) }
    }
}
