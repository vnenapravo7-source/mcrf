package org.mcrf.client

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** A line editor for flat text conditions, retaining the exact native shape and bindings. */
internal class NativeRouteConditionDraft private constructor(
    private val original:JSONObject,
    private val field:String,
    private val scalar:Boolean,
    private val references:Map<String,String>?,
    val title:String,
    val pages:List<String>,
    val startPage:Int
) {
    val isGeodata get()=references!=null

    fun match(edits:List<String>):JSONObject {
        if(edits==pages)return original
        require(edits.sumOf {it.length.toLong()}<=524288){"Список условий слишком велик."}
        val lines=edits.asSequence().flatMap {it.lineSequence()}.filter(String::isNotEmpty).toList()
        require(lines.isNotEmpty()){"Добавьте хотя бы одно условие."}
        val values=if(references==null)lines else lines.map {line->
            requireNotNull(references[line.trim().lowercase(Locale.ROOT)]){
                "Укажите геокатегорию из этой группы. Для совпадающих названий сохраните уточнение в скобках."
            }
        }
        return JSONObject(original.toString()).put(field,if(scalar&&values.size==1)values.single()else JSONArray(values))
            .also {RemoteRoutingImports.validateMatch(it)}
    }

    companion object {
        private const val PAGE_SIZE=8192
        private val flatFields=mapOf(
            "domain" to "Точные домены", "domain_suffix" to "Домены и поддомены",
            "domain_keyword" to "Ключевые слова доменов", "domain_regex" to "Регулярные выражения доменов",
            "ip_cidr" to "IP-адреса и подсети", "source_ip_cidr" to "Исходные IP-адреса и подсети",
            "package_name" to "Пакеты приложений", "package_name_regex" to "Регулярные выражения пакетов"
        )

        fun prepare(match:JSONObject,geo:JSONObject,selectedReference:String?=null):NativeRouteConditionDraft? {
            if(match.optString("type")=="logical")return null
            val field=match.keys().asSequence().filter {it!="type"&&it!="invert"}.singleOrNull()?:return null
            val raw=match.get(field)
            val values=if(raw is JSONArray)(0 until raw.length()).map(raw::get)else listOf(raw)
            val strings=values.map {it as? String?:return null}
            if(strings.any {it.isBlank()||it.any {char->char=='\r'||char=='\n'}})return null
            var references:Map<String,String>?=null
            val title:String
            val displayed:List<String>
            if(field=="rule_set") {
                val selectors=geo.getJSONArray("selectors")
                val all=(0 until selectors.length()).associate {index->"mcrf-geo-$index" to geoCategory(selectors.getJSONObject(index))}
                val kinds=strings.map {all[it]?.substringBefore(':')?:return null}.toSet()
                val allowed=all.filterValues {it.substringBefore(':') in kinds}
                val duplicates=allowed.values.groupingBy {it.lowercase(Locale.ROOT)}.eachCount()
                val labels=allowed.mapValues {(tag,category)->
                    if(duplicates.getValue(category.lowercase(Locale.ROOT))==1)category else "$category [$tag]"
                }
                displayed=strings.map(labels::getValue)
                references=labels.entries.associate {(tag,label)->label.lowercase(Locale.ROOT) to tag}
                title=when(kinds.singleOrNull()){
                    "geosite"->"Геокатегории доменов"
                    "geoip"->"Геокатегории IP"
                    else->"Геокатегории"
                }
            }else {
                title=flatFields[field]?:return null
                displayed=strings
            }
            if(displayed.any {it.length>PAGE_SIZE})return null
            val pages=ArrayList<String>()
            val page=StringBuilder()
            var startPage=0
            displayed.forEachIndexed {index,line->
                if(page.length+line.length+1>PAGE_SIZE&&page.isNotEmpty()) {
                    pages.add(page.toString())
                    page.clear()
                }
                if(selectedReference!=null&&selectedReference==strings[index])startPage=pages.size
                if(page.isNotEmpty())page.append('\n')
                page.append(line)
            }
            if(page.isEmpty())return null
            pages.add(page.toString())
            return NativeRouteConditionDraft(match,field,raw !is JSONArray,references,title,pages,startPage)
        }

        fun geoCategory(selector:JSONObject)="${selector.getString("kind")}:${selector.getString("code")}"
    }
}
