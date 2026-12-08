package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

object EngineUpdateGateFixture {
    @JvmStatic fun main(args:Array<String>) {
        val root=File(args[0])
        val lease:AutoCloseable=when(args[1]){
            "usage"->requireNotNull(EngineUpdateGate.acquireUsage(root))
            "resume"->requireNotNull(EngineUpdateGate.resumeMutation(root,requireNotNull(EngineUpdateGate.pending(root)).token))
            else->requireNotNull(EngineUpdateGate.beginMutation(root,"fixture","apk","xray","a".repeat(64),17))
        }
        try{println("READY");System.out.flush();while(true)Thread.sleep(1000)}finally{lease.close()}
    }
}

class EngineUpdateGateTest {
    @Test fun legacyAggregateHasOnlyRemovalReceiptsAndUnknownKindsStayBlocked() {
        fun ticket(action:String,kind:String)=EngineUpdateGate.Pending(java.util.UUID.randomUUID().toString(),"fixture",action,kind,
            if(action=="apk")"a".repeat(64)else"",if(action=="apk")17L else 0L,if(action=="flux")0 else 36000)
        val known=setOf("tls-core","xray-primary","bs-engine")
        for(kind in known)for(action in listOf("apk","remove"))assertTrue(ticket(action,kind).supportsReceiptKind(known))
        assertTrue(ticket("remove",EngineStorage.LEGACY_REMOVAL_KIND).supportsReceiptKind(known))
        for(action in listOf("apk","flux"))assertFalse(ticket(action,EngineStorage.LEGACY_REMOVAL_KIND).supportsReceiptKind(known))
        for(action in listOf("apk","remove","flux"))assertFalse(ticket(action,"unknown-qa").supportsReceiptKind(known))
    }
    private fun fixture(action:(File)->Unit) {
        val root=Files.createTempDirectory("mcrf-engine-gate").toFile().canonicalFile
        try{action(root)}finally{root.listFiles().orEmpty().forEach{it.delete()};root.delete()}
    }
    private fun child(root:File,mode:String):Process {
        val java=File(System.getProperty("java.home"),"bin/java.exe").takeIf{it.isFile}?:File(System.getProperty("java.home"),"bin/java")
        val classes=mutableListOf(EngineUpdateGateFixture::class.java,EngineUpdateGate::class.java,kotlin.Unit::class.java,org.json.JSONObject::class.java)
        runCatching{Class.forName("android.content.Context",false,javaClass.classLoader)}.getOrNull()?.let{classes.add(it)}
        val classpath=classes.mapNotNull{it.protectionDomain?.codeSource?.location?.toURI()?.let(::File)?.path}.distinct().joinToString(File.pathSeparator)
        val child=ProcessBuilder(java.path,"-cp",classpath,EngineUpdateGateFixture::class.java.name,root.path,mode).redirectErrorStream(true).start()
        val ready=FutureTask{
            val reader=child.inputStream.bufferedReader()
            var line=reader.readLine();var skipped=0
            while(line!=null&&listOf("Picked up JAVA_TOOL_OPTIONS: ","Picked up _JAVA_OPTIONS: ","NOTE: Picked up JDK_JAVA_OPTIONS: ").any(line::startsWith)){
                require(++skipped<=3){"Too many JVM environment banners"};line=reader.readLine()
            }
            line
        };Thread(ready).apply{isDaemon=true;start()}
        try{assertEquals("READY",ready.get(10,TimeUnit.SECONDS))}catch(e:Throwable){
            child.destroyForcibly();child.waitFor(5,TimeUnit.SECONDS);throw e
        }
        return child
    }
    private fun awaitMutation(root:File):EngineUpdateGate.Mutation {
        val until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5)
        while(System.nanoTime()<until){EngineUpdateGate.beginMutation(root,"fixture","apk","xray","a".repeat(64),17)?.let{return it};Thread.sleep(20)}
        throw AssertionError("Kernel ownership was not released after JVM termination")
    }
    private fun awaitPending(root:File):EngineUpdateGate.Pending {
        val until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5)
        while(System.nanoTime()<until){try{EngineUpdateGate.pending(root)?.let{return it}}catch(_:IllegalStateException){};Thread.sleep(20)}
        throw AssertionError("Cannot read retained marker after JVM termination")
    }
    @Test fun anotherProcessMayCreateGateBetweenCheckAndMkdir() = fixture { root ->
        val directory = File(root, "engine-update-gate")
        val raced = object : File(directory.path) {
            override fun mkdir(): Boolean {
                assertTrue(directory.mkdir())
                return false // Our mkdir loses the race after the other process succeeds.
            }
        }
        try {
            val mutation = requireNotNull(EngineUpdateGate.beginMutation(raced, "fixture", "apk", "xray", "a".repeat(64), 17))
            assertTrue(EngineUpdateGate.complete(directory, mutation.pending.token) { true })
        } finally {
            directory.listFiles().orEmpty().forEach { it.delete() }
            directory.delete()
        }
    }
    @Test fun installerResultWaitsForBusyProcessAndRejectsLateRequest() = fixture { root ->
        val first = requireNotNull(EngineUpdateGate.beginMutation(root, "fixture", "apk", "xray", "a".repeat(64), 17))
        val pending = first.pending
        first.close()
        val other = child(root, "resume")
        val completion = FutureTask { EngineUpdateGate.completeInstaller(root, pending.requestCode) { true } }
        val worker = Thread(completion, "installer-test-completion").apply { isDaemon = true; start() }
        try {
            val limit = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(350)
            while (worker.state != Thread.State.TIMED_WAITING && !completion.isDone && System.nanoTime() < limit) {
                Thread.sleep(5)
            }
            assertEquals(Thread.State.TIMED_WAITING, worker.state)
        } finally {
            other.destroyForcibly()
            assertTrue(other.waitFor(5, TimeUnit.SECONDS))
        }
        assertEquals(pending, completion.get(5, TimeUnit.SECONDS))
        val second = requireNotNull(EngineUpdateGate.beginMutation(root, "fixture", "apk", "xray", "b".repeat(64), 18))
        try {
            assertNull(EngineUpdateGate.completeInstaller(root, pending.requestCode) { true })
            assertEquals(second.pending, EngineUpdateGate.pending(root))
        } finally {
            assertTrue(EngineUpdateGate.complete(root, second.pending.token) { true })
        }
    }

    @Test fun lateInstallerResultsDoNotContendWithAnActiveEngine() = fixture { root ->
        val installed = requireNotNull(EngineUpdateGate.beginMutation(root, "fixture", "apk", "xray", "a".repeat(64), 17))
        val request = installed.pending.requestCode
        assertNotNull(EngineUpdateGate.completeInstaller(root, request) { true })
        for (offset in 0..63) {
            requireNotNull(EngineUpdateGate.acquireUsage(root)).use {
                assertNull(EngineUpdateGate.completeInstaller(root, request + offset) {
                    fail("No pending mutation can match during active usage")
                    false
                })
                assertNull(EngineUpdateGate.beginMutation(root, "fixture", "apk", "xray", "a".repeat(64), 17))
            }
        }
    }

    @Test fun markerPreparationFailureLeavesNeitherBarrierNorTempFile() = fixture { root ->
        val failure = java.io.IOException("controlled private file mode failure")
        val failed = runCatching {
            EngineUpdateGate.beginMutation(root, "fixture", "apk", "xray", "a".repeat(64), 17) { temporary ->
                assertTrue(temporary.isFile)
                assertFalse(File(root, "pending.json").exists())
                throw failure
            }
        }
        assertSame(failure, failed.exceptionOrNull())
        assertNull(EngineUpdateGate.pending(root))
        assertFalse(root.listFiles().orEmpty().any { it.name.endsWith(".tmp") })
        requireNotNull(EngineUpdateGate.acquireUsage(root)).close()
        val retry = requireNotNull(EngineUpdateGate.beginMutation(root, "fixture", "apk", "xray", "a".repeat(64), 17))
        assertTrue(EngineUpdateGate.complete(root, retry.pending.token) { true })
    }

    @Test fun installerResultMatrixDoesNotReleaseUnverifiedOrUnrelatedOperations() = fixture { root ->
        var checked = 0
        val kinds = listOf("sing-box", "bs", "qwdtt", "wdtt", "csqtt25", "xray")
        for (kind in kinds) for (action in listOf("apk", "remove")) for (restart in listOf(false, true)) {
            for (offset in listOf(-1, 0, 1)) for (receipt in listOf("verified", "unverified", "failure", "cancel")) {
                val lease = requireNotNull(EngineUpdateGate.beginMutation(root, "fixture", action, kind,
                    if (action == "apk") "c".repeat(64) else "", if (action == "apk") 17 else 0))
                val pending = lease.pending
                try {
                    if (restart) lease.close()
                    val request = if (pending.requestCode + offset < 36000) 65534 else pending.requestCode + offset
                    val terminal = receipt in setOf("verified", "failure", "cancel")
                    val result = EngineUpdateGate.completeInstaller(root, request) { terminal }
                    val shouldRelease = offset == 0 && terminal
                    assertEquals(if (shouldRelease) pending else null, result)
                    assertEquals(if (shouldRelease) null else pending, EngineUpdateGate.pending(root))
                    val usage = EngineUpdateGate.acquireUsage(root)
                    assertEquals(shouldRelease, usage != null)
                    usage?.close()
                    checked++
                } finally {
                    EngineUpdateGate.complete(root, pending.token) { true }
                    lease.close()
                }
            }
        }
        assertEquals(288, checked)
    }

    @Test fun installerCallbacksRemainDurableUntilExactAcknowledgement() = fixture { root ->
        val first = 36001 to 1
        val second = 36002 to 0
        EngineInstallerResults.add(root, first)
        EngineInstallerResults.add(root, first)
        EngineInstallerResults.add(root, second)
        assertEquals(listOf(first, second), EngineInstallerResults.read(File(root.path)))
        // Failed processing deliberately performs no acknowledgement.
        assertEquals(listOf(first, second), EngineInstallerResults.read(root))
        EngineInstallerResults.remove(root, first)
        assertEquals(listOf(second), EngineInstallerResults.read(root))
        EngineInstallerResults.remove(root, first)
        assertEquals(listOf(second), EngineInstallerResults.read(root))
        EngineInstallerResults.remove(root, second)
        assertTrue(EngineInstallerResults.read(root).isEmpty())
        assertFalse(root.listFiles().orEmpty().any { it.name.endsWith(".tmp") })
    }

    @Test fun invalidCallbackCannotEnterDurableInstallerJournal() = fixture { root ->
        try {
            EngineInstallerResults.add(root, 9 to 0)
            fail("Permission activity result is not an installer result")
        } catch (_: IllegalArgumentException) { }
        assertTrue(EngineInstallerResults.read(root).isEmpty())
    }

    @Test fun sameProcessSharedLeaseRefcountsAndClosedHandleIsIdempotent()=fixture{root->
        val first=requireNotNull(EngineUpdateGate.acquireUsage(root));val second=requireNotNull(EngineUpdateGate.acquireUsage(root))
        assertNull(EngineUpdateGate.beginMutation(root,"fixture","apk","xray","a".repeat(64),17))
        first.close();first.close();assertNull(EngineUpdateGate.beginMutation(root,"fixture","apk","xray","a".repeat(64),17))
        second.close();val update=requireNotNull(EngineUpdateGate.beginMutation(root,"fixture","apk","xray","a".repeat(64),17))
        assertTrue(EngineUpdateGate.complete(root,update.pending.token){true});assertNotNull(EngineUpdateGate.acquireUsage(root)?.also{it.close()})
    }
    @Test fun runtimeInAnotherJvmPreventsMutationUntilActualLeaseRelease()=fixture{root->
        val child=child(root,"usage")
        try{assertNull(EngineUpdateGate.beginMutation(root,"fixture","apk","xray","a".repeat(64),17))
            val local=requireNotNull(EngineUpdateGate.acquireUsage(root));local.close()
        }finally{child.destroyForcibly();assertTrue(child.waitFor(5,TimeUnit.SECONDS))}
        val update=awaitMutation(root)
        EngineUpdateGate.complete(root,update.pending.token){true}
    }
    @Test fun killedInstallerJvmReleasesKernelLockButPendingMarkerStillBlocksStarts()=fixture{root->
        val child=child(root,"mutation")
        try{assertNull(EngineUpdateGate.acquireUsage(root))}finally{child.destroyForcibly();assertTrue(child.waitFor(5,TimeUnit.SECONDS))}
        val pending=awaitPending(root);assertNull(EngineUpdateGate.acquireUsage(root))
        File(root,"pending.json").setLastModified(1L);assertNull(EngineUpdateGate.acquireUsage(root))
        assertFalse(EngineUpdateGate.complete(root,pending.token){false}) // Failed exact receipt must retain barrier.
        assertNull(EngineUpdateGate.acquireUsage(root))
        assertTrue(EngineUpdateGate.complete(root,pending.token){true}) // Explicit host fixture completion, not Android receipt proof.
        assertNotNull(EngineUpdateGate.acquireUsage(root)?.also{it.close()})
    }
    @Test fun consumedInstallerRequestNeverTargetsANewerMutation()=fixture{root->
        val first=requireNotNull(EngineUpdateGate.beginMutation(root,"fixture","apk","xray","a".repeat(64),17));val old=first.pending
        EngineUpdateGate.complete(root,old.token){true}
        val next=requireNotNull(EngineUpdateGate.beginMutation(root,"fixture","apk","xray","b".repeat(64),18))
        assertNotEquals(old.requestCode,next.pending.requestCode)
        assertFalse(EngineUpdateGate.complete(root,old.token){true});assertNull(EngineUpdateGate.acquireUsage(root))
        EngineUpdateGate.complete(root,next.pending.token){true}
    }
    @Test fun uninstallRetainsBarrierAfterProcessLeaseAndUsesDistinctSystemResult()=fixture{root->
        val usage=requireNotNull(EngineUpdateGate.acquireUsage(root))
        assertNull(EngineUpdateGate.beginMutation(root,"engine_remove","remove","openflux"))
        usage.close()
        val removal=requireNotNull(EngineUpdateGate.beginMutation(root,"engine_remove","remove","openflux"))
        val pending=removal.pending
        assertTrue(EngineUpdateGate.isInstallerRequest(pending.requestCode))
        assertEquals("",pending.digest);assertEquals(0L,pending.bytes)
        removal.close()
        assertEquals(pending,EngineUpdateGate.pending(root))
        assertNull(EngineUpdateGate.acquireUsage(root))
        assertFalse(EngineUpdateGate.complete(root,pending.token){false})
        assertNull(EngineUpdateGate.acquireUsage(root))
        assertTrue(EngineUpdateGate.complete(root,pending.token){true})
        val install=requireNotNull(EngineUpdateGate.beginMutation(root,"fixture","apk","openflux","a".repeat(64),17))
        assertNotEquals(pending.requestCode,install.pending.requestCode)
        assertFalse(EngineUpdateGate.complete(root,pending.token){true})
        EngineUpdateGate.complete(root,install.pending.token){true}
    }
    @Test fun interruptedFluxRecoveryReacquiresOnlyItsTokenAndNeverOpensUsageGap()=fixture{root->
        val original=requireNotNull(EngineUpdateGate.beginMutation(root,"flux_candidate","flux","openflux"))
        val pending=original.pending;original.close()
        assertNull(EngineUpdateGate.acquireUsage(root))
        assertNull(EngineUpdateGate.beginMutation(root,"flux_candidate","flux","openflux"))
        assertNull(EngineUpdateGate.resumeMutation(root,java.util.UUID.randomUUID().toString()))
        assertEquals(pending,EngineUpdateGate.pending(root))
        val resumed=requireNotNull(EngineUpdateGate.resumeMutation(root,pending.token))
        assertEquals(pending,resumed.pending)
        assertNull(EngineUpdateGate.resumeMutation(root,pending.token))
        assertNull(EngineUpdateGate.acquireUsage(root))
        resumed.close() // A failed/blocked recovery must keep the original marker.
        assertEquals(pending,EngineUpdateGate.pending(root))
        assertNull(EngineUpdateGate.acquireUsage(root))
        val retry=requireNotNull(EngineUpdateGate.resumeMutation(root,pending.token))
        assertTrue(EngineUpdateGate.complete(root,retry.pending.token){true})
        assertNotNull(EngineUpdateGate.acquireUsage(root)?.also{it.close()})
    }
    @Test fun recoveryOwnerInAnotherJvmCannotBeBypassedAndCrashRetainsOriginalMarker()=fixture{root->
        val original=requireNotNull(EngineUpdateGate.beginMutation(root,"flux_candidate","flux","openflux"))
        val pending=original.pending;original.close()
        val child=child(root,"resume")
        try{
            assertNull(EngineUpdateGate.resumeMutation(root,pending.token))
            assertFalse(EngineUpdateGate.complete(root,pending.token){true})
            assertNull(EngineUpdateGate.acquireUsage(root))
        }finally{child.destroyForcibly();assertTrue(child.waitFor(5,TimeUnit.SECONDS))}
        assertEquals(pending,awaitPending(root))
        assertNull(EngineUpdateGate.acquireUsage(root))
        val retry=requireNotNull(EngineUpdateGate.resumeMutation(root,pending.token))
        EngineUpdateGate.complete(root,retry.pending.token){true}
    }
}
