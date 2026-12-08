package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ConditionProfilesPreviewTest {
    private fun configuration(target:String)=NetworkProfileConfiguration(
        RouteRules.defaults().put("defaultTarget",target).toString(),"[]","{\"automatic\":false}")
    private fun values():Map<String,String> {
        val current=configuration("proxy");val target=configuration("block")
        val section=ConditionProfiles.json(listOf(ConditionProfile("wifi","PRIVATE_PROFILE_NAME",ProfileCondition.WIFI,configuration=target)))
            .put("activeId",NetworkProfileSwitch.DEFAULT).put("fallback",current.json())
        return mapOf("routing.enc" to current.routing,"connections.enc" to JSONObject().put("servers",JSONArray()).put("subscriptions",JSONArray()).toString(),
            "profile.enc" to "PRIVATE_SECRET","preferences.enc" to JSONObject().put("automatic",false).put(ConditionProfiles.KEY,section).toString())
    }
    @Test fun networkTransitionIsReadOnlyUntilApprovalAndUsesThePreviewSnapshot() {
        val current=values();val saved=current.toMap()
        val preview=requireNotNull(ConditionProfilesApply.prepareNetworkTransition(current,ConditionEnvironment(wifi=true)))
        assertEquals(saved,current)
        assertFalse(preview.groups.toString().contains("PRIVATE"))
        var applied=current
        preview.apply({current},{},{applied=it})
        assertEquals("block",JSONObject(applied.getValue("routing.enc")).getString("defaultTarget"))
        assertEquals("PRIVATE_SECRET",applied.getValue("profile.enc"))
        assertEquals("wifi",JSONObject(applied.getValue("preferences.enc")).getJSONObject(ConditionProfiles.KEY).getString("activeId"))
        assertNull(ConditionProfilesApply.prepareNetworkTransition(applied,ConditionEnvironment(wifi=true)))
        val fallback=requireNotNull(ConditionProfilesApply.prepareNetworkTransition(applied,ConditionEnvironment()))
        fallback.apply({applied},{},{next->assertEquals("proxy",JSONObject(next.getValue("routing.enc")).getString("defaultTarget"))})
    }
    @Test fun safeModeAndStaleConfigurationCannotApplyNetworkTransitions() {
        val current=values()
        assertNull(ConditionProfilesApply.prepareNetworkTransition(current,ConditionEnvironment(wifi=true),true))
        val preview=requireNotNull(ConditionProfilesApply.prepareNetworkTransition(current,ConditionEnvironment(wifi=true)))
        val stale=current+("profile.enc" to "PRIVATE_NEW_SECRET")
        assertThrows(IllegalArgumentException::class.java){preview.apply({stale},{},{fail("stale network preview committed")})}
    }
    @Test fun approvedAutomaticProfileCapturesLatestOrdinaryRoutesAndRestoresThem() {
        val original=values()
        val updated=original+("routing.enc" to configuration("direct").routing)
        val lease=ChangePreviewPolicy.Lease("approved",ChangePreviewPolicy.tokens(original),false)
        val plan=requireNotNull(ConditionProfilesApply.networkPlan(updated,ConditionEnvironment(wifi=true),authoritative=true))
        var applied=updated
        plan.preview.apply({updated},{},{applied=it})
        assertEquals("block",JSONObject(applied.getValue("routing.enc")).getString("defaultTarget"))
        val captured=plan.section.getJSONObject("fallback")
        assertEquals("direct",captured.getJSONObject("routing").getString("defaultTarget"))
        val receipt=requireNotNull(ChangePreviewPolicy.restorationToken(updated,applied,lease))
        val renewed=ChangePreviewPolicy.Lease("renewed",lease.tokens+receipt,false)
        assertTrue(renewed.permitsProfile(plan.section,NetworkProfileSwitch.DEFAULT))
        val returned=requireNotNull(ConditionProfilesApply.networkPlan(applied,ConditionEnvironment(),authoritative=true))
        returned.preview.apply({applied},{},{next->assertEquals("direct",JSONObject(next.getValue("routing.enc")).getString("defaultTarget"))})
    }
    @Test fun ordinaryRoutesAreReadAtEveryDepartureWithoutRewritingTheActiveProfile() {
        val before=values()+("routing.enc" to configuration("direct").routing)
        val preview=ConditionProfilesApply.prepareSelection(before,"wifi",preserveApproved=true)
        var after=before
        preview.apply({before},{},{after=it})
        val section=JSONObject(after.getValue("preferences.enc")).getJSONObject(ConditionProfiles.KEY)
        assertEquals("direct",section.getJSONObject("fallback").getJSONObject("routing").getString("defaultTarget"))
        assertEquals(configuration("block"),ConditionProfiles.fromJson(section).single().configuration)
        assertNull(ConditionProfilesApply.networkPlan(after,ConditionEnvironment(wifi=true),authoritative=true))
    }
}
