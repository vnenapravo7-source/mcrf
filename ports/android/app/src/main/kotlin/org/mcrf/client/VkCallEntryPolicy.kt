package org.mcrf.client

import org.json.JSONObject

/** Global runtime overlay; saved links and each server's own choice stay untouched. */
internal object VkCallEntryPolicy {
    const val KEY="callEntryMode"
    const val TEAMS="teams"
    const val ACCOUNT="account"
    const val SERVER="server"
    val choices=linkedMapOf(TEAMS to "Vk Teams",ACCOUNT to "Аккаунт",SERVER to "Правила сервера*")
    const val HELP="*Правила сервера — у каждого сервера (подключения) настраивается в редактировании свой выбор."
    fun read(settings:JSONObject):String {
        if(!settings.has(KEY))return SERVER
        require(settings.get(KEY) is String&&settings.getString(KEY) in choices){"Неизвестный способ входа в VK звонки."}
        return settings.getString(KEY)
    }
    fun effective(source:JSONObject,mode:String):JSONObject {
        require(mode in choices)
        val out=JSONObject(source.toString())
        if(out.optString("type") !in SwgProfile.TYPES||mode==SERVER)return out
        out.remove(VkRelayRuntime.EXPLICIT_GUEST)
        if(mode==TEAMS) {
            out.put(VkTeamsProfile.KEY,"teams").put("hash_source","manual")
                .put("vk_hash_mode","manual").put("vk_anon_path","vkcalls").put("vk_auth_mode","vkcalls")
            out.remove("vk_token");out.remove("vk_runtime_token")
        }else {
            out.remove(VkTeamsProfile.KEY)
            require(SwgProfile.callFields(out).isNotEmpty()||
                out.optString("type")=="qwdtt"&&out.optString("hash_source")=="auto"||
                out.optString("type")=="csqtt"&&(out.optString("vk_anon_path")=="auto_js"||out.optString("vk_hash_mode")=="auto_js")) {
                "Для входа через аккаунт добавьте VK-звонки в настройках подключения."
            }
        }
        return out
    }
}
