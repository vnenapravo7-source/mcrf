package org.mcrf.client

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class VkUpgradeChoiceTest {
    private fun catalogue():ConnectionCatalogue {
        val data=ConnectionCatalogue("")
        for(index in 1..2) {
            val raw=JSONObject().put("type","qwdtt").put("name","Fixture $index")
                .put("server","192.0.2.$index").put("server_port",56000).put("password","fixture-password")
                .put("hashes",JSONArray().put("A".repeat(43)))
            data.add(SwgProfile.share(raw))
        }
        return data
    }
    @Test fun selectedTransportChangePreservesOtherProfilesAndIdentity() {
        val data=catalogue();val before=data.entries();val selected=before.first()
        assertEquals(1,VkUpgradeChoice.applyTeams(data,VkUpgradeChoice.capture(listOf(selected))))
        val after=data.entries().first {it.id==selected.id}
        assertEquals(selected.original,after.original);assertEquals(selected.name,after.name)
        assertEquals(selected.host,after.host);assertEquals(selected.carrier!!.getString("password"),after.carrier!!.getString("password"))
        assertTrue(VkTeamsProfile.uses(after.carrier!!))
        assertFalse(VkTeamsProfile.uses(data.entries().last().carrier!!))
    }
    @Test fun staleSelectionRejectsEntireBatchBeforeEditing() {
        val data=catalogue();val expected=VkUpgradeChoice.capture(data.entries())
        val last=data.entries().last();data.edit(last.id,ConnectionEdits.snapshot(last).put("name","Changed"))
        val before=data.serialize()
        assertThrows(IllegalArgumentException::class.java) {VkUpgradeChoice.applyTeams(data,expected)}
        assertEquals(before,data.serialize())
    }
}
