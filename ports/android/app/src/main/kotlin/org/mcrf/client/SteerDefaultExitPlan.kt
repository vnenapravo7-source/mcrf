package org.mcrf.client

import org.json.JSONObject
import java.net.Inet4Address

/** Scope shared by Steer's UI preflight and its protocol-only service worker. */
internal class SteerDefaultExitPlan private constructor(
    val profile: String,
    val dial: String,
) {
    override fun toString() = "SteerDefaultExitPlan(redacted)"

    companion object {
        fun preflight(context:android.content.Context, source:JSONObject, state:JSONObject, entry:ServerImport.Server,
                      exit:ServerImport.Server, vpn:Boolean) {
            capture(source,state,entry,exit,vpn)
            SteerRouteTuning.requireSupported(CoreTuningStore(context).load())
            require(ClientPrimarySelection.steerContract(context).internalRouteBackend) {
                "Установленный Steer не поддерживает локальный вход цепочки."
            }
            BsNativeContract.requireBundledRouter(context)
            if(RouteServerPlan.wireGuardExitEligible(exit)){
                requireUdpRelay(context)
                OwnedWgChainHop.checkModule(context,relayed=true)
            }
            else if(EnginePackages.missing(context,setOf("xray")).isNotEmpty())throw ClientOptionalCoreRequired("xray")
            PresetAssets.requireAvailable(context,state)
        }

        fun requireUdpRelay(context:android.content.Context) {
            val installed=EngineUpdatePrimary.installation(context,"steer")
            require(installed.metaData?.get("org.mcrf.engines.steer.socks-udp-source-port")==1) {
                "Для выхода WG/AWG обновите Steer с поддержкой закреплённого UDP-порта."
            }
        }

        fun supportsPacketExitEntry(entry:ServerImport.Server):Boolean =
            SteerProbePlan.supports(entry) && entry.protocol in setOf("vless","vmess","trojan","ss","shadowsocks","socks","socks5","hysteria2") &&
                entry.outbound?.optString("network")!="tcp" &&
                (entry.protocol !in setOf("socks","socks5") || entry.outbound?.optString("version","5")=="5")

        fun capture(source: JSONObject, state: JSONObject, entry: ServerImport.Server,
                    exit: ServerImport.Server, vpn: Boolean): SteerDefaultExitPlan {
            require(NativeDefaultExit.requireScope(state, vpn, entry.id) == exit.id &&
                !entry.whitelists && SteerProbePlan.supports(entry) &&
                !source.has("mcrf_carrier") && !source.has("mcrf_bs") &&
                source.optJSONObject("route")?.optString("final") == ServerImport.tag(entry) &&
                !CsqttRoutingPrecedence.hasSourceRules(source) && (source.optJSONArray("endpoints")?.length() ?: 0) == 0) {
                NativeDefaultExit.UNSUPPORTED
            }
            val dial = RouteRules.literal(entry.host)
            require(dial is Inet4Address && !dial.isLoopbackAddress && !dial.isAnyLocalAddress &&
                !dial.isMulticastAddress) { "Для входа Steer в этой связке нужен IPv4-адрес сервера." }
            val outputs = source.getJSONArray("outbounds")
            val selected = ServerImport.tag(entry)
            val actual = (0 until outputs.length()).map(outputs::getJSONObject).single {
                it.optString("type") != "direct"
            }
            val baseline = ServerImport.build(listOf(entry),entry.id,false,60,50,"Cloudflare").getJSONArray("outbounds")
            val expected = (0 until baseline.length()).map(baseline::getJSONObject).single {
                it.optString("tag") == selected
            }
            require(RoutingDefaultsEdits.equivalent(actual,expected)) { "Профиль входа Steer изменился." }
            if(RouteServerPlan.wireGuardExitEligible(exit)) {
                require(supportsPacketExitEntry(entry)) {
                    "Для выхода WG/AWG сервер входа должен передавать UDP."
                }
            }
            NativeDefaultExit.preflight(exit,entry)
            return SteerDefaultExitPlan(SteerProbePlan.profile(entry),requireNotNull(dial.hostAddress))
        }
    }
}
