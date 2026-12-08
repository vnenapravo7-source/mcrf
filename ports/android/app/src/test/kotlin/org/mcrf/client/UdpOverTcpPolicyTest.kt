package org.mcrf.client
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
class UdpOverTcpPolicyTest {
 private fun node(version:String,option:Any)=JSONObject().put("type","socks").put("server","192.0.2.1").put("server_port",1080).put("version",version).put("udp_over_tcp",option)
 private fun config(node:JSONObject)=JSONObject().put("inbounds",JSONArray().put(JSONObject().put("type","mixed").put("listen","127.0.0.1").put("listen_port",10808))).put("outbounds",JSONArray().put(node))
 private fun rejects(block:()->Unit){try{block();fail("SOCKS4 UOT must fail before runtime dial/DNS")}catch(error:IllegalArgumentException){assertEquals(UdpOverTcpPolicy.SOCKS4_UNSUPPORTED,error.message)}}
 @Test fun reservedHandshakeIsRejectedAtEveryPrimaryEnvelopeBeforeNativeStart(){
  for(option in listOf<Any>(true,JSONObject().put("enabled",true).put("version",1),JSONObject().put("enabled",true).put("version",2))){
   val source=config(node("4",option));val original=source.toString()
   rejects{ClientPrimarySelection.envelope(source,false,false)}
   rejects{ClientPrimaryCoreConfig.envelope(source,false,false)}
   rejects{ClientPrimaryCoreConfig.probeEnvelope(JSONObject(source.toString()).apply{remove("inbounds")})}
   assertEquals(original,source.toString())
  }
 }
 @Test fun socks4aAnd5PreserveAllSupportedUotVersionsWithoutConversion(){
  for(version in listOf("4a","5"))for(option in listOf<Any>(false,true,JSONObject().put("enabled",true).put("version",1),JSONObject().put("enabled",true).put("version",2))){val source=config(node(version,option));val before=source.toString();UdpOverTcpPolicy.validate(source);assertEquals(before,source.toString())}
 }
 @Test fun disabledUotKeepsSocks4Available(){for(option in listOf<Any>(false,JSONObject().put("enabled",false),JSONObject()))UdpOverTcpPolicy.validate(config(node("4",option)))}
 @Test fun serverBuildRejectsUnsupportedModeWithoutChangingOriginalProtocol(){
  val out=node("4",true);val entry=ServerImport.Server("owned-socks4","Owned SOCKS4","socks","192.0.2.1",1080,out,null,null)
  rejects{ServerImport.build(listOf(entry),entry.id,false,60,50,"Cloudflare")}
  assertEquals("4",out.getString("version"));assertTrue(out.getBoolean("udp_over_tcp"))
 }

}
