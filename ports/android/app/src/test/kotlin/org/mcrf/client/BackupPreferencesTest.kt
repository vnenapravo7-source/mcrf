package org.mcrf.client

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BackupPreferencesTest {
    @Test fun panelWidthBackupAcceptsOnlyPublishedSizes() {
        for(width in listOf(64,56,52,48,45,37,30))
            AndroidBackup.validatePreferences(JSONObject().put(EdgePanelAppearance.WIDTH,width))
        for(width in listOf<Any>(0,29,31,44,65,"45",45.5))
            assertThrows(IllegalArgumentException::class.java){
                AndroidBackup.validatePreferences(JSONObject().put(EdgePanelAppearance.WIDTH,width))
            }
    }
    @Test fun panelScaleMigrationDefaultsTo48AndRetainsNewChoices() {
        assertEquals(48,EdgePanelAppearance.selectedWidth(null,null))
        for(old in EdgePanelAppearance.legacyWidths) {
            assertEquals(48,EdgePanelAppearance.selectedWidth(old,null))
            assertEquals(48,EdgePanelAppearance.selectedWidth(old,0))
        }
        for(width in EdgePanelAppearance.widths) {
            assertEquals(width,EdgePanelAppearance.selectedWidth(width,1))
            AndroidBackup.validatePreferences(JSONObject().put(EdgePanelAppearance.WIDTH,width)
                .put(EdgePanelAppearance.SCALE_VERSION,1))
        }
        assertEquals(listOf("94%","100%","108%","117%","133%"),
            EdgePanelAppearance.widths.map(EdgePanelAppearance::scaleLabel))
        for(old in listOf(30,37))assertThrows(IllegalArgumentException::class.java) {
            AndroidBackup.validatePreferences(JSONObject().put(EdgePanelAppearance.WIDTH,old)
                .put(EdgePanelAppearance.SCALE_VERSION,1))
        }
        for(version in listOf<Any>(-1,2,"1",true))assertThrows(IllegalArgumentException::class.java) {
            AndroidBackup.validatePreferences(JSONObject().put(EdgePanelAppearance.SCALE_VERSION,version))
        }
    }
    @Test fun reserveOrderBackupAcceptsExplicitNoneAndRejectsDuplicateOrUnknownEngines() {
        for(order in listOf("", "steer,xray-primary", PrimaryFallbackPolicy.NO_RESERVE))
            AndroidBackup.validatePreferences(JSONObject().put(PrimaryFallbackPolicy.ORDER_KEY,order))
        for(order in listOf("steer,steer", "xray", "steer,singbox,xray-primary"))
            assertThrows(IllegalArgumentException::class.java) {
                AndroidBackup.validatePreferences(JSONObject().put(PrimaryFallbackPolicy.ORDER_KEY,order))
            }
    }

    @Test fun inviteBindingAndLocalIdentityValidateWithoutExportingInstallationIdentity() {
        val source=JSONObject().put("inviteDeviceId","12345678-1234-1234-1234-123456789abc")
            .put("inviteCode",JSONObject().put("token","owned-fixture-token").put("lastCount",2))
        AndroidBackup.validatePreferences(source)
        val portable=InviteCodeSync.historyPreferences(source)
        assertFalse(portable.has("inviteDeviceId"));assertTrue(source.has("inviteDeviceId"))
        assertEquals("owned-fixture-token",portable.getJSONObject("inviteCode").getString("token"))
        AndroidBackup.validatePreferences(portable)
        ClientSettingsRegistry.register()
        assertTrue(BackupDefaults.settingsForReset(source,BackupDefaults.Scope.ALL_SETTINGS).has("inviteDeviceId"))
    }
    @Test fun malformedLocalInviteIdentityAndUnknownSectionsStillFail() {
        for(value in listOf<Any>(123,"not-an-installation-id",JSONObject())) {
            assertThrows(IllegalArgumentException::class.java){AndroidBackup.validatePreferences(JSONObject().put("inviteDeviceId",value))}
        }
        assertThrows(IllegalArgumentException::class.java){AndroidBackup.validatePreferences(JSONObject().put("unregisteredInviteThing",JSONObject()))}
    }
    @Test fun oldPreferencesWithoutNewSectionsRemainValid() {
        AndroidBackup.validatePreferences(JSONObject().put("theme","dark").put("tun",false).put("port",10808))
    }
    @Test fun expressiveWallpaperOptionsAreBoundedPortablePreferences() {
        val source=JSONObject()
        for(option in ExpressiveWallpaper.Option.entries) {
            for(value in listOf(option.range.first,option.default,option.range.last)) {
                source.put(option.key,value)
                AndroidBackup.validatePreferences(source)
            }
            for(value in listOf(option.range.first-1,option.range.last+1)) {
                assertThrows(IllegalArgumentException::class.java) {
                    AndroidBackup.validatePreferences(JSONObject().put(option.key,value))
                }
            }
            assertTrue(option.key in SettingsResetPlan.appearanceKeys)
            assertThrows(IllegalArgumentException::class.java) {
                AndroidBackup.validatePreferences(JSONObject().put(option.key,option.default.toString()))
            }
        }
        val reset=BackupDefaults.settingsForReset(source,BackupDefaults.Scope.ALL_SETTINGS)
        assertTrue(ExpressiveWallpaper.Option.entries.none {reset.has(it.key)})
    }
    @Test fun expressiveFrostAndGrayscaleArePortableAndResetWithAppearance() {
        val source=JSONObject().put(ExpressiveWallpaper.GRAYSCALE_OFFLINE,true)
            .put(ExpressiveBackdrop.ENABLED,false).put(ExpressiveBackdrop.INTENSITY,0)
        AndroidBackup.validatePreferences(source)
        source.put(ExpressiveBackdrop.INTENSITY,100)
        AndroidBackup.validatePreferences(source)
        assertTrue(source.keys().asSequence().all(SettingsResetPlan.appearanceKeys::contains))
        assertEquals(0,BackupDefaults.settingsForReset(source,BackupDefaults.Scope.ALL_SETTINGS).length())
        for(invalid in listOf(-1,101,"60")) assertThrows(IllegalArgumentException::class.java) {
            AndroidBackup.validatePreferences(JSONObject().put(ExpressiveBackdrop.INTENSITY,invalid))
        }
        for(key in listOf(ExpressiveWallpaper.GRAYSCALE_OFFLINE,ExpressiveBackdrop.ENABLED))
            assertThrows(IllegalArgumentException::class.java) {AndroidBackup.validatePreferences(JSONObject().put(key,"false"))}
    }
    @Test fun registeredSectionIsValidatedBeforeResetCommit() {
        AndroidBackup.registerSection("backupUnitSection") { require(it.getInt("mtu") in 1280..9000) }
        AndroidBackup.validatePreferences(JSONObject().put("backupUnitSection",JSONObject().put("mtu",1400)))
        try { AndroidBackup.validatePreferences(JSONObject().put("backupUnitSection",JSONObject().put("mtu",1))); fail("Invalid extension accepted") } catch(_: IllegalArgumentException) {}
    }
    @Test fun unregisteredSettingsNeverSilentlyPass() {
        try { AndroidBackup.validatePreferences(JSONObject().put("backupUnregisteredFixture",JSONObject())); fail("Unknown settings accepted") } catch(_: IllegalArgumentException) {}
    }
    @Test fun unknownSettingsDiagnosticListsOnlyBoundedSafeKeyNames() {
        val source = JSONObject().put("unknownPortableSetting", "fixture-secret-value")
            .put("invalid/key", "hidden")
            .put("long".repeat(25), true)
        repeat(8) { source.put("extraUnknownSetting$it", false) }
        val error = assertThrows(IllegalArgumentException::class.java) { AndroidBackup.validatePreferences(source) }
        val message = requireNotNull(error.message)
        assertTrue(message.contains("Обновите MCRF"))
        assertFalse(message.contains("fixture-secret-value"))
        assertFalse(message.contains("invalid/key"))
        assertFalse(message.contains("long".repeat(25)))
        assertTrue(Regex("unknownPortableSetting|extraUnknownSetting[0-9]").findAll(message).count() in 1..4)
    }

    @Test fun generalAndAdvancedResetSelectDifferentGroups() {
        AndroidBackup.registerSection("backupGeneralFixture",BackupDefaults.Group.GENERAL) { Unit }
        AndroidBackup.registerSection("backupAdvancedFixture") { Unit }
        val source = JSONObject().put("backupGeneralFixture",JSONObject()).put("backupAdvancedFixture",JSONObject()).put("theme","dark").put("port",18080)
        val general = BackupDefaults.settingsForReset(source,BackupDefaults.Scope.GENERAL)
        assertFalse(general.has("backupGeneralFixture")); assertFalse(general.has("theme")); assertTrue(general.has("backupAdvancedFixture")); assertEquals(18080,general.getInt("port"))
        val advanced = BackupDefaults.settingsForReset(source,BackupDefaults.Scope.ADVANCED)
        assertTrue(advanced.has("backupGeneralFixture")); assertEquals("dark",advanced.getString("theme")); assertFalse(advanced.has("backupAdvancedFixture")); assertFalse(advanced.has("port"))
        assertTrue(source.has("backupGeneralFixture")); assertTrue(source.has("backupAdvancedFixture"))
    }
    @Test fun fullResetPreservesAuthorizationDeploymentTrustAndRetiredEncryptedData() {
        AndroidBackup.registerSection("backupProtectedFixture",BackupDefaults.Group.PRESERVE) { Unit }
        // Even old callers that omit the group cannot implicitly reset the mixed credential/data section.
        AndroidBackup.registerSection("androidDeploy") { Unit }
        val source = JSONObject().put("theme","dark").put("port",18080)
            .put("backupProtectedFixture",JSONObject().put("token","fixture-only-token"))
            .put("androidDeploy",JSONObject().put("vk",JSONObject().put("token","fixture-only-vk")).put("sshTrust",JSONObject().put("fixture-host","fixture-trust")).put("deployResults",JSONObject()))
            .put("localProxy",JSONObject().put("password","fixture-only-proxy"))
            .put("webDavBackup",JSONObject().put("password","fixture-only-webdav"))
        val all = BackupDefaults.settingsForReset(source,BackupDefaults.Scope.ALL_SETTINGS)
        assertFalse(all.has("theme")); assertFalse(all.has("port"))
        listOf("backupProtectedFixture","androidDeploy","localProxy","webDavBackup").forEach { assertEquals(source.getJSONObject(it).toString(),all.getJSONObject(it).toString()) }
    }
}

