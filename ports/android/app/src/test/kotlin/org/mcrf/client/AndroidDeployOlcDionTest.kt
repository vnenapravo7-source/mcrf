package org.mcrf.client

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AndroidDeployOlcDionTest {
    @Test fun incompleteRoomAndDisabledSwapArePreservedInTheDraft() {
        val target = makeTarget(room = "")
        val options = target.options.put(AndroidDeploySwap.KEY, false)
        val values = JSONObject().put("host", target.host).put("options", options)
        val workspace = AndroidDeployWorkspace.empty()
        workspace.getJSONObject("drafts").put(target.operationId,
            AndroidDeployWorkspace.record(AndroidDeployOlcDion.RECIPE, "DION", values))
        AndroidDeployBackupSettings.validate(JSONObject().put(AndroidDeployWorkspace.SECTION, workspace))
        assertFalse(workspace.getJSONObject("drafts").getJSONObject(target.operationId)
            .getJSONObject("values").getJSONObject("options").getBoolean(AndroidDeploySwap.KEY))
        assertTrue(runCatching { AndroidDeployOlcDion.validate(target) }.isFailure)
    }

    @Test fun swapPreflightAccountsForExistingSwapAndInstallSpaceBeforeAllocation() {
        val script = AndroidDeploySwap.command(AndroidDeployOlcDion.RECIPE)
        assertTrue(script.contains("swapon --bytes --noheadings --show=SIZE"))
        assertTrue(script.contains("reserve=3221225472"))
        assertTrue(script.indexOf("df -PB1") in 0 until script.indexOf("dd if=/dev/zero"))
        assertTrue(script.indexOf("swapon \"") in 0 until script.indexOf("mv -f --"))
    }

    private fun makeTarget(room: String = "fixture-room", key: String = "ab".repeat(32)): AndroidDeployTarget {
        val options = JSONObject().put("create", true).put("dion_room", room).put("dion_key", key)
            .put("dion_dns", "1.1.1.1:53").put("dion_name", "Synthetic DION")
        return AndroidDeployTarget(host = "192.0.2.1", sshPassword = "fixture-only", options = options,
            operationId = "12345678-1234-1234-1234-123456789abc")
    }

    @Test fun roomLinksAreCanonicalizedAndConstrainedToDion() {
        for (room in listOf("fixture-room", "dion://fixture-room", "dion.vc/event/fixture-room", "https://dion.vc/event/fixture-room?showWeb=true")) {
            assertEquals("https://dion.vc/event/fixture-room", DionRoom.normalize(room))
        }
        assertTrue(UsageFeatures.deployRecipe(AndroidDeployOlcDion.RECIPE, setOf(UsageFeatures.Feature.WHITELIST)))
        assertFalse(UsageFeatures.deployRecipe(AndroidDeployOlcDion.RECIPE, setOf(UsageFeatures.Feature.OPENFLUX)))
        for (room in listOf("https://evil.example/event/a", "https://dion.vc/event/a/../b", "https://dion.vc/event/a?other=1", "https://user@dion.vc/event/a", "dion://bad/slug")) {
            assertTrue("accepted $room", runCatching { DionRoom.normalize(room) }.isFailure)
        }
    }

    @Test fun dionProfileRoundTripsThroughExistingOlcImporter() {
        val target = makeTarget()
        val profile = AndroidDeployOlcDion.serviceProfile(target)
        val imported = ServerImport.read(profile).single().carrier!!
        assertEquals("dion", imported.getString("provider"))
        assertEquals("vp8channel", imported.getString("transport"))
        assertEquals("https://dion.vc/event/fixture-room", imported.getString("room"))
        assertEquals("ab".repeat(32), imported.getString("key"))
        val roomLink = "olcrtc://dion?vp8channel@https%3A%2F%2Fdion.vc%2Fevent%2Ffixture-room%3FshowWeb%3Dtrue#${"ab".repeat(32)}"
        assertEquals("https://dion.vc/event/fixture-room", ServerImport.read(roomLink).single().carrier!!.getString("room"))
        assertTrue(runCatching { AndroidDeployOlcDion.serviceProfile(makeTarget("fixture-room", "cd".repeat(32))) }.isSuccess)
        assertTrue(runCatching { AndroidDeployOlcDion.validate(makeTarget(key = "not-a-key")) }.isFailure)
    }

    @Test fun pinnedInstallerAndEncryptedBackupRecordOnlyAReadyDionService() {
        val target = makeTarget()
        AndroidDeployPlan.validate(AndroidDeployOlcDion.RECIPE, target)
        assertTrue(AndroidDeployOlcDion.statsPort(target.operationId) in 22000..41999)
        assertFalse(AndroidDeployOlcDion.result(target).optBoolean("ready"))
        assertFalse(AndroidDeployOlcDion.result(target).optBoolean("dion_room_joined"))
        assertTrue(AndroidDeployPresentation.confirmation(true, AndroidDeployOlcDion.RECIPE).contains("гостевой доступ"))
        assertTrue(AndroidDeployPresentation.confirmation(true, AndroidDeployOlcDion.RECIPE).contains("Передачу пользовательского трафика проверит первое подключение"))
        val script = AndroidDeployOlcDion.build(target, "/tmp/mcrf-deploy-0123456789abcdef0123456789abcdef")
        assertTrue(script.contains("353c5eb0ea1f6f09e778c2a303ff13a3ad0998e3"))
        assertTrue(script.contains("sha256sum -c -"))
        assertTrue(script.contains("User=mcrf-olcrtc"))
        assertTrue(script.contains("dpkg-query -W"))
        assertTrue(script.contains("--no-upgrade --no-install-recommends"))
        assertTrue(script.contains("if [ -n \"\$missing_deps\" ]; then"))
        assertTrue(script.contains("'stats':{'listen':'127.0.0.1:${AndroidDeployOlcDion.statsPort(target.operationId)}'}"))
        assertTrue(script.contains("test \"\$link_state\" = up; systemctl is-active --quiet"))
        assertTrue(script.indexOf("test \"\$link_state\" = up") < script.indexOf("MCRF_RESULT|%s"))
        assertTrue(script.contains("chmod 0640 /opt/mcrf-olcrtc-dion-12345678123412341234123456789abc/server.yaml"))
        assertFalse(script.contains("\\$("))
        assertFalse(script.contains("iptables"))
        assertTrue(script.contains("created_root=0; created_unit=0"))
        assertTrue(script.contains("if [ \$created_unit -eq 1 ]; then systemctl disable"))
        assertTrue(script.contains("if [ \$created_root -eq 1 ]; then rm -rf -- /opt/"))
        assertTrue(script.contains("( set -C; : > /etc/systemd/system/"))
        assertTrue(script.indexOf("created_unit=1") < script.indexOf("cat unit.service >"))
        assertFalse(script.contains("install -d -m 700 source toolchain /opt/"))
        val ready = AndroidDeployOlcDion.result(target, linkUp = true)
        AndroidDeployPlan.validateResult(ready, target)
        assertTrue(runCatching { AndroidDeployPlan.validateResult(AndroidDeployOlcDion.result(target), target) }.isFailure)
        val record = AndroidDeployHistory.record(ready, target, AndroidDeployOlcDion.RECIPE)
        AndroidDeployBackupSettings.validate(JSONObject().put("deployResults", JSONObject().put("fixture", record)))
        AndroidDeployPlan.validateResult(record, target)
        val forged = JSONObject(record.toString()).put("connections", org.json.JSONArray().put(AndroidDeployOlcDion.serviceProfile(makeTarget("fixture-room", "cd".repeat(32)))))
        assertTrue(runCatching { AndroidDeployBackupSettings.validate(JSONObject().put("deployResults", JSONObject().put("fixture", forged))) }.isFailure)
    }
}
