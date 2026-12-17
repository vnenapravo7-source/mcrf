package org.mcrf.client

import org.json.JSONObject

/** Negotiation only, not a native test result. An old installed module never
 * acquires new features from the main application's version or old consent. */
data class SteerSnapshotContract(val model:Int,val ipv6:Boolean,val authenticatedProxy:Boolean,val perRuleDns:Boolean=false,val perAppRules:Boolean=false,val presetRules:Boolean=false,val geoRules:Boolean=false,val nativeAddressRules:Boolean=false,val perFlowRules:Boolean=false,val proxyOriginalRequest:Boolean=false,val ipv4Compatibility:Boolean=false,val independentProbe:Boolean=false,val internalRouteBackend:Boolean=false,val geoSelectorLimit:Int=64,val happAsIs:Boolean=false,val parallelProbe:Boolean=false) {
    fun supportsProxyFlow():Boolean = model==2&&authenticatedProxy&&perAppRules&&perFlowRules&&proxyOriginalRequest
    internal fun requireGeoCapacity(selectors:Set<Int>) {
        require(selectors.size<=geoSelectorLimit&&selectors.all {it in 0 until geoSelectorLimit}) {
            "Обнови модуль Steer для профиля с расширенным набором GeoIP/GeoSite."
        }
    }
    companion object {
        fun parse(capabilities:JSONObject):SteerSnapshotContract {
            fun exact(key:String,wanted:Long):Boolean {
                val value=capabilities.opt(key)
                return (value is Int||value is Long)&&(value as Number).toLong()==wanted
            }
            require(exact("api_version",2)) {"Несовместимый интерфейс Steer."}
            if(!capabilities.has("mcrf_snapshot_model"))return SteerSnapshotContract(1,false,false)
            require(exact("mcrf_snapshot_model",2)) {"Неизвестная модель настроек Steer."}
            val v6=capabilities.opt("ipv6")=="capture_v6_native"
            val proxy=capabilities.opt("local_proxy")=="authenticated_http_socks_vpn"
            val geo=capabilities.opt("geo_rules")=="owned_pinned_geo"
            val geoSelectorLimit=when {
                geo&&exact("geo_selector_limit",2048) -> 2048
                geo&&exact("geo_selector_limit",256) -> 256
                else -> 64
            }
            val happAsIs=capabilities.opt("happ_domain_strategy")=="literal_ip_asis_v1"
            val probe = capabilities.opt("independent_probe")
            val parallel = probe == SteerProbeSpec.CAPABILITY
            return SteerSnapshotContract(2,v6,proxy,capabilities.opt("per_rule_dns")=="owned_udp_doh_dot",capabilities.opt("per_app_routing")=="original_socket_uid",capabilities.opt("preset_rules")=="owned_srs_address",geo,capabilities.opt("native_address_rules")=="owned_pinned_address",capabilities.opt("per_flow_routing")=="original_socket_tuple",capabilities.opt("local_proxy_flow")=="observed_control_request",capabilities.opt("ipv4_compatibility")=="managed_dns_a_only",parallel || probe == SteerProbeSpec.LEGACY_CAPABILITY,capabilities.opt("route_backend")==SteerRouteBackendSpec.CAPABILITY,geoSelectorLimit,happAsIs,parallel)
        }
    }
}
