package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test

class CarrierCredentialAdmissionTest {
 @Test fun nativeOptInRequiresBothManualProbeFlagsAndAnActualCredentialSelection() {
  for(kind in listOf("qwdtt","wdtt","csqtt","socks"))
   for(probe in listOf(false,true))for(interactive in listOf(false,true))for(selected in listOf(false,true))
    assertEquals(kind in setOf("qwdtt","wdtt")&&probe&&interactive&&selected,
     CarrierCredentialAdmission.foregroundNative(kind,probe,interactive,selected))
 }
 @Test fun inheritedNativeAdmissionCannotLeakToAnAutomaticProbeOrNormalConnection() {
  val environment=mutableMapOf(CarrierCredentialAdmission.FOREGROUND_NATIVE_ENV to "1","OTHER" to "kept")
  CarrierCredentialAdmission.configureNative(environment,false)
  assertFalse(environment.containsKey(CarrierCredentialAdmission.FOREGROUND_NATIVE_ENV))
  assertEquals("kept",environment["OTHER"])
  CarrierCredentialAdmission.configureNative(environment,true)
  assertEquals("1",environment[CarrierCredentialAdmission.FOREGROUND_NATIVE_ENV])
 }
 @Test fun explicitManualProbeCanReceiveTurnRepliesWhileProbeRestrictionRemainsSet() {
  assertTrue(CarrierCredentialAdmission.allowed(backgroundAdmission=true,serverProbe=true,interactiveServerProbe=true))
 }
 @Test fun automaticProbeAndHotCandidateCannotRequestAccountOrTeamsCredentials() {
  assertFalse(CarrierCredentialAdmission.allowed(true,true,false))
  assertFalse(CarrierCredentialAdmission.allowed(true,false,false))
  assertFalse(CarrierCredentialAdmission.allowed(true,false,true))
 }
 @Test fun activeConnectionAndPromotedOwnerRetainCredentialAccess() {
  assertTrue(CarrierCredentialAdmission.allowed(false,false,false))
  assertTrue(CarrierCredentialAdmission.allowed(false,true,true))
 }
}
