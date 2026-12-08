package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PacketProviderRoutingTest {
    private fun entry():ServerImport.Server {
        val key=java.util.Base64.getEncoder().encodeToString(ByteArray(32){1})
        return ServerImport.read("[Interface]\nPrivateKey=$key\nAddress=10.8.0.2/32\nDNS=10.8.0.1\n[Peer]\nPublicKey=$key\nEndpoint=192.0.2.1:51820\nAllowedIPs=0.0.0.0/0").single()
    }
    private fun domainState()=RouteRules.defaults().put("rules",JSONArray().put(JSONObject()
        .put("id","domain").put("name","domain").put("text","example.test").put("mode","addresses").put("target","direct").put("enabled",true)))
    private fun plan(entry:ServerImport.Server)=CompactWireGuardPlan.prepare(WireGuardProfile.parse(entry.original),"192.0.2.1")
    @Test fun serverOnlyPreflightDoesNotRejectExcludedLocalDomains() {
        val node=entry();val catalogue=ConnectionCatalogue("")
        catalogue.replaceSubscription("https://fixture.invalid/sub",listOf(node))
        catalogue.edit(node.id,JSONObject().put(ServerRoutingMode.KEY,"server"))
        val chosen=catalogue.entries().single();val local=domainState();val saved=local.toString()
        assertThrows(IllegalArgumentException::class.java){PacketRoutingSnapshot.prepare(local,plan(chosen))}
        val effective=ClientPacketSelection.connectionRouting(local,chosen,catalogue.subscriptions(),catalogue.entries())
        PacketRoutingSnapshot.prepare(effective,plan(chosen))
        val byOriginal=ClientPacketSelection.connectionRouting(local,chosen.original,catalogue.subscriptions(),catalogue.entries())
        PacketRoutingSnapshot.prepare(byOriginal,plan(chosen))
        val unknown=ClientPacketSelection.connectionRouting(local,chosen.original+"\n# unknown",catalogue.subscriptions(),catalogue.entries())
        assertThrows(IllegalArgumentException::class.java){PacketRoutingSnapshot.prepare(unknown,plan(chosen))}
        assertEquals(saved,local.toString())
    }
    @Test fun providerDomainsAreValidatedOnlyWhenTheirSourceIsSelected() {
        val node=entry();val catalogue=ConnectionCatalogue("")
        val profile=JSONObject().put("name","fixture").put("settings",JSONObject().put("rules",domainState().getJSONArray("rules"))
            .put("defaultTarget","proxy").put("globalDns",DnsConfig.defaults()))
        catalogue.replaceSubscription("https://fixture.invalid/sub",listOf(node),JSONObject().put("routing",profile))
        for(mode in ServerRoutingMode.choices.keys) {
            catalogue.edit(node.id,JSONObject().put(ServerRoutingMode.KEY,mode));val chosen=catalogue.entries().single()
            val effective=ClientPacketSelection.connectionRouting(RouteRules.defaults(),chosen,catalogue.subscriptions(),catalogue.entries())
            if(mode=="mcrf")PacketRoutingSnapshot.prepare(effective,plan(chosen))
            else assertThrows(IllegalArgumentException::class.java){PacketRoutingSnapshot.prepare(effective,plan(chosen))}
        }
    }
}
