package org.mcrf.client

import org.json.JSONObject

/** Link-format v=2 is NOT a protocol generation. Existing catalogue bindings
 * are trusted only by exact original ID; never guess from names, ports or ping. */
internal object CsqttImportResolution {
    class Required:IllegalArgumentException(CsqttGenerations.CHOICE_TITLE+". "+CsqttGenerations.CHOICE_HELP)
    fun ambiguous(entry:ServerImport.Server)=entry.carrier?.let {it.optString("type")=="csqtt"&&!it.has("csqtt_generation")&&!CsqttGenerations.automatic(it)}==true
    fun initialChoice(entry:ServerImport.Server):String? = entry.carrier?.takeIf {it.optString("type")=="csqtt"}
        ?.let {if(ambiguous(entry))null else CsqttGenerations.choice(it)}
    fun choices(entry:ServerImport.Server):Map<String,String> {
        val profile=entry.carrier?.takeIf {it.optString("type")=="csqtt"}?:return emptyMap()
        if(ambiguous(entry))return CsqttGenerations.generationChoices
        val initial=CsqttGenerations.choice(profile)
        val family=CsqttGenerations.family(profile).id
        return CsqttGenerations.generationChoices.filterKeys {
            it==initial||it==family||it==CsqttGenerations.AUTO&&!CsqttGooby.active(profile)
        }.mapValues {(version,label)->if(version=="2.5"&&version==initial)CsqttGenerations.label(profile)else label}
    }
    fun unresolved(entries:List<ServerImport.Server>,existing:Map<String,ServerImport.Server>,choices:Map<String,String>)=
        entries.filter {ambiguous(it)&&it.id !in existing&&choices[it.id].isNullOrEmpty()}
    fun resolve(entry:ServerImport.Server,choice:String):ServerImport.Server {
        if(choice.isEmpty()){
            if(ambiguous(entry))throw Required()
            return entry
        }
        val version=if(choice=="2.1.9")"legacy" else choice
        require(version in choices(entry)){"Поколение CSQTT несовместимо с исходной ссылкой."}
        if(version==initialChoice(entry))return entry
        return ConnectionEdits.apply(entry,JSONObject().put("csqttVersion",version))
    }
}
