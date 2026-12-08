package org.mcrf.client

/** Matches only fixed labels and aliases. Settings and Assistant share the same ranked items. */
internal object AssistantDestinations {
    data class Destination(
        val title: String,
        val page: String,
        val icon: String,
        val aliases: List<String> = emptyList(),
        val anchor: String? = null,
        val visible: SettingsSearchIndex.Context.() -> Boolean = { true },
    )

    private val sections = with(ClientSettingsNavigation) {
        listOf(
            Destination("Серверы", SERVERS, "servers", listOf("сервер", "список серверов", "подписки", "подписка", "добавить сервер", "импорт серверов")),
            Destination("Подключение VPN", "Главная", "home", listOf("подключения", "главная")),
            Destination("Белые списки", WHITELISTS, "shield", listOf("бс", "белый список")),
            Destination("Расписание", SCHEDULE, "history", listOf("профили по сети", "сетевые профили", "поведение MCRF")),
            Destination("Anubis", ANUBIS, "apps", listOf("автовключение VPN для приложений", "заморозка приложений"), visible = { !tv && vpn }),
            Destination("WARP", "WARP", "warp", listOf("Cloudflare WARP"), visible = { expert && !tv }),
            Destination(ROOT, ROOT, "gear"),
        )
    }

    private data class Name(val document: SmartSearch.Document, val literal: String)
    private data class Indexed(val destination: Destination, val section: Boolean, val names: List<Name>)

    private val index by lazy {
        (sections + SettingsSearchIndex.entries).mapIndexed { index, destination ->
            val names = (listOf(destination.title) + destination.aliases).map { Name(SmartSearch.prepare(it), SmartSearch.literalCompact(it)) }
            Indexed(destination, index < sections.size, names)
        }
    }

    private val questionWords = setOf("где", "найти", "открыть", "покажи", "показать", "найди", "нахожу", "находится",
        "искать", "включить", "выключить", "изменить", "поменять", "настройка", "настройки", "параметр", "параметры")

    fun search(
        query: String,
        context: SettingsSearchIndex.Context = SettingsSearchIndex.Context(),
        includeSections: Boolean = true,
        pageAvailable: (String) -> Boolean = { true },
    ): List<Destination> {
        if (query.isBlank()) return emptyList()
        val variants = SmartSearch.variants(query)
        val focused = variants.map { it.split(' ').filterNot(questionWords::contains).joinToString(" ") }
        val candidates = (variants + focused).distinct()
        val compact = variants.map { it.replace(" ", "") }.toSet() + SmartSearch.literalCompacts(query)
        // These queries belong to the existing help article and never offered a section result.
        if (compact.any { it == "логи" || it == "logcat" }) return emptyList()
        val focusedCompact = focused.map { it.replace(" ", "") }.toSet()
        val visible = index.filter { (destination, section) ->
            (includeSections || !section) && destination.visible(context) &&
                ClientSettingsNavigation.visible(destination.page, context.mode) &&
                UsageFeatures.visible(destination.page, context.features) && pageAvailable(destination.page)
        }
        val exactMatches = visible.mapNotNull { (destination, section, names) ->
            val exact = names.indexOfFirst { it.document.compact in compact || it.literal in compact }
            val significant = names.indexOfFirst { it.document.compact in focusedCompact }
            val score = when {
                exact == 0 -> 4
                exact > 0 -> 3
                significant == 0 -> 2
                significant > 0 -> 1
                else -> return@mapNotNull null
            }
            Triple(destination, section, score)
        }
        val exact = exactMatches.sortedByDescending { it.third }.map { it.first }
        if (exactMatches.any { !it.second }) return exact
        val forms = hashMapOf<String, List<String>>()
        // A section shortcut is additive. Its exact match must not hide settings
        // that rank for the same query when searching inside Settings.
        val fuzzy = visible.asSequence().filter { exact.isEmpty() || !it.section }
            .takeWhile { !Thread.currentThread().isInterrupted }.mapNotNull { (destination, section, names) ->
            val score = names.maxOf { SmartSearch.score(candidates, it.document, forms, allowFuzzyJoined = !section) }
            (destination to score).takeIf { score >= if (section) .82 else .72 }
        }.sortedByDescending { it.second }
            .map { it.first }
            .toList()
        return exact + fuzzy
    }
}
