package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject

/** Host-only credential source. Native clients still use the nonce-bound TURN bridge. */
internal object VkTeamsProfile {
    const val KEY = "turn_source"
    fun uses(profile: JSONObject): Boolean {
        require(!profile.has(KEY) || profile.get(KEY) in setOf("vk", "teams")) { "Неизвестный источник TURN." }
        return profile.optString(KEY) == "teams"
    }
    fun copy(source: JSONObject, target: JSONObject) {
        if (uses(source)) target.put(KEY, "teams")
    }
    /** These local correlation IDs are never opened as VK call links. */
    fun runtime(source: JSONObject): JSONObject {
        if (!uses(source)) return JSONObject(source.toString())
        require(source.optString("type") in SwgProfile.TYPES)
        return JSONObject(source.toString()).apply {
            val modern=Csqtt25Profile.isProfile(source)
            val perCall=if(modern)10 else 27
            val workers=source.optInt("workers",if(modern)20 else if(source.optString("type")=="qwdtt")9 else 18)
            val slots=((workers+perCall-1)/perCall).coerceIn(1,if(modern)10 else 6)
            put("hashes", JSONArray((0 until slots).map { "mcrfTeamsLocalSlot000$it" }))
            if(Csqtt25Profile.isProfile(source)) {
                put("vk_hash_mode", "manual").put("vk_auth_mode", "vkcalls")
                remove("hash_source");remove("vk_anon_path")
            } else {
                put("hash_source", "manual").put("vk_hash_mode", "manual").put("vk_anon_path", "vkcalls")
            }
            remove("vk_token"); remove("vk_runtime_token"); remove(VkRelayRuntime.EXPLICIT_GUEST)
        }
    }
}
