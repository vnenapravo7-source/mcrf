package org.mcrf.client

import org.json.JSONObject

/** Stage and validate the entire selection before making any catalogue edits. */
internal object VkUpgradeChoice {
    fun profile(entry:ServerImport.Server):JSONObject? = entry.carrier?.takeIf {
        VkCallTurnWire.capability(it.optString("type"))!=null && !VkTeamsProfile.uses(it) &&
            it.opt(VkRelayRuntime.EXPLICIT_GUEST)!=true && it.optString("vk_hash_mode")!="auto_js" &&
            it.optString("vk_anon_path")!="auto_js" && SwgProfile.callFields(it).isNotEmpty()
    }
    fun capture(entries:List<ServerImport.Server>)=entries.associate {it.id to ConnectionEdits.snapshot(it).toString()}
    fun checked(entries:List<ServerImport.Server>,expected:Map<String,String>):List<ServerImport.Server> {
        require(expected.isNotEmpty()) {"Выберите подключения."}
        return expected.map {(id,snapshot)->
            val entry=entries.singleOrNull {it.id==id}
            require(entry!=null&&profile(entry)!=null&&ConnectionEdits.snapshot(entry).toString()==snapshot) {
                "Подключения изменились. Откройте выбор заново."
            }
            entry
        }
    }
    fun applyTeams(catalogue:ConnectionCatalogue,expected:Map<String,String>):Int {
        val staged=checked(catalogue.entries(),expected).map {entry->
            val options=ConnectionEdits.snapshot(entry)
            options.getJSONObject("carrier").put(VkTeamsProfile.KEY,"teams")
            ConnectionEdits.apply(entry,options)
            entry.id to options
        }
        staged.forEach {(id,options)->catalogue.edit(id,options)}
        return staged.size
    }
}
