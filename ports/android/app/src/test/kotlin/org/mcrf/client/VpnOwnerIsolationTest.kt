package org.mcrf.client

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class VpnOwnerIsolationTest {
    @Test fun backgroundCarriersFollowTheActualTunnelWhileAnIsolationChangeIsPending() {
        assertFalse(VpnOwnerIsolation.runningCarrierRequired(false,null,false,true))
        assertFalse(VpnOwnerIsolation.runningCarrierRequired(true,false,false,true))
        assertTrue(VpnOwnerIsolation.runningCarrierRequired(true,true,false,false))
        assertTrue(VpnOwnerIsolation.runningCarrierRequired(true,null,false,true))
        assertTrue(VpnOwnerIsolation.runningCarrierRequired(false,null,true,true))
        assertFalse(VpnOwnerIsolation.runningCarrierRequired(false,null,true,false))
    }
    private val packages=mapOf("org.example.allowed" to 10001,"org.example.shared" to 10001,
        "org.example.other" to 10002,"moe.shizuku.privileged.api" to 10003)

    private fun scope(included:List<String>,excluded:List<String>,strict:Boolean=true,bypassUid:Int?=null) =
        VpnOwnerIsolation.capture(strict,included,excluded,packages::get,
            {uid->packages.filterValues {it==uid}.keys},bypassUid)

    @Test fun privateCarrierUdpDependsOnTheVpnScopeAndProtocol() {
        val conditional=setOf("qwdtt","wdtt","openflux",MasterDnsProfile.KIND,S3BypassProfile.KIND)
        for (kind in EngineModules.allKinds) {
            assertEquals(kind,kind in CsqttGenerations.engines,VpnOwnerIsolation.requiresPrivateCarrierUdp(kind,false))
            assertEquals(kind,kind in CsqttGenerations.engines || kind in conditional,VpnOwnerIsolation.requiresPrivateCarrierUdp(kind,true))
        }
    }

    @Test fun liveIsolationPreflightsMainAndRoutedCarriersBeforeRebuildingTheTunnel() {
        val source = listOf(java.io.File("src/main/kotlin/org/mcrf/client/McrfVpnService.kt"),
            java.io.File("app/src/main/kotlin/org/mcrf/client/McrfVpnService.kt")).first { it.isFile }.readText()
        val toggle = source.substringAfter("if(incoming?.action==VPN_OWNER_ISOLATION_CHANGED||")
            .substringBefore("if((directTunOwned||directTunStarting")
        val rebuild = toggle.indexOf("startDirectTun(")
        for (check in listOf("activeCarrier()?.satisfiesOwnerIsolation(this)", "routeServerSession?.satisfiesCarrierOwnerIsolation(this)",
            "mixedRouteSession?.satisfiesCarrierOwnerIsolation(this)")) {
            assertTrue(check, toggle.indexOf(check) in 0 until rebuild)
        }
        assertTrue(toggle.indexOf("keepSessionWhileWaitingForOwnerIsolationUpdate()", toggle.indexOf("activeCarrier()"))
            in 0 until rebuild)
    }

    @Test fun migrationDisablesIsolationOnceEvenWhenPreviouslyEnabled() {
        for (previous in listOf(null, false, true)) {
            val values = mutableMapOf<String, Boolean>("unrelated" to true)
            if (previous != null) values[VpnOwnerIsolation.KEY] = previous
            val pending = mutableMapOf<String, Boolean>()
            var writes = 0
            val editor = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { proxy, method, args ->
                when (method.name) {
                    "putBoolean" -> { pending[args!![0] as String] = args[1] as Boolean; proxy }
                    "apply" -> { values.putAll(pending); pending.clear(); writes++; null }
                    else -> error(method.name)
                }
            } as SharedPreferences.Editor
            val preferences = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
                when (method.name) {
                    "getBoolean" -> values[args!![0] as String] ?: args[1]
                    "edit" -> editor
                    else -> error(method.name)
                }
            } as SharedPreferences

            VpnOwnerIsolation.migrateDefaultOff(preferences)
            assertEquals(false, values[VpnOwnerIsolation.KEY])
            assertEquals(true, values["unrelated"])
            values[VpnOwnerIsolation.KEY] = true
            VpnOwnerIsolation.migrateDefaultOff(preferences)
            assertEquals(true, values[VpnOwnerIsolation.KEY])
            assertEquals(1, writes)
        }
    }

    @Test fun alsoDeniesPackagesSharingAnExcludedUid() {
        val captured=scope(emptyList(),listOf("org.example.shared","moe.shizuku.privileged.api"))
        assertFalse(captured.admits(10001,listOf("org.example.allowed","org.example.shared")))
        assertFalse(captured.admits(10003,listOf("moe.shizuku.privileged.api")))
        assertTrue(captured.admits(10002,listOf("org.example.other")))
        assertFalse(captured.admits(-1,emptyList()))
        assertFalse(captured.admits(2000,emptyList()))
        assertFalse(captured.admits(2000,listOf("com.android.shell")))
        assertFalse(captured.admits(0,listOf("org.example.allowed")))
    }

    @Test fun includesOnlyCompleteSharedUids() {
        assertThrows(IllegalArgumentException::class.java) {
            scope(listOf("org.example.allowed","org.example.other"),emptyList())
        }
        val captured=scope(listOf("org.example.allowed","org.example.shared","org.example.other"),emptyList())
        assertEquals(setOf("org.example.allowed","org.example.shared","org.example.other"),captured.included.keys)
        assertTrue(captured.admits(10001,listOf("org.example.allowed","org.example.shared")))
        assertFalse(captured.admits(10002,listOf("org.example.other","org.example.newAlias")))
        assertTrue(captured.admits(10002,listOf("org.example.other")))
    }

    @Test fun incompleteAndroidPackageInformationDoesNotSilentlyBypassAnIncludedApp() {
        for (uid in listOf(0, 2000, 10001)) {
            val selected=mapOf("org.example.allowed" to uid,"org.example.other" to 10002)
            val aliases:(Int)->List<String> = { if(it==uid)emptyList() else listOf("org.example.other") }
            assertThrows(IllegalArgumentException::class.java) {
                VpnOwnerIsolation.capture(true,selected.keys,emptyList(),selected::get,aliases)
            }
            assertEquals(selected,VpnOwnerIsolation.capture(false,selected.keys,emptyList(),selected::get,aliases).included)
        }
    }

    @Test fun liveNonstrictScopeRemainsUsableWhenStrictRebuildCannotConfirmSharedOwner() {
        val applied = scope(listOf("org.example.allowed", "org.example.other"), emptyList(), strict = false)
        val failure = assertThrows(VpnOwnerIsolation.InvalidAppScope::class.java) {
            scope(applied.includedNames.toList(), applied.excludedNames.toList())
        }
        assertTrue(failure.message.orEmpty().contains("общим UID"))
        assertFalse(applied.strict)
        assertEquals(setOf("org.example.allowed", "org.example.other"), applied.included.keys)
    }

    @Test fun selectedAppsUseVpnWhileDirectOwnersStayOutsideScope() {
        val captured=scope(
            listOf("org.example.allowed","org.example.shared","org.example.other"),
            listOf("org.example.shared")
        )
        assertTrue(captured.includeOnly)
        assertEquals(setOf("org.example.other"),captured.included.keys)
        assertTrue(captured.admits(10002,listOf("org.example.other")))
        assertFalse(captured.admits(10003,listOf("moe.shizuku.privileged.api")))
        assertFalse(captured.admits(10001,listOf("org.example.allowed","org.example.shared")))
        assertFalse(captured.admits(10002,emptyList()))
    }

    @Test fun emptyProjectionNeverOpensCaptureToAllApps() {
        assertThrows(IllegalArgumentException::class.java) {scope(listOf("org.example.uninstalled"),emptyList())}
        assertThrows(IllegalArgumentException::class.java) {
            scope(listOf("org.example.other"),emptyList(),strict=false,bypassUid=10002)
        }
    }

    @Test fun validLegacyOwnerMetadataSurvivesStrictOptOut() {
        val captured=scope(emptyList(),listOf("org.example.shared"),strict=false)
        assertTrue(captured.admits(10001,listOf("org.example.allowed")))
        assertFalse(captured.admits(-1,emptyList()))
    }

    @Test fun packageUpdatesAreTrackedByConfiguredNameOrSharedUid() {
        val captured=scope(emptyList(),listOf("org.example.shared","org.example.uninstalled"))
        assertTrue(captured.tracksPackage("org.example.uninstalled",-1))
        assertTrue(captured.tracksPackage("org.example.newAlias",10001))
        assertFalse(captured.tracksPackage("org.example.newApp",10002))
        assertFalse(captured.admits(10007,listOf("org.example.uninstalled")))
    }

    @Test fun sameAppliedIsolationDoesNotRestartWhenRapidTogglesCancelEachOther() {
        for (isolation in listOf(false, true)) {
            assertFalse(VpnOwnerIsolation.requiresRebuild(isolation, isolation, false))
            assertTrue(VpnOwnerIsolation.requiresRebuild(isolation, !isolation, false))
            assertTrue(VpnOwnerIsolation.requiresRebuild(isolation, isolation, true))
            assertTrue(VpnOwnerIsolation.requiresRebuild(null, isolation, false))
        }
    }
}
