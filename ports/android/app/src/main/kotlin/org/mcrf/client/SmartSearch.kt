package org.mcrf.client

import java.util.Locale

/** Bounded local matching. Never reads user configuration, URLs or logs. */
internal object SmartSearch {
    private val letters=Regex("[^\\p{L}\\p{N}]+")
    private const val latin="qwertyuiop[]asdfghjkl;'zxcvbnm,."
    private const val russian="йцукенгшщзхъфывапролджэячсмитьбю"
    private val aliases=mapOf("днс" to "dns","впн" to "vpn","айпиви6" to "ipv6","ипв6" to "ipv6",
        "ипв4" to "ipv4","анубис" to "anubis","анобис" to "anubis","амолед" to "amoled",
        "вайфай" to "wifi","wi fi" to "wifi","фейк айпи" to "fakeip","юзерагент" to "useragent",
        "ай пи ви шесть" to "ipv6","айпи ви шесть" to "ipv6","айпиви шесть" to "ipv6","айпи ви 6" to "ipv6",
        "ай пи ви четыре" to "ipv4","айпи ви четыре" to "ipv4","ди эн эс" to "dns","диэнэс" to "dns",
        "ви пи эн" to "vpn","випиэн" to "vpn")
    private val stop=setOf("у","я","меня","мне","как","почему","что","это","этот","эта","с","со","на","в","и","или","для","при","после","пожалуйста","нужно","можно","хочу","не","нет",
        "помогите","помоги","подскажите","подскажи","привет","вообще","совсем","просто","теперь","сегодня","раньше","вдруг","уже","еще","тут","там","бы","ли","то","же","нифига","никак")
    private val aliasPatterns=aliases.map {(from,to)->Regex("(?<![\\p{L}\\p{N}])${Regex.escape(from)}(?![\\p{L}\\p{N}])") to to}
    fun normalize(raw:String):String {
        var text=letters.replace(raw.take(512).lowercase(Locale.ROOT).replace('ё','е')," ").trim()
        aliasPatterns.forEach {(pattern,to)->text=text.replace(pattern,to)}
        return text.split(' ').joinToString(" "){word->
            if(word.length in 3..12&&word !in aliases.values){
                val close=aliases.entries.filter {kotlin.math.abs(it.key.length-word.length)<=1&&distance(word,it.key,1)<=1}
                if(close.map {it.value}.distinct().size==1)close.first().value else word
            }else word
        }
    }
    private fun layout(text:String,from:String,to:String)=text.map {c->from.indexOf(c).let {if(it>=0)to[it]else c}}.joinToString("")
    private fun layoutVariants(raw:String):List<String> {
        val base=raw.take(512).lowercase(Locale.ROOT)
        return listOf(base,layout(base,latin,russian),layout(base,russian,latin))
    }
    fun variants(raw:String):List<String> = layoutVariants(raw).map(::normalize).distinct()
    fun literalCompact(raw:String):String = letters.replace(raw.take(512).lowercase(Locale.ROOT).replace('ё','е'), "")
    fun literalCompacts(raw:String):Set<String> = layoutVariants(raw).mapTo(hashSetOf(), ::literalCompact)
    private fun distance(a:String,b:String,limit:Int):Int {
        if(kotlin.math.abs(a.length-b.length)>limit)return limit+1
        var prev=IntArray(b.length+1){it};var older=prev
        for(i in 1..a.length){
            val row=IntArray(b.length+1){limit+1};row[0]=i
            for(j in maxOf(1,i-limit)..minOf(b.length,i+limit)){
                row[j]=minOf(prev[j]+1,row[j-1]+1,prev[j-1]+if(a[i-1]==b[j-1])0 else 1)
                if(i>1&&j>1&&a[i-1]==b[j-2]&&a[i-2]==b[j-1])row[j]=minOf(row[j],older[j-2]+1)
            }
            older=prev;prev=row
        }
        return prev[b.length]
    }
    private fun wordScore(query:String,word:String):Double {
        if(query==word)return 1.0
        if(query.length>=3&&word.startsWith(query))return .92
        if(minOf(query.length,word.length)>=5&&kotlin.math.abs(query.length-word.length)<=3&&query.take(5)==word.take(5))return .82
        val limit=if(query.length>=7)2 else if(query.length>=4)1 else 0
        return if(limit>0&&distance(query,word,limit)<=limit).72 else 0.0
    }
    fun knownWord(queries:List<String>,vocabulary:Set<String>)=queries.any {q->q in vocabulary||vocabulary.any {wordScore(q,it)>=.68}}
    private fun splitJoined(token:String,words:Set<String>):List<String> {
        if(token.length<7||token.length>96||token in words)return listOf(token)
        val paths=arrayOfNulls<List<String>>(token.length+1);paths[0]=emptyList()
        for(end in 1..token.length)for(start in 0 until end){
            val prior=paths[start]?:continue
            val piece=token.substring(start,end)
            if(piece.length>=2&&piece in words){
                val next=prior+piece
                if(paths[end]==null||next.size<paths[end]!!.size)paths[end]=next
            }
        }
        return paths.last()?:listOf(token)
    }
    private fun fuzzyJoined(token:String,words:List<String>):Double {
        if(token.length !in 7..64)return 0.0
        val limit=if(token.length>=10)2 else 1
        words.indices.forEach {start->
            var joined=""
            for(end in start until minOf(words.size,start+7)){
                joined+=words[end]
                if(joined.length>token.length+limit)break
                if(end>start&&joined.length>=token.length-limit&&distance(token,joined,limit)<=limit)return .8
            }
        }
        return 0.0
    }
    data class Document(val words:List<String>,val compact:String,val dictionary:Set<String>)
    fun prepare(document:String):Document {
        val normalized=normalize(document)
        val words=normalized.split(' ').filter(String::isNotBlank)
        return Document(words,normalized.replace(" ",""),words.toSet()+stop)
    }
    fun score(query:String,document:String)=score(variants(query),prepare(document))
    fun score(queries:List<String>,document:Document,forms:MutableMap<String,List<String>> = hashMapOf(),allowFuzzyJoined:Boolean=true):Double {
        val words=document.words
        val compact=document.compact
        return queries.maxOf {candidate->
            val joined=candidate.replace(" ","")
            if(joined.isEmpty())0.0
            else if(joined.length>=3&&compact.contains(joined))1.0
            else {
                val dictionary=document.dictionary
                val tokens=candidate.split(' ').flatMap {splitJoined(it,dictionary)}.filter {it.isNotBlank()&&it !in stop&&
                    !(it.length==2&&it.all {c->c in 'а'..'я'}&&stop.any {s->s.length==2&&distance(it,s,1)<=1})}
                if(tokens.isEmpty())0.0 else tokens.map {token->
                    val plain=maxOf(forms.getOrPut(token){variants(token)}.maxOf {variant->words.maxOfOrNull {wordScore(variant,it)}?:0.0},
                        // Recover omitted spaces against consecutive phrase words only.
                        if(token.length>=6&&compact.contains(token))1.0 else 0.0)
                    if(plain>=.68||!allowFuzzyJoined||candidate.contains(' '))plain else maxOf(plain,fuzzyJoined(token,words))
                }.average()
            }
        }
    }
    fun matches(query:String,document:String)=query.isBlank()||score(query,document)>=.68
}
