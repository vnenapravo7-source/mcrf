package org.mcrf.client

import org.json.JSONObject

/** Local consent only; provider metadata cannot approve a large profile. */
internal object LargeProfileImport {
    const val SOFT_BYTES=60*1024
    const val KEY="largeProfileChoices"
    class Required:IllegalArgumentException("Выберите, добавить или пропустить крупный профиль.")
    class Empty:IllegalArgumentException("Все подключения пропущены.")
    fun bytes(entry:ServerImport.Server)=entry.original.toByteArray(Charsets.UTF_8).size
    fun large(entry:ServerImport.Server)=bytes(entry)>SOFT_BYTES
    fun candidates(plan:ImportPlan)=plan.subscriptions.values.flatMap {it.servers}.filter(::large).distinctBy {it.id}
    fun read(value:JSONObject?):Map<String,Boolean> {
        if(value==null)return emptyMap()
        require(value.length()<=2000)
        return value.keys().asSequence().associateWith {id->
            require(id.matches(Regex("[0-9a-f]{64}"))&&value.get(id) is Boolean)
            value.getBoolean(id)
        }
    }
    fun retained(entries:List<ServerImport.Server>,choices:Map<String,Boolean>,existing:Set<String>)=
        entries.filter {!large(it)||choices[it.id]==true||it.id in existing&&choices[it.id]!=false}
}
