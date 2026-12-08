package org.mcrf.client

/** Short user-facing limits, separate from native capability validation and test claims. */
object PrimaryCorePresentation {
    enum class Support(val label:String) {
        BUILT_IN("Есть"), ADD_ON("Нет*"), ABSENT("Нет")
    }

    data class Transport(val label:String,val support:List<Support>)

    val comparisonColumns=listOf("sing-box","Steer","Xray")
    val transportComparison:List<Transport> = run {
        val BUILT_IN = Support.BUILT_IN
        val ADD_ON = Support.ADD_ON
        val ABSENT = Support.ABSENT
        listOf(
            Transport("VLESS TCP/TLS",listOf(BUILT_IN,BUILT_IN,BUILT_IN)),
            Transport("VLESS REALITY",listOf(BUILT_IN,BUILT_IN,BUILT_IN)),
            Transport("VLESS WebSocket",listOf(BUILT_IN,BUILT_IN,BUILT_IN)),
            Transport("VLESS gRPC",listOf(BUILT_IN,BUILT_IN,BUILT_IN)),
            Transport("VLESS XHTTP",listOf(BUILT_IN,BUILT_IN,BUILT_IN)),
            Transport("VLESS HTTPUpgrade",listOf(BUILT_IN,BUILT_IN,ABSENT)),
            Transport("Trojan TCP/TLS",listOf(BUILT_IN,BUILT_IN,BUILT_IN)),
            Transport("VMess AEAD TCP/TLS",listOf(BUILT_IN,BUILT_IN,BUILT_IN)),
            Transport("Trojan WebSocket / gRPC",listOf(BUILT_IN,BUILT_IN,ABSENT)),
            Transport("Trojan HTTPUpgrade / XHTTP",listOf(BUILT_IN,BUILT_IN,ABSENT)),
            Transport("VMess WebSocket / gRPC",listOf(BUILT_IN,BUILT_IN,ABSENT)),
            Transport("VMess HTTPUpgrade / XHTTP",listOf(BUILT_IN,BUILT_IN,ABSENT)),
            Transport("Shadowsocks",listOf(BUILT_IN,BUILT_IN,ABSENT)),
            Transport("SOCKS",listOf(BUILT_IN,BUILT_IN,ABSENT)),
            Transport("HTTP",listOf(BUILT_IN,BUILT_IN,ABSENT)),
            Transport("Hysteria2",listOf(BUILT_IN,BUILT_IN,ABSENT)),
            Transport("TUIC",listOf(BUILT_IN,ADD_ON,ABSENT)),
            Transport("AnyTLS",listOf(BUILT_IN,ADD_ON,ABSENT)),
            Transport("NaiveProxy",listOf(BUILT_IN,ADD_ON,ABSENT)),
            Transport("SSH",listOf(BUILT_IN,ADD_ON,ABSENT)),
            Transport("WireGuard",listOf(BUILT_IN,ADD_ON,ABSENT)),
            Transport("AmneziaWG",listOf(BUILT_IN,ADD_ON,ABSENT)),
        )
    }

    fun cardSummary(kind:String):Pair<String,String>?=when(kind) {
        "sing-box"->"Больше профилей" to "Тяжёлый APK"
        "steer"->"Компактный" to "Меньше профилей"
        ClientXrayPrimaryIdentity.KIND->"REALITY и XHTTP" to "Только VPN"
        else->null
    }

    fun details(kind:String):String=when(kind) {
        "sing-box"->"Плюсы · Больше всего совместимых профилей, VPN/прокси.\nМинусы · Занимает больше места."
        "steer"->"Плюсы · Компактный самостоятельный движок.\nМинусы · Часть профилей требует доп. движка."
        ClientXrayPrimaryIdentity.KIND->"Плюсы · Нативный Xray, поддержка VLESS REALITY и XHTTP.\nМинусы · Только VPN, меньше совместимых профилей."
        "xray-rust","chimera","shoes"->"Отдельный основной движок. Для установки нужен совместимый пакет MCRF."
        else->throw IllegalArgumentException("Неизвестный основной движок.")
    }

    fun confirmation(kind:String):String=when(kind){
        "steer","sing-box",ClientXrayPrimaryIdentity.KIND,"xray-rust","chimera","shoes"->"Проверим совместимость сохранённых подключений и настроек перед переключением."
        else->throw IllegalArgumentException("Неизвестный основной движок.")
    }
    /** One companion supplies both protocols; it is offered only when not installed. */
    fun offerWgAddon(kind:String,addonInstalled:Boolean)=kind=="steer"&&!addonInstalled
}
