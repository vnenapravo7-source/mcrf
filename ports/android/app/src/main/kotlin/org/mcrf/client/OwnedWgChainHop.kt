package org.mcrf.client

import android.content.Context
import org.json.JSONObject
import org.mcrf.engine.spi.v1.Platform

/** WG/AWG hop with one owned packet worker and a private flow adapter. */
internal class OwnedWgChainHop private constructor(
    val egress:BsNativeRoutingSnapshot.Egress,
    val moduleSha:String,
    private val worker:ClientPrimaryWorker,
    private val adapter:OwnedWgFlowAdapter,
    private val retirement:OptionalCoreRetirement,
):AutoCloseable {
    fun alive()=worker.state=="PACKET_PIPE_STARTED"&&adapter.alive()
    override fun close()=retirement.close()
    override fun toString()="OwnedWgChainHop(redacted)"

    /** Provisioning owns the flow listener until a packet worker adopts it.
     * An admission failure retires both resources together. */
    class PreparedFlow internal constructor(
        private val entry:ServerImport.Server,
        private val profile:WireGuardProfile.Profile,
        private val plan:CompactWireGuardPlan.Plan,
        private val dial:String,
        private val snapshot:EngineUpdatePacket.Snapshot,
        private var adapter:OwnedWgFlowAdapter?,
    ):AutoCloseable {
        fun flowBinding():JSONObject {
            val flow=checkNotNull(adapter) {"PACKET_FLOW_ALREADY_ADOPTED"}
            return JSONObject().put("port",flow.port).put("username",flow.username).put("password",flow.password)
        }

        fun attach(context:Context,generation:Long,platform:Platform,slot:Int,cancelled:()->Boolean,
                   relay:BsNativeRoutingSnapshot.Egress?,onDeath:()->Unit):OwnedWgChainHop {
            val flow=checkNotNull(adapter) {"PACKET_FLOW_ALREADY_ADOPTED"}
            check(relay==null||snapshot.packetRelay) {"PACKET_RELAY_CAPABILITY_REQUIRED"}
            adapter=null
            var worker:ClientPrimaryWorker?=null
            try{
                check(!cancelled()&&flow.alive()) {"PACKET_FLOW_CANCELLED"}
                val owned=try {
                    ClientPrimaryWorker.connectPacketRoute(context,generation,platform,snapshot.apkSha256,slot,onDeath)
                }catch(pending:ClientPrimaryWorker.CleanupPending){worker=pending.worker;throw pending}
                worker=owned
                val relayEntry=relay?.let {
                    check(it.serverId!=entry.id) {"PACKET_RELAY_ENTRY"}
                    it.asPacketRelay(plan.endpoint)
                }
                flow.duplicatePacket().use {owned.openPacketRoute(profile.conf(),it,dial,relayEntry)}
                check(!cancelled()&&flow.alive()) {"PACKET_FLOW_CANCELLED"}
                val egress=BsNativeRoutingSnapshot.Egress(entry.id,flow.port,flow.username,flow.password,verifiedUdpRelay=true)
                return OwnedWgChainHop(egress,snapshot.apkSha256,owned,flow,OptionalCoreRetirement(listOf(owned,flow)))
            }catch(error:Throwable){
                OptionalCoreRetirement.fail(error,OptionalCoreRetirement(listOfNotNull(worker,flow)))
            }
        }

        override fun close() {
            adapter?.close()
            adapter=null
        }
        override fun toString()="PreparedFlow(redacted)"
    }

    companion object {
        fun checkModule(context:Context,relayed:Boolean,verifyPeer:Boolean=false) {
            val module=try {EngineUpdatePacket.installation(context)}
                catch(_:android.content.pm.PackageManager.NameNotFoundException){throw ClientOptionalCoreRequired(WgAddonPolicy.KIND)}
            val pipe=PacketPipeAdmission.admitted(module.metaData?.get(org.mcrf.engine.protocol.pipe.v1.PacketPipeBackend.METADATA))
            val relay=PacketPipeAdmission.relayAdmitted(
                module.metaData?.get(org.mcrf.engine.protocol.pipe.v1.PacketPipeBackend.Relay.METADATA),pipe)
            require(EngineUpdatePacket.hasFlowAdapter(module)&&(!relayed||relay)) {
                "Установленный WG/AWG не поддерживает этот режим цепочки. Обновите модуль."
            }
            require(!verifyPeer||module.metaData?.getString("org.mcrf.engine.protocol.socks-peer-proof")=="owned_socks_peer_proof_v1") {
                "Установленный WG/AWG не поддерживает защищённый канал с Xray. Обновите модуль."
            }
        }

        fun validateDefaultEntry(context:Context,source:org.json.JSONObject,state:org.json.JSONObject,
                                 entry:ServerImport.Server,exit:ServerImport.Server,vpn:Boolean):String {
            require(NativeDefaultExit.requireScope(state,vpn,entry.id)==exit.id) {NativeDefaultExit.UNSUPPORTED}
            NativeDefaultExit.preflight(exit,entry)
            BsNativeProfilePreparation.replaceStandaloneWireGuardEndpoint(org.json.JSONObject(source.toString()),entry)
            val host=RouteRules.literal(entry.host)
            require(host!=null&&!host.isAnyLocalAddress&&!host.isLoopbackAddress&&!host.isLinkLocalAddress&&!host.isMulticastAddress) {
                "Для входа WG/AWG в цепочке укажите IP сервера."
            }
            val dial=requireNotNull(host.hostAddress)
            CompactWireGuardPlan.prepare(WireGuardProfile.fromEndpoint(requireNotNull(entry.endpoint),entry.name,entry.profileDns),dial)
            checkModule(context,relayed=RouteServerPlan.wireGuardExitEligible(exit))
            BsNativeContract.requireBundledRouter(context)
            if(exit.endpoint==null&&EnginePackages.missing(context,setOf("xray")).isNotEmpty())throw ClientOptionalCoreRequired("xray")
            return dial
        }

        fun start(context:Context,entry:ServerImport.Server,dial:String,generation:Long,
                  platform:Platform,slot:Int,cancelled:()->Boolean,
                  relay:BsNativeRoutingSnapshot.Egress?=null,expectedModuleSha:String?=null,onDeath:()->Unit={}):OwnedWgChainHop {
            return prepareFlow(context,entry,dial,cancelled,relay!=null,expectedModuleSha).use {flow->
                flow.attach(context,generation,platform,slot,cancelled,relay,onDeath)
            }
        }

        fun prepareFlow(context:Context,entry:ServerImport.Server,dial:String,cancelled:()->Boolean,
                        relayed:Boolean,expectedModuleSha:String?,verifyPeer:Boolean=false):PreparedFlow {
            check(entry.endpoint!=null&&!cancelled()) {"PACKET_FLOW_PROFILE"}
            val profile=WireGuardProfile.fromEndpoint(entry.endpoint,entry.name,entry.profileDns)
            val plan=CompactWireGuardPlan.prepare(profile,dial)
            val snapshot=EngineUpdatePacket.capture(context)
            require(expectedModuleSha==null||snapshot.apkSha256==expectedModuleSha) {"RECOVERY_PACKET_IDENTITY_CHANGED"}
            require(snapshot.packetPipe&&snapshot.packetFlow&&(!relayed||snapshot.packetRelay)) {
                "Установленный WG/AWG не поддерживает этот режим цепочки. Обновите модуль."
            }
            val adapter=OwnedWgFlowAdapter.open(context,snapshot,plan,cancelled,verifyPeer)
            return PreparedFlow(entry,profile,plan,dial,snapshot,adapter)
        }
    }
}
