package org.mcrf.client

import java.net.InetAddress
import java.net.URI
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** Projects the complete, resolved host snapshot supported by the Xray primary candidate.
 * Supports passthrough and FakeDNS for the full-tunnel candidate. */
internal object ClientXrayPrimaryProjection {
    private val tunAddresses = listOf("10.89.0.2/32", "fd00:89::2/128")
    private val captureRoutes = listOf("0.0.0.0/0", "::/0")
    private val ipv4 = Regex("""(?:0|[1-9][0-9]{0,2})(?:\.(?:0|[1-9][0-9]{0,2})){3}""")
    private val ipv6 = Regex("[0-9a-fA-F:]{2,39}")
    private val dnsLabel = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")
    private val uuid = Regex("[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}")
    private val fingerprintToken = Regex("[a-z0-9][a-z0-9_-]{0,95}")
    private val vision = setOf("xtls-rprx-vision","xtls-rprx-vision-udp443")
    private val vmessCiphers=setOf("auto","aes-128-gcm","chacha20-poly1305")

    class Rejected(val code: String) : IllegalArgumentException(describeRejection(code))

    fun describeRejection(code:String):String=when(code){
        "XRAY_PROFILE_UNSUPPORTED" -> "Xray отклонил параметры сервера. Проверьте протокол, транспорт и настройки TLS."
        "XRAY_FINGERPRINT_UNSUPPORTED" -> "Установленная версия Xray не распознаёт отпечаток TLS из профиля."
        "XRAY_WG_EXIT_UNSUPPORTED" -> "Xray не может запустить выбранный выход WireGuard. Нужны обычный WireGuard с числовым адресом и вход VLESS с поддержкой UDP."
        "XRAY_AWG_EXIT_UNSUPPORTED" -> "Для выхода AWG через Xray нужен вход VLESS с поддержкой нужного UDP-порта и выключенный FakeIP."
        "XRAY_ROUTING_UNSUPPORTED" -> "Xray не поддерживает текущую схему маршрутизации."
        "XRAY_DNS_UNSUPPORTED" -> "Xray отклонил параметры DNS для этого подключения."
        "XRAY_TUN_UNSUPPORTED" -> "Xray требует системный VPN со стандартными адресами и маршрутами IPv4 и IPv6."
        "XRAY_LOCAL_PROXY_UNSUPPORTED" -> "Xray не поддерживает текущие параметры локального прокси."
        "XRAY_VPN_OWNER_ISOLATION_UNSUPPORTED" -> "Основной Xray не поддерживает изоляцию VPN по владельцу приложения."
        "XRAY_SNAPSHOT_UNSUPPORTED" -> "Набор параметров подключения не поддерживается основным Xray."
        else -> "Xray отклонил параметры подключения."
    }

    data class TunPlan(val mtu: Int, val addresses: List<String>, val routes: List<String>, val dns: List<String>, val localProxyPort: Int)

    class AwgExit(val server:ServerImport.Server, val address:String, val port:Int) {
        fun same(other:AwgExit)=server.id==other.server.id&&address==other.address&&port==other.port&&
            server.endpoint?.toString()==other.server.endpoint?.toString()&&
            server.profileDns==other.server.profileDns
        override fun toString()="AwgExit(redacted)"
    }

    class Prepared internal constructor(
        private val encodedProfile: String,
        val settingsJson: String,
        private val mtu: Int,
        private val dns: List<String>,
        private val localProxyPort: Int,
        val requiresBootstrap: Boolean,
        val usesWireGuardExit: Boolean,
        val usesTrojan: Boolean,
        val usesVmess: Boolean,
        val awgExit:AwgExit?=null,
    ) {
        val profileJson: String
            get() {
                kotlin.check(!requiresBootstrap) { "XRAY_BOOTSTRAP_REQUIRED" }
                return encodedProfile
            }
        val usesFullProfile:Boolean get()=JSONObject(encodedProfile).has("fullProfile")

        /** The full projection contains credentials. Only allowlisted fields appear here. */
        fun diagnosticRoute():String {
            val profile=JSONObject(profileJson)
            if(profile.has("fullProfile"))return "Xray · полный профиль · "+if(profile.optString("routingMode")=="server")"правила провайдера"else"правила MCRF"
            fun socket(address:String,port:Int)=if(':' in address)"[$address]:$port" else "$address:$port"
            fun peer(outbound:JSONObject):String {
                val protocol=when(outbound.optString("protocol")){
                    "trojan"->"Trojan"
                    "vmess"->"VMess"
                    else->"VLESS"
                }
                val transport=outbound.optJSONObject("transport")?.optString("type") ?: "tcp"
                val security=if(outbound.has("reality"))"REALITY" else "TLS"
                return "$protocol/$transport/$security ${socket(outbound.getString("address"),outbound.getInt("port"))}"
            }
            val exit=awgExit?.let {"AWG ${socket(it.address,it.port)}"}
                ?:profile.optJSONObject("wgExit")?.let {"WireGuard ${socket(it.getString("peerAddress"),it.getInt("peerPort"))}"}
                ?:profile.optJSONObject("exit")?.let(::peer)
            val settings=JSONObject(settingsJson)
            val dnsMode=when {
                settings.optBoolean("fakeIp")->"FakeIP"
                settings.has("dohUrl")->"DoH через выход"
                else->"UDP через выход"
            }
            return "Вход: ${peer(profile)} · выход: ${exit ?: "входной сервер"} · DNS: $dnsMode"
        }

        /** Native PLAN can validate transport/TLS syntax off network using test addresses. */
        fun forValidation():Prepared {
            if(!requiresBootstrap)return this
            if(usesFullProfile){var index=0;return resolveHosts {val value=index++;"${listOf("192.0.2","198.51.100","203.0.113")[value/254]}.${value%254+1}"}}
            val profile=JSONObject(encodedProfile)
            val reserved=peers(profile).mapNotNull {it.opt("address") as? String}.toSet()+
                listOfNotNull(profile.optJSONObject("wgExit")?.optString("peerAddress"))
            val placeholders=(1..4).map {"192.0.2.$it"}.filterNot(reserved::contains).iterator()
            return resolveHosts {placeholders.next()}
        }

        fun sameInput(other:Prepared)=encodedProfile==other.encodedProfile&&settingsJson==other.settingsJson&&
            (if(awgExit==null)other.awgExit==null else other.awgExit?.let(awgExit::same)==true)

        fun withAwgExit(exit:AwgExit):Prepared {
            val settings=JSONObject(settingsJson)
            check(!usesFullProfile&&!usesWireGuardExit&&!usesTrojan&&!usesVmess&&!settings.optBoolean("fakeIp")&&
                (exit.port!=443||JSONObject(encodedProfile).optString("flow")!="xtls-rprx-vision"),"XRAY_AWG_EXIT_UNSUPPORTED")
            return Prepared(encodedProfile,settingsJson,mtu,dns,localProxyPort,requiresBootstrap,
                usesWireGuardExit,usesTrojan,usesVmess,exit)
        }

        fun awgSettings(flow:JSONObject,relay:JSONObject):String {
            val exit=requireNotNull(awgExit)
            return JSONObject(settingsJson).put("awgRelay",JSONObject().put("flow",flow).put("relay",relay)
                .put("peerAddress",exit.address).put("peerPort",exit.port)).toString()
        }

        fun awgValidationSettings():String {
            if(awgExit==null)return settingsJson
            val ports=(1024..1026).filter {it!=localProxyPort}
            fun binding(port:Int, user:Char, password:Char)=JSONObject().put("port",port)
                .put("username",user.toString().repeat(32)).put("password",password.toString().repeat(32))
            val relay=binding(ports[1],'c','d')
            relay.put("username",ClientXrayPrimaryIdentity.AWG_RELAY_USER_PREFIX+relay.getString("username"))
            return awgSettings(binding(ports[0],'a','b'),relay)
        }

        /** Accept DNS results only as numeric unicast IPv4. SNI and the original profile stay intact. */
        fun resolveHosts(resolve:(String)->String):Prepared {
            if(!requiresBootstrap)return this
            val profile=JSONObject(encodedProfile)
            if(usesFullProfile){
                XrayFullProfile.resolveAddresses(profile.getJSONObject("fullProfile")){host->
                    val result=resolve(host);check(ipv4.matches(result),"XRAY_BOOTSTRAP_IPV4_REQUIRED");literal(result,"XRAY_BOOTSTRAP_IPV4_REQUIRED")
                }
                return Prepared(profile.toString(),settingsJson,mtu,dns,localProxyPort,false,false,false,false)
            }
            val addresses=mutableMapOf<String,String>()
            val endpoints=peers(profile)
            endpoints.forEach {peer->
                if(peer.has("hostname")){
                    val host=peer.getString("hostname")
                    val result=addresses.getOrPut(host) {resolve(host)}
                    check(ipv4.matches(result),"XRAY_BOOTSTRAP_IPV4_REQUIRED")
                    peer.put("address",literal(result,"XRAY_BOOTSTRAP_IPV4_REQUIRED"))
                    peer.remove("hostname")
                }
            }
            distinctPeers(endpoints)
            checkWireGuardRelay(profile)
            return Prepared(profile.toString(),settingsJson,mtu,dns,localProxyPort,false,usesWireGuardExit,usesTrojan,usesVmess,awgExit)
        }

        /** Compare the module's plan before passing it to the Android VPN builder. */
        fun verifyTunPlan(plan: JSONObject): TunPlan {
            val code = "XRAY_TUN_PLAN_MISMATCH"
            val fields=mutableListOf("schema", "mtu", "addresses", "routes", "dns", "excludedApps")
            if(localProxyPort!=0)fields.add("localProxyPort")
            keys(plan, code,*fields.toTypedArray())
            check(number(plan, "schema", code) == 1 && number(plan, "mtu", code) == mtu, code)
            requireCidrs(strings(plan, "addresses", 2, code), tunAddresses, false, code)
            requireCidrs(strings(plan, "routes", 2, code), captureRoutes, true, code)
            check(strings(plan, "dns", 4, code) == dns && array(plan, "excludedApps", code).length() == 0, code)
            if(localProxyPort!=0)check(number(plan,"localProxyPort",code)==localProxyPort,code)
            return TunPlan(mtu, tunAddresses, captureRoutes, dns,localProxyPort)
        }

        override fun toString() = "PreparedXrayPrimary(redacted)"
    }

    fun prepareFull(wrapper:JSONObject,mtu:Int,dns:List<String>,dohUrl:String?,addressRules:JSONArray,auth:JSONObject?,port:Int):Prepared {
        require(XrayFullProfile.isOutbound(wrapper)&&mtu in 1280..9000)
        val mode=wrapper.optString("routing_mode");require(mode in setOf("server","mcrf"))
        val graph=JSONObject(wrapper.getJSONObject("profile").toString())
        require(graph.toString().toByteArray().size<=XrayFullProfile.MAX_PROFILE_BYTES)
        require(dns.size in 1..4&&dns.all {RouteRules.literal(it)!=null})
        val settings=JSONObject().put("schema",1).put("mode","vpn").put("mtu",mtu).put("dns",JSONArray(dns))
        if(mode=="server")require(dns==listOf(XrayFullProfile.DNS_TARGET)&&dohUrl==null&&addressRules.length()==0)
        if(dohUrl!=null)settings.put("dohUrl",dohUrl)
        if(addressRules.length()>0)settings.put("addressRules",ClientXrayAddressRoutes.validate(addressRules))
        if(auth!=null){
            require(port in 1024..65535);val checked=LocalProxyConfig.validate(auth)
            settings.put("localProxy",JSONObject().put("port",port).apply {
                if(checked.getBoolean("enabled"))put("username",checked.getString("username")).put("password",checked.getString("password"))
            })
        }
        val profile=JSONObject().put("fullProfile",graph).put("routingMode",mode)
        return Prepared(profile.toString(),settings.toString(),mtu,dns,if(auth!=null)port else 0,
            mode=="mcrf"&&XrayFullProfile.needsBootstrap(graph),false,false,false)
    }
    fun prepare(snapshot: JSONObject, requiresOwnerIsolation: Boolean, allowHostnames:Boolean=false): Prepared {
        check(!requiresOwnerIsolation, "XRAY_VPN_OWNER_ISOLATION_UNSUPPORTED")
        val input = "XRAY_SNAPSHOT_UNSUPPORTED"
        keys(snapshot, input, "mode", "inbounds", "outbounds", "route", "dns")
        check(snapshot.opt("mode") == "vpn", input)

        val tunCode = "XRAY_TUN_UNSUPPORTED"
        val inbounds=array(snapshot,"inbounds",tunCode)
        check(inbounds.length() in 1..2,tunCode)
        val tun=inbounds.optJSONObject(0)?:throw Rejected(tunCode)
        keys(tun, tunCode, "type", "stack", "address", "mtu", "auto_route", "strict_route", "route_address", "dns_mode")
        check(tun.opt("type") == "tun" && tun.opt("stack") == "gvisor" &&
            tun.opt("auto_route") == true && tun.opt("strict_route") == true &&
            tun.opt("dns_mode") in setOf("passthrough", "fakeip"), tunCode)
        val mtu = number(tun, "mtu", tunCode)
        check(mtu in 1280..9000, tunCode)
        requireCidrs(strings(tun, "address", 2, tunCode), tunAddresses, false, tunCode)
        requireCidrs(strings(tun, "route_address", 2, tunCode), captureRoutes, true, tunCode)

        val peerCode = "XRAY_PROFILE_UNSUPPORTED"
        val outbounds=array(snapshot,"outbounds",peerCode)
        check(outbounds.length() in 1..2,peerCode)
        val nodes=(0 until outbounds.length()).map {index->
            outbounds.optJSONObject(index)?:throw Rejected(peerCode)
        }
        val tagged=nodes.associateBy {
            (it.opt("tag") as? String)?.takeIf {tag->tag.isNotBlank()&&tag.length<=255}?:throw Rejected(peerCode)
        }
        check(tagged.size==nodes.size,peerCode)
        val routeCode="XRAY_ROUTING_UNSUPPORTED"
        val route=obj(snapshot,"route",routeCode)
        keys(route,routeCode,"final","rules")
        val addressRules=try {ClientXrayAddressRoutes.validate(array(route,"rules",routeCode))}
            catch(_:Exception){throw Rejected(routeCode)}
        val tag=route.opt("final") as? String?:throw Rejected(routeCode)
        val selected=tagged[tag]?:throw Rejected(routeCode)
        val profile=if(nodes.size==1)endpoint(selected,null,peerCode,allowHostnames) else {
            val entry=tagged.entries.single {it.key!=tag}
            val first=endpoint(entry.value,null,peerCode,allowHostnames)
            if(selected.opt("type")=="wireguard"){
                check(!first.has("protocol"),"XRAY_WG_EXIT_UNSUPPORTED")
                first.put("wgExit",wireGuardExit(selected,entry.key))
            }
            else first.put("exit",endpoint(selected,entry.key,peerCode,allowHostnames))
        }
        val endpoints=peers(profile)
        distinctPeers(endpoints)
        checkWireGuardRelay(profile)

        val dnsCode = "XRAY_DNS_UNSUPPORTED"
        val dns = obj(snapshot, "dns", dnsCode)
        val fakeIp = dns.opt("mode") == "fakeip"
        check(!fakeIp||!profile.has("wgExit"),dnsCode)
        if (fakeIp) keys(dns, dnsCode, "mode", "outbound", "servers", "fakeIpv6")
        else if(dns.has("dohUrl"))keys(dns, dnsCode, "mode", "outbound", "servers", "dohUrl")
        else keys(dns, dnsCode, "mode", "outbound", "servers")
        check(dns.opt("mode") == tun.opt("dns_mode") && dns.opt("outbound") == tag, dnsCode)
        val fakeIpv6 = if (fakeIp) dns.opt("fakeIpv6") as? Boolean ?: throw Rejected(dnsCode) else false
        val servers = strings(dns, "servers", 4, dnsCode).map { literal(it, dnsCode) }
        check(servers.isNotEmpty(), dnsCode)

        val settings = JSONObject().put("schema", 1).put("mode", "vpn").put("mtu", mtu).put("dns", JSONArray(servers))
        if(addressRules.length()>0)settings.put("addressRules",addressRules)
        if(dns.has("dohUrl")) {
            val raw=dns.opt("dohUrl") as? String?:throw Rejected(dnsCode)
            val url=try {java.net.URI(raw)}catch(_:java.net.URISyntaxException){throw Rejected(dnsCode)}
            val hostname=url.host
            check(servers.size==1&&':' !in servers.single()&&raw.length<=2048&&raw==url.toASCIIString()&&
                url.scheme=="https"&&hostname!=null&&'.' in hostname&&hostname.last().isLetter()&&
                url.rawAuthority==(hostname+if(url.port==-1)""else":${url.port}")&&
                (url.port==-1||url.port in 1..65535)&&!url.rawPath.isNullOrEmpty()&&
                url.rawQuery==null&&url.rawFragment==null,dnsCode)
            settings.put("dohUrl",raw)
        }
        if (fakeIp) settings.put("fakeIp", true).put("fakeIpv6", fakeIpv6)
        val localPort=if(inbounds.length()==2){
            val code="XRAY_LOCAL_PROXY_UNSUPPORTED"
            val mixed=inbounds.optJSONObject(1)?:throw Rejected(code)
            keys(mixed,code,"type","listen","port","auth")
            val port=number(mixed,"port",code)
            check(mixed.opt("type")=="mixed"&&mixed.opt("listen")=="127.0.0.1"&&port in 1024..65535,code)
            val auth=LocalProxyConfig.validate(obj(mixed,"auth",code))
            val projection=JSONObject().put("port",port)
            if(auth.getBoolean("enabled"))projection.put("username",auth.getString("username")).put("password",auth.getString("password"))
            settings.put("localProxy",projection)
            port
        }else 0
        return Prepared(profile.toString(),settings.toString(),mtu,servers,localPort,
            endpoints.any {it.has("hostname")},profile.has("wgExit"),endpoints.any {it.optString("protocol")=="trojan"},
            endpoints.any {it.optString("protocol")=="vmess"})
    }

    private fun peers(profile:JSONObject)=listOfNotNull(profile,profile.optJSONObject("exit"))

    private fun checkWireGuardRelay(profile:JSONObject) {
        val wg=profile.optJSONObject("wgExit")?:return
        check(wg.getInt("peerPort")!=443||profile.optString("flow")!="xtls-rprx-vision","XRAY_WG_EXIT_UNSUPPORTED")
    }

    fun supportsWireGuardEndpoint(endpoint:JSONObject):Boolean = runCatching {
        require(!endpoint.has("detour"))
        wireGuardExit(JSONObject(endpoint.toString()).put("detour","entry"),"entry")
    }.isSuccess

    fun supportsChainPeer(outbound:JSONObject):Boolean = runCatching {
        val candidate=JSONObject(outbound.toString())
        if(!candidate.has("domain_resolver"))
            candidate.put("domain_resolver",JSONObject().put("server","bootstrap").put("strategy","prefer_ipv4"))
        endpoint(candidate,null,"XRAY_PROFILE_UNSUPPORTED",allowHostnames=true)
    }.isSuccess

    private fun wireGuardExit(node:JSONObject,detour:String):JSONObject {
        val code="XRAY_WG_EXIT_UNSUPPORTED"
        val optional=setOf("mtu","listen_port","system")
        val fields=setOf("type","tag","detour","private_key","address","peers")
        keys(node,code,*(fields+optional.filter(node::has)).toTypedArray())
        check(node.opt("detour")==detour&&(!node.has("system")||node.opt("system")==false)&&
            (!node.has("listen_port")||number(node,"listen_port",code)==0),code)
        val data=JSONObject(node.toString()).apply {remove("detour")}
        val canonical=try {
            WireGuardProfile.fromEndpoint(data).let {profile->
                check(profile.version==WireGuardProfile.Version.WG,code)
                profile.endpoint()
            }
        }catch(_:Exception){throw Rejected(code)}
        val peer=canonical.getJSONArray("peers").getJSONObject(0)
        val address=literal(peer.opt("address"),code)
        return JSONObject().put("secretKey",canonical.getString("private_key"))
            .put("addresses",canonical.getJSONArray("address"))
            .put("peerAddress",address).put("peerPort",peer.getInt("port"))
            .put("publicKey",peer.getString("public_key")).put("allowedIPs",peer.getJSONArray("allowed_ips"))
            .apply {
                if(peer.has("pre_shared_key"))put("preSharedKey",peer.getString("pre_shared_key"))
                if(peer.has("persistent_keepalive_interval"))put("keepAlive",peer.getInt("persistent_keepalive_interval"))
                if(peer.has("reserved"))put("reserved",peer.getJSONArray("reserved"))
                if(canonical.has("mtu"))put("mtu",canonical.getInt("mtu"))
            }
    }

    private fun distinctPeers(peers:List<JSONObject>) {
        if(peers.size!=2||peers[0].getInt("port")!=peers[1].getInt("port"))return
        val first=peers[0]
        val second=peers[1]
        val duplicate=if(first.has("hostname")||second.has("hostname"))
            first.has("hostname")&&second.has("hostname")&&first.getString("hostname")==second.getString("hostname")
        else InetAddress.getByName(first.getString("address"))==InetAddress.getByName(second.getString("address"))
        check(!duplicate,"XRAY_PROFILE_UNSUPPORTED")
    }

    private fun endpoint(outbound:JSONObject,detour:String?,peerCode:String,allowHostnames:Boolean):JSONObject {
        val protocol=outbound.optString("type")
        val trojan=protocol=="trojan"
        val vmess=protocol=="vmess"
        val vless=protocol=="vless"
        val profileFields = arrayOf("type", "tag", "server", "server_port", if(trojan)"password"else"uuid", "tls")
        val optional=when(protocol){
            "vless"->setOf("flow","transport")
            "vmess"->setOf("security","alter_id")
            else->emptySet()
        }
        val fields=profileFields.toMutableSet().apply {addAll(optional.filter(outbound::has))}
        if (detour!=null)fields.add("detour")
        if (outbound.has("domain_resolver")) {
            fields.add("domain_resolver")
            val resolver = obj(outbound, "domain_resolver", peerCode)
            keys(resolver, peerCode, "server", "strategy")
            check(resolver.opt("server") == "bootstrap" && resolver.opt("strategy") == "prefer_ipv4", peerCode)
        }
        keys(outbound,peerCode,*fields.toTypedArray())
        check(outbound.opt("detour")==detour,peerCode)
        check(trojan||vmess||vless,peerCode)
        val original=outbound.opt("server") as? String?:throw Rejected(peerCode)
        val hostname=allowHostnames&&outbound.has("domain_resolver")&&isDomainName(original)
        val address=if(hostname)original.lowercase(Locale.ROOT)else literal(original,peerCode)
        val port = number(outbound, "server_port", peerCode)
        check(port in 1..65535,peerCode)
        val tls = obj(outbound, "tls", peerCode)
        val tlsFields=mutableListOf("enabled","server_name")
        if(!vmess||tls.has("insecure"))tlsFields.add("insecure")
        tlsFields.addAll((if(vless)listOf("alpn","reality","utls")else listOf("alpn","utls")).filter(tls::has))
        keys(tls, peerCode,*tlsFields.toTypedArray())
        val serverName = tls.opt("server_name") as? String ?: throw Rejected(peerCode)
        val verifiesCertificate=tls.opt("insecure")==false||vmess&&!tls.has("insecure")
        check(tls.opt("enabled")==true&&verifiesCertificate&&isDomainName(serverName),peerCode)

        val projected=JSONObject().put(if(hostname)"hostname"else"address",address).put("port",port).put("serverName",serverName)
        if(trojan){
            val password=outbound.opt("password") as? String?:throw Rejected(peerCode)
            check(password.isNotEmpty()&&password.toByteArray(Charsets.UTF_8).size<=1024&&password.none(Char::isISOControl),peerCode)
            projected.put("protocol","trojan").put("password",password)
        }else{
            val id=outbound.opt("uuid") as? String?:throw Rejected(peerCode)
            check(uuid.matches(id),peerCode)
            projected.put("id",id)
            if(vmess){
                val cipher=if(outbound.has("security"))outbound.opt("security") else "auto"
                check(cipher in vmessCiphers&&(!outbound.has("alter_id")||number(outbound,"alter_id",peerCode)==0),peerCode)
                projected.put("protocol","vmess").put("cipher",cipher)
            }
        }
        if(tls.has("alpn")) {
            val alpn=strings(tls,"alpn",2,peerCode)
            check(alpn.isNotEmpty()&&alpn.distinct()==alpn&&alpn.all {it in setOf("h2","http/1.1")},peerCode)
            projected.put("alpn",JSONArray(alpn))
        }
        val fingerprint=if(tls.has("utls")){
            val utls=obj(tls,"utls",peerCode)
            keys(utls,peerCode,"enabled","fingerprint")
            (utls.opt("fingerprint") as? String)?.lowercase(Locale.ROOT)
                ?.takeIf {fingerprintToken.matches(it)&&utls.opt("enabled")==true}
                ?:throw Rejected("XRAY_FINGERPRINT_UNSUPPORTED")
        }else null
        if(fingerprint!=null)projected.put("fingerprint",fingerprint)
        if(tls.has("reality")){
            val reality=obj(tls,"reality",peerCode)
            keys(reality,peerCode,"enabled","public_key","short_id")
            val publicKey=reality.opt("public_key") as? String?:throw Rejected(peerCode)
            val shortId=reality.opt("short_id") as? String?:throw Rejected(peerCode)
            check(reality.opt("enabled")==true&&fingerprint!=null&&!tls.has("alpn")&&
                publicKey.matches(Regex("[A-Za-z0-9_-]{43}"))&&shortId.matches(Regex("(?:[A-Fa-f0-9]{2}){0,8}")),peerCode)
            projected.put("reality",JSONObject().put("publicKey",publicKey).put("shortId",shortId))
        }
        if(outbound.has("flow")){
            val flow=outbound.opt("flow")
            check(flow in vision&&!outbound.has("transport"),peerCode)
            projected.put("flow",flow)
        }
        if(outbound.has("transport")){
            val transport=obj(outbound,"transport",peerCode)
            val type=transport.opt("type")
            check(type in setOf("ws","grpc","xhttp")&&(!tls.has("reality")||type=="xhttp"),peerCode)
            val alpn=projected.optJSONArray("alpn")
            val expectedAlpn=if(type=="ws")"http/1.1"else"h2"
            check(alpn==null||alpn.length()==1&&(alpn.opt(0)==expectedAlpn||type=="xhttp"&&alpn.opt(0)=="http/1.1"),peerCode)
            val converted=JSONObject().put("type",type)
            if(type=="ws"||type=="xhttp"){
                val optionalFields=if(type=="ws")listOf("headers")else listOf("host","mode","extra")
                val transportFields=listOf("type","path")+optionalFields.filter(transport::has)
                keys(transport,peerCode,*transportFields.toTypedArray())
                val path=transport.opt("path") as? String?:throw Rejected(peerCode)
                val parsed=try {URI(path)}catch(_:Exception){throw Rejected(peerCode)}
                check(path.length in 1..512 && path.startsWith("/") && !path.startsWith("//") &&
                    parsed.rawQuery==null && parsed.rawFragment==null && path.all {it.code in 0x21..0x7e},peerCode)
                converted.put("path",path)
                if(transport.has("headers")){
                    val headers=obj(transport,"headers",peerCode)
                    keys(headers,peerCode,"Host")
                    converted.put("host",httpHost(headers.opt("Host"),peerCode))
                }
                if(type=="xhttp"){
                    if(transport.has("host"))converted.put("host",httpHost(transport.opt("host"),peerCode))
                    if(transport.has("extra")){
                        val extra=obj(transport,"extra",peerCode)
                        if(extra.length()>0){
                            keys(extra,peerCode,"xPaddingBytes")
                            val padding=when(val value=extra.opt("xPaddingBytes")){
                                is Int->value.toString()
                                is String->value
                                else->throw Rejected(peerCode)
                            }
                            check(padding.matches(Regex("[1-9][0-9]{0,3}(-[1-9][0-9]{0,3})?")),peerCode)
                            val bounds=padding.split('-').map(String::toInt)
                            check(bounds.first()<=bounds.last()&&bounds.last()<=4096,peerCode)
                            converted.put("xPaddingBytes",padding)
                        }
                    }
                    if(transport.has("mode")){
                        val mode=transport.opt("mode")
                        check(mode in setOf("auto","packet-up","stream-up","stream-one"),peerCode)
                        converted.put("mode",mode)
                    }
                }
            }else{
                keys(transport,peerCode,"type","service_name")
                val service=transport.opt("service_name") as? String?:throw Rejected(peerCode)
                check(service.matches(Regex("[A-Za-z0-9_.-]{1,128}")),peerCode)
                converted.put("serviceName",service)
            }
            projected.put("transport",converted)
        }
        return projected
    }

    private fun isDomainName(value:String)=value.length<=253&&'.' in value&&!ipv4.matches(value)&&
        value.split('.').all(dnsLabel::matches)

    private fun httpHost(value:Any?,code:String):String {
        val host=value as? String?:throw Rejected(code)
        val authority=try {URI("http://$host")}catch(_:Exception){throw Rejected(code)}
        check(host.length in 1..253&&authority.host!=null&&authority.rawUserInfo==null&&
            authority.rawPath.isEmpty()&&authority.rawQuery==null&&authority.rawFragment==null&&
            !host.endsWith(':')&&(authority.port==-1||authority.port in 1..65535),code)
        return host
    }

    private fun obj(row: JSONObject, key: String, code: String) = row.optJSONObject(key) ?: throw Rejected(code)
    private fun array(row: JSONObject, key: String, code: String) = row.optJSONArray(key) ?: throw Rejected(code)

    private fun keys(row: JSONObject, code: String, vararg fields: String) =
        check(row.keys().asSequence().toSet() == fields.toSet(), code)

    private fun number(row: JSONObject, key: String, code: String): Int = when (val value = row.opt(key)) {
        is Int -> value
        is Long -> value.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt() ?: throw Rejected(code)
        else -> throw Rejected(code)
    }

    private fun strings(row: JSONObject, key: String, limit: Int, code: String): List<String> {
        val list = array(row, key, code)
        check(list.length() <= limit, code)
        return List(list.length()) { list.opt(it) as? String ?: throw Rejected(code) }
    }

    private fun requireCidrs(input: List<String>, expected: List<String>, network: Boolean, code: String) {
        val values = try {
            input.map { ClientTunCidr.parse(it, network) }
        } catch (_: Exception) {
            throw Rejected(code)
        }
        check(values == expected.map { ClientTunCidr.parse(it, network) }, code)
    }

    private fun literal(raw: Any?, code: String): String {
        val text = raw as? String ?: throw Rejected(code)
        val v4 = ipv4.matches(text)
        check(v4 || ':' in text && ipv6.matches(text), code)
        val address = try {
            InetAddress.getByName(text)
        } catch (_: Exception) {
            throw Rejected(code)
        }
        check(address.address.size == if (v4) 4 else 16, code)
        check(!address.isAnyLocalAddress && !address.isLoopbackAddress && !address.isLinkLocalAddress &&
            !address.isMulticastAddress && text != "255.255.255.255", code)
        return text
    }

    private fun check(condition: Boolean, code: String) {
        if (!condition) throw Rejected(code)
    }
}
