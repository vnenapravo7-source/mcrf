package org.mcrf.client

import android.content.Context
import android.net.Network
import org.json.JSONObject
import java.util.function.BooleanSupplier

/** Explicit per-rule server bindings admitted by the bundled native router. */
internal class MixedNativeRoutePlan private constructor(
    private val routes:RouteServerPlan,
    private val routingJson:String,
    private val nativeExitId:String?,
) {
    fun entries():List<ServerImport.Server> = routes.entries

    fun prepare(
        context:Context,
        compiled:JSONObject,
        physical:Network,
        boundIds:Set<String>,
        cancelled:BooleanSupplier,
        strictIngress:Boolean,
        strictUdp:Boolean = strictIngress,
        mainEgress:BsNativeRoutingSnapshot.Egress? = null,
        startPacketExit:((ServerImport.Server,String,BsNativeRoutingSnapshot.Egress)->OwnedWgChainHop)?=null,
    ):Prepared {
        check(!cancelled.asBoolean){"Подготовка серверов правил отменена."}
        val entries=entries().filterNot {it.id in boundIds}
        val carriers=entries.filter {it.carrier!=null}
        carriers.forEach {entry->
            require(BsNativeContract.routerTransport(context,requireNotNull(entry.carrier),true)){
                "Сервер «${entry.name}» не поддерживает автономный выход правила."
            }
        }
        val optionalSettings=OptionalCoreStore(context).load()
        val tuning=CoreTuningStore(context).load()
        val optional=OptionalCorePlan(compiled,optionalSettings,tuning,
            nativeExitId?.let(RouteServerPlan::tag))
            .entries().associateBy {it.tag}
        val routing=JSONObject(routingJson)
        val packetExit=entries.singleOrNull {it.id==nativeExitId&&RouteServerPlan.wireGuardExitEligible(it)}
        val launchPacketExit:(()->OwnedWgChainHop)?=packetExit?.let {exit->
            val main=requireNotNull(mainEgress) { RouteServerPlan.CHAIN_SCOPE }
            require(main.serverId!=exit.id&&main.verifiedUdpRelay) {
                "Для выхода WG/AWG нужен вход с проверенным аутентифицированным UDP SOCKS5."
            }
            val launch=requireNotNull(startPacketExit) { RouteServerPlan.CHAIN_SCOPE }
            val dial=NativeDefaultExit.wireGuardExitDial(exit)
            val snapshot=EngineUpdatePacket.capture(context)
            require(snapshot.packetPipe&&snapshot.packetFlow&&snapshot.packetRelay) {
                "Установленный WG/AWG не поддерживает выход через другой сервер. Обновите модуль."
            }
            main.requireOwnedUdpAssociation()
            val start:()->OwnedWgChainHop = { launch(exit,dial,main) }
            start
        }
        val protocols=entries.filter {it.carrier==null&&it.id!=packetExit?.id}.associate {entry->
            val request=if(entry.id==nativeExitId){
                requireNotNull(mainEgress) { RouteServerPlan.CHAIN_SCOPE }
                NativeDefaultExit.request(entry,mainEgress,tuning,optionalSettings)
            }else if(CompactProtocolPolicy.eligible(entry)){
                CompactProtocolSession.standaloneRequest(context,entry,routing)
            }else optional[RouteServerPlan.tag(entry.id)]?.request
            require(request!=null&&request.kind in setOf("xray","tls-core",CompactProtocolPolicy.KIND)){
                "Сервер «${entry.name}» не поддерживает автономный выход правила."
            }
            entry.id to request.copy(physicalNetworkHandle=physical.networkHandle)
        }
        protocols.values.forEach {request->OptionalCoreProcess.check(context,request,cancelled,strictIngress)}
        check(!cancelled.asBoolean&&DirectAccessCheck.physical(context)==physical){
            "Физическая сеть или подключение изменились во время проверки серверов правил."
        }
        return Prepared(carriers,protocols,physical,strictIngress,strictUdp,launchPacketExit)
    }

    internal class Prepared(
        private val carriers:List<ServerImport.Server>,
        private val protocols:Map<String,OptionalCoreConfig.Request>,
        private val physical:Network,
        private val strictIngress:Boolean,
        private val strictUdp:Boolean,
        private val launchPacketExit:(()->OwnedWgChainHop)?,
    ) {
        fun start(context:Context,cancelled:BooleanSupplier):MixedNativeRouteSession {
            val bindings=mutableListOf<BsNativeRoutingSnapshot.Egress>()
            val owners=mutableListOf<AutoCloseable>()
            val protocolsStarted=linkedMapOf<String,OptionalCoreProcess>()
            var packetExit:OwnedWgChainHop?=null
            var carrierSession:RouteServerSession?=null
            try {
                check(!cancelled.asBoolean&&DirectAccessCheck.physical(context)==physical){
                    "Физическая сеть или подключение изменились перед запуском серверов правил."
                }
                if(carriers.isNotEmpty()){
                    val session=RouteServerSession.startForBsRouter(context,carriers,physical,cancelled,strictUdp=strictUdp)
                    owners.add(session)
                    carrierSession=session
                    bindings+=session.bsBindings()
                }
                protocols.forEach { (id,request)->
                    check(!cancelled.asBoolean){"Запуск серверов правил отменён."}
                    val worker=OptionalCoreProcess.start(context,request,cancelled,vpn=true,vpnUidBypassConfigured=false,strictIngress=strictIngress)
                    owners.add(worker)
                    protocolsStarted[id]=worker
                    bindings.add(worker.bsEgress(id))
                }
                launchPacketExit?.let { launch->
                    check(!cancelled.asBoolean) { "Запуск выходного WG/AWG отменён." }
                    val packet=launch()
                    owners.add(packet)
                    packetExit=packet
                    bindings.add(packet.egress)
                }
                val session=MixedNativeRouteSession(bindings,physical,carrierSession,protocolsStarted,owners,packetExit)
                check(!cancelled.asBoolean){"Запуск серверов правил отменён."}
                session.requireCurrent(context)
                return session
            }catch(error:Throwable){
                OptionalCoreRetirement.fail(error,OptionalCoreRetirement(owners.asReversed()))
            }
        }
    }

    companion object {
        fun capture(state:JSONObject,catalogue:List<ServerImport.Server>,nativeExitId:String?=null):MixedNativeRoutePlan {
            if(nativeExitId==null)RouteServerPlan.requireNoChain(state)
            else require(nativeExitId==RouteServerPlan.defaultExitId(state)&&!RouteServerPlan.hasChainedRule(state)) { RouteServerPlan.CHAIN_SCOPE }
            require(!RoutingConnectionBinding.enabled(state)&&!state.has(RoutingConnectionBinding.RUNTIME)&&
                !state.has(RoutingConnectionBinding.DEFAULT)){
                "Автономные серверы отдельных правил требуют ручных назначений без привязки групп."
            }
            val rules=GeoDataConfig.orderedRules(state)
            repeat(rules.length()){index->
                val rule=rules.getJSONObject(index)
                require(!rule.optBoolean("enabled",true)||!rule.has(RouteServerPlan.POOL)&&!rule.has(RouteServerPlan.AUTO)){
                    "Автономный выход правила поддерживает один явно выбранный сервер."
                }
            }
            return MixedNativeRoutePlan(RouteServerPlan(state,catalogue,nativeExitId=nativeExitId),state.toString(),nativeExitId)
        }
    }
}

internal class MixedNativeRouteSession(
    bindings:List<BsNativeRoutingSnapshot.Egress>,
    private val physical:Network,
    private val carriers:RouteServerSession?,
    protocols:Map<String,OptionalCoreProcess>,
    owners:List<AutoCloseable>,
    private val packetExit:OwnedWgChainHop?=null,
):AutoCloseable {
    private val egresses=bindings.toList()
    private val byId=protocols.toMap()
    private val retirement=OptionalCoreRetirement(owners.asReversed())
    private val failures=RouteWorkerFailures(byId.keys+listOfNotNull(packetExit?.egress?.serverId))
    val physicalNetworkHandle:Long get()=physical.networkHandle
    val packetExitModuleSha:String? get()=packetExit?.moduleSha

    fun bindings():List<BsNativeRoutingSnapshot.Egress> = egresses.toList()
    fun streamProfiles():Map<String,JSONObject> = carriers?.streamProfiles().orEmpty()
    fun satisfiesCarrierOwnerIsolation(context: Context): Boolean = carriers?.satisfiesCarrierOwnerIsolation(context) != false

    fun requireCurrent(context:Context) {
        check(!retirement.isRequested()&&DirectAccessCheck.physical(context)==physical&&byId.values.all {it.isAlive()}&&
            packetExit?.alive()!=false){
            "Сеть или транспорт серверов правил изменились во время запуска."
        }
        carriers?.requireCurrentPhysical(context)
    }

    fun reportFailures(notify:(String)->Unit) {
        if(retirement.isRequested())return
        carriers?.reportFailures {notify("Транспорт сервера правила завершился.")}
        val alive=byId.filterValues {it.isAlive()}.keys+listOfNotNull(packetExit?.takeIf {it.alive()}?.egress?.serverId)
        failures.sample(alive,retirement.isRequested()).forEach {id->
            notify(if(id==packetExit?.egress?.serverId)"Выходной транспорт WG/AWG завершился."
                else byId.getValue(id).diagnostic("транспорт сервера правила")?:"Транспорт сервера правила завершился.")
        }
    }

    override fun close()=retirement.close()
}
