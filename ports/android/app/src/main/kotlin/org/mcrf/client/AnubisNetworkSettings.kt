package org.mcrf.client

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

internal data class AnubisNetworkSettings(
    val mode:AnubisNetworkPolicy.Mode=AnubisNetworkPolicy.Mode.ALWAYS,val ssids:Set<String> = emptySet()
) {
    fun json()=JSONObject().put("mode",mode.id).put("ssids",JSONArray(ssids.sorted()))
    companion object {
        const val KEY="anubisNetworkScope"
        fun fromJson(value:JSONObject):AnubisNetworkSettings {
            require(value.keys().asSequence().all {it in setOf("mode","ssids")}){"Неизвестная настройка сети Anubis."}
            val id=value.optString("mode",AnubisNetworkPolicy.Mode.ALWAYS.id)
            val mode=requireNotNull(AnubisNetworkPolicy.Mode.entries.firstOrNull {it.id==id}){"Неизвестный режим сети Anubis."}
            val names=value.optJSONArray("ssids")?:JSONArray()
            require(!value.has("ssids")||value.get("ssids") is JSONArray)
            require(names.length()<=32){"Можно выбрать до 32 сетей Wi-Fi."}
            val selected=(0 until names.length()).map {index->require(names.get(index) is String);names.getString(index)}
            require(selected.all {it.isNotBlank()&&it.toByteArray(Charsets.UTF_8).size<=32&&it.none(Char::isISOControl)&&it!="<unknown ssid>"}&&selected.distinct().size==selected.size){"Укажите разные точные имена Wi-Fi длиной до 32 байт."}
            return AnubisNetworkSettings(mode,selected.toSet())
        }
    }
}

/** SSIDs remain in the encrypted preference generation, independently of BS Wi-Fi options. */
internal object AnubisNetworkStore {
    private var cachedRevision:String?=null
    private var cached:AnubisNetworkSettings?=null
    @Synchronized fun load(context:Context):AnubisNetworkSettings = synchronized(ProfileStore.storageLock){
        val store=ProfileStore(context,"preferences.enc")
        val revision=context.packageName+":"+store.revision()
        cached?.takeIf {cachedRevision==revision}?.let {return@synchronized it}
        val raw=store.read();val root=if(raw.isBlank())JSONObject()else JSONObject(raw)
        val value=if(root.has(AnubisNetworkSettings.KEY))AnubisNetworkSettings.fromJson(root.getJSONObject(AnubisNetworkSettings.KEY))else AnubisNetworkSettings()
        cached=value;cachedRevision=revision;value
    }
    @Synchronized fun save(context:Context,value:AnubisNetworkSettings)=synchronized(ProfileStore.storageLock){
        AnubisNetworkSettings.fromJson(value.json())
        val store=ProfileStore(context,"preferences.enc");val raw=store.read();val root=if(raw.isBlank())JSONObject()else JSONObject(raw)
        root.put(AnubisNetworkSettings.KEY,value.json());store.write(root.toString())
        cached=value;cachedRevision=context.packageName+":"+store.revision()
    }
}
