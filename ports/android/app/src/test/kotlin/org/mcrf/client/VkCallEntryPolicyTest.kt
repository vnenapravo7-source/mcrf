package org.mcrf.client

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class VkCallEntryPolicyTest {
 private class Memory:VkRelayPersistence {
  val root=JSONObject()
  override fun get(section:String)=JSONObject(root.optJSONObject(section)?.toString()?:"{}")
  override fun update(section:String,change:(JSONObject)->Unit){val copy=get(section);change(copy);root.put(section,copy)}
  override fun remove(section:String){root.remove(section)}
 }
 private fun profile(kind:String)=JSONObject().put("type",kind).put("name","Fixture")
  .put("server","192.0.2.1").put("server_port",56000).put("password","fixture-password")
  .put("hashes",JSONArray().put("A".repeat(43)))
 @Test fun absentGlobalSettingPreservesEveryServerChoice() {
  val store=Memory();val account=VkRelayAccount(store)
  assertEquals(VkCallEntryPolicy.SERVER,account.callEntryMode())
  for(kind in listOf("qwdtt","wdtt","csqtt"))for(teams in listOf(true,false)) {
   val source=profile(kind).put(VkRelayRuntime.EXPLICIT_GUEST,true)
   if(teams)source.put(VkTeamsProfile.KEY,"teams")
   assertEquals(source.toString(),account.effectiveProfile(source).toString())
  }
 }
 @Test fun globalModesOverrideRuntimeWithoutRewritingProfilesOrIndividualConsent() {
  for(kind in listOf("qwdtt","wdtt","csqtt")) {
   val store=Memory();val account=VkRelayAccount(store)
   val source=profile(kind).put(VkRelayRuntime.EXPLICIT_GUEST,true)
   val before=source.toString();account.setExistingCallConsent(source,false)
   account.setCallEntryMode(VkCallEntryPolicy.ACCOUNT)
   val effective=account.effectiveProfile(source)
   assertFalse(effective.has(VkRelayRuntime.EXPLICIT_GUEST));assertTrue(account.joinsExistingCall(source))
   assertEquals(false,account.serverExistingCallMode(source))
   account.setCallEntryMode(VkCallEntryPolicy.TEAMS)
   assertTrue(VkTeamsProfile.uses(account.effectiveProfile(source)));assertFalse(account.joinsExistingCall(source))
   val runtime=VkRelayRuntime.prepareForConnection("fixture",source,account)
   assertTrue(VkTeamsProfile.uses(runtime));assertFalse(runtime.has(VkRelayRuntime.EXPLICIT_GUEST))
   assertThrows(IllegalArgumentException::class.java){VkRelayRuntime.prepareForProbe(source,account)}
   account.setCallEntryMode(VkCallEntryPolicy.SERVER)
   assertEquals(before,account.effectiveProfile(source).toString());assertFalse(account.joinsExistingCall(source))
   assertEquals(before,source.toString())
   AndroidDeployBackupSettings.validate(store.root)
  }
 }
 @Test fun accountModeDoesNotInventMissingCallsOrChangeUnrelatedProtocols() {
  val source=profile("qwdtt").put(VkTeamsProfile.KEY,"teams").put("hashes",JSONArray())
  assertThrows(IllegalArgumentException::class.java){VkCallEntryPolicy.effective(source,VkCallEntryPolicy.ACCOUNT)}
  for(mode in VkCallEntryPolicy.choices.keys) {
   val unrelated=JSONObject().put("type","olcrtc").put("name","Fixture")
   assertEquals(unrelated.toString(),VkCallEntryPolicy.effective(unrelated,mode).toString())
  }
 }
 @Test fun malformedGlobalModeIsRejectedByRestoreAndSetter() {
  for(value in listOf<Any>("invalid",true,1))assertThrows(IllegalArgumentException::class.java) {
   AndroidDeployBackupSettings.validate(JSONObject().put("vkSettings",JSONObject().put(VkCallEntryPolicy.KEY,value)))
  }
  assertThrows(IllegalArgumentException::class.java){VkRelayAccount(Memory()).setCallEntryMode("invalid")}
 }
}
