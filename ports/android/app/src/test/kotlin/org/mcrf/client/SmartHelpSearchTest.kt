package org.mcrf.client

import org.junit.Assert.*
import org.junit.Test

class SmartHelpSearchTest {
    @Test fun knownSymptomsSurviveTypingErrorsAndLayout(){
        val cases=mapOf(
            "днс" to "dns-provider","вты" to "dns-provider","dns" to "dns-provider",
            "нр раббчтает апв6" to "ipv6","не груит саит" to "website",
            "не грузит сайт" to "website","ничегонегрузит" to "website",
            "негруитсаит" to "website",
            "помогите пожалуйста вообще не грузит сайт" to "website",
            "не пашет инет" to "website","ай пи ви шесть" to "ipv6","ди эн эс" to "dns-provider",
            "хром браузер" to "browser","подписка 403" to "subscription403",
            "оплатил expired" to "quota","adguard другой vpn" to "other-vpn",
            "неоткрываютсяроссийскиесайты" to "ru-dns",
            "яндекс не загружается с правилами" to "ru-dns",
            "фейк айпи" to "dns-fakeip","fakeip" to "dns-fakeip",
            "ипв6" to "ipv6","ipv6" to "ipv6","айпиви6" to "ipv6",
            "ipv6 утечка" to "ipv6-leak","nat64" to "ipv6-only",
            "ipv6 only" to "ipv6-only","aaaa" to "ipv6-aaaa",
            "doh bootstrap" to "dns-doh","dot 853" to "dns-dot",
            "приватный dns" to "dns-private","кеш dns старый адрес" to "dns-cache",
            "сертификат tls" to "tls","много кнопок" to "simple",
            "больше функций" to "expert","подпсика" to "subscriptions",
            "заморзка" to "freeze","батарея нагрев" to "battery",
            "ghbdfnysq вты" to "dns-private"
        )
        val failures=cases.mapNotNull {(query,id)->HelpCatalogue.search(query).let {hits->if(hits.any {it.article.id==id})null else "$query -> $id, got ${hits.map {it.article.id}}"}}
        assertTrue(failures.joinToString("; "),failures.isEmpty())
    }
    @Test fun rankingDiscriminatesSpecificSymptoms(){
        listOf("не грузит сайт" to "website","не работает ipv6" to "ipv6","ipv6 утечка" to "ipv6-leak","dns doh bootstrap" to "bootstrap",
            "слишком много кнопок" to "simple","nat64 dns64" to "ipv6-only").forEach {(q,id)->
            assertEquals(q,id,HelpCatalogue.search(q).firstOrNull()?.article?.id)
        }
    }
    @Test fun concreteInstallationAndPermissionAnswersRankFirst() {
        val cases = mapOf(
            "как установить движок" to "clientx-engine-not-installed",
            "как скачать анубис" to "anubis-install",
            "play protect блокирует анубис" to "play-protect-install",
            "разрешить установку из этого источника" to "unknown-apps-install",
        )
        cases.forEach { (query, id) ->
            assertEquals(query, id, HelpCatalogue.search(query).firstOrNull()?.article?.id)
        }
        assertEquals(ClientSettingsNavigation.ANUBIS, HelpCatalogue.articles.first { it.id == "anubis-install" }.page)
        assertEquals(ClientSettingsNavigation.UPDATES, HelpCatalogue.articles.first { it.id == "clientx-engine-not-installed" }.page)
        assertTrue(HelpCatalogue.search("http 206 partial content").isEmpty())
    }

    @Test fun assistantDestinationsIncludeServersAndRulesButNotLogs() {
        assertEquals(ClientSettingsNavigation.SERVERS, AssistantDestinations.search("список серверов").first().page)
        assertEquals(ClientSettingsNavigation.SERVERS, AssistantDestinations.search("cthdths").first().page)
        assertEquals(ClientSettingsNavigation.ROUTES, AssistantDestinations.search("правила").first().page)
        assertEquals(ClientSettingsNavigation.ANUBIS, AssistantDestinations.search("анубис").first().page)
        assertEquals(ClientSettingsNavigation.UPDATES, AssistantDestinations.search("движки").first().page)
        assertTrue(AssistantDestinations.search("логи").isEmpty())
        assertTrue(AssistantDestinations.search("logcat").isEmpty())
    }

    @Test fun voiceOnlyRetriesAgainstAnAppropriateLocalLanguageTag() {
        assertEquals(listOf("ru-RU"), localVoiceLanguages(null))
        assertEquals(listOf("ru-RU"), localVoiceLanguages(java.util.Locale.ROOT))
        assertEquals(listOf("ru-RU"), localVoiceLanguages(java.util.Locale.forLanguageTag("ru")))
        assertEquals(listOf("ru-RU"), localVoiceLanguages(java.util.Locale.forLanguageTag("ru-RU")))
        assertEquals(listOf("ru-BY"), localVoiceLanguages(java.util.Locale.forLanguageTag("ru-BY")))
        assertEquals(listOf("ru-RU", "en-GB"), localVoiceLanguages(java.util.Locale.UK))
    }

    @Test fun fuzzyMatchingDoesNotAcceptArbitraryGarbage(){
        listOf("","   ","жщъйфываюжщъ","zzzxxyyqqq","123456789123456789").forEach {assertTrue(it,HelpCatalogue.search(it).isEmpty())}
        assertFalse(SmartSearch.matches("tls","dns резолвер"))
        assertTrue(SmartSearch.matches("пдоключение","подключение сервер"))
    }
    @Test fun catalogueIsUniqueAndHasActions(){
        assertEquals(HelpCatalogue.articles.size,HelpCatalogue.articles.map {it.id}.distinct().size)
        HelpCatalogue.articles.forEach {assertTrue(it.advice.length>50);assertTrue(it.page.isNotBlank())}
    }
    @Test fun inputAndOutputAreBounded(){
        assertTrue(SmartSearch.normalize("а".repeat(100000)).length<=512)
        assertTrue(HelpCatalogue.search("dns").size<=6)
    }
    @Test fun settingsUseTheSameLayoutAndTypoMatching(){
        val settings = ClientSettingsNavigation.DNS
        assertEquals(settings,AssistantDestinations.search("вты", includeSections = false).first().page)
        assertEquals(settings,AssistantDestinations.search("вты").first().page)
        assertEquals(settings,AssistantDestinations.search("днс").first().page)
    }
    @Test fun exactArticleTitlesLeadToTheirOwnSolution(){
        val failures=HelpCatalogue.articles.mapNotNull {article->
            val first=HelpCatalogue.search(article.title).firstOrNull()?.article?.id
            if(first==article.id)null else "${article.id} -> $first"
        }
        assertTrue(failures.joinToString("; "),failures.isEmpty())
    }
    @Test fun naturalPhrasesFindTheirReviewedSolution(){
        val failures=HelpCatalogue.articles.flatMap {a->a.phrases.mapNotNull {q->
            if(HelpCatalogue.search(q).any {it.article.id==a.id})null else "${a.id}: $q"
        }}
        assertTrue(failures.take(20).joinToString("; "),failures.isEmpty())
    }
    @Test fun expandedPhrasesSurviveMissingSpacesAndWrongLayout(){
        val latin="qwertyuiop[]asdfghjkl;'zxcvbnm,."
        val ru="йцукенгшщзхъфывапролджэячсмитьбю"
        val failures=HelpCatalogue.articles.filter {it.phrases.isNotEmpty()}.flatMap {a->
            val q=a.phrases.first()
            listOf(q.replace(" ",""),q.lowercase(java.util.Locale.ROOT).map {c->ru.indexOf(c).let {if(it>=0)latin[it]else c}}.joinToString(""))
                .mapNotNull {v->if(HelpCatalogue.search(v).any {it.article.id==a.id})null else "${a.id}: $v"}
        }
        assertTrue(failures.take(20).joinToString("; "),failures.isEmpty())
    }
}
