package org.mcrf.client

import android.widget.LinearLayout
import java.util.zip.GZIPInputStream

internal object RoutingProblemsUi {
    private data class Problem(val title:String,val detail:String,val open:(MainActivity,RoutingStore)->Unit)
    private val problems=listOf(Problem(
        "Не загружаются российские приложения и сайты с правилами",
        "DNS для прямого маршрута",
        ::russianDns
    ))
    fun content(activity:MainActivity,close:()->Unit)=with(activity){
        val store=RoutingStore(this)
        val body=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;setPadding(0,dp(4),0,dp(8))}
        val nodes=SettingsUiNodes(this)
        fun renderProblems() {
            body.removeAllViews()
            val simple=ExperienceModeStore(this).load()==ExperienceMode.SIMPLE
            val visible=mutableListOf<Problem>()
            visible.addAll(problems)
            if(!TvUi.enabled(this))visible.add(Problem(
                if(simple)"Мне нужно больше функций"else"Слишком много кнопок",
                if(simple)"Включить экспертный режим"else"Включить простой режим"
            ){a,_->
                HelpAdviceUi.show(a,if(simple)"Включить экспертный режим?"else"Включить простой режим?",
                    if(simple)"Появятся дополнительные кнопки и настройки. Также включится сохранённый набор маршрутов экспертного режима. Продолжить?"else"Дополнительные кнопки скроются. Включится сохранённый набор маршрутов простого режима. Экспертные настройки сохранятся. Продолжить?","Переключить"){
                if(!a.working())a.runAfterSuccess(MainActivity.Operation {
                    ExperienceModeStore(a).save(if(simple)ExperienceMode.EXPERT else ExperienceMode.SIMPLE)
                    "Режим интерфейса изменён. ${ExperienceModeStore.SAVED_COPY}"
                },false,Runnable {a.routingScreenCache.clear();a.render();renderProblems()})
                }
            })
            if(HomeUiTheme.mode(prefs).orbit)visible.add(Problem(
                "Мне нужен интерфейс попроще","Перейти на классическую тёмную тему"
            ){a,_->
                if(!a.working())a.runAfterSuccess(MainActivity.Operation {
                    check(HomeUiTheme.editMode(a.prefs,HomeUiTheme.Mode.DARK).commit())
                    "Включена классическая тёмная тема"
                },false,Runnable {a.applyUserThemeColors();renderProblems()})
            })
            HelpCatalogue.frequent.forEach {id->
                val article=HelpCatalogue.articles.first {it.id==id}
                body.addView(nodes.actionRow(article.title,"Проверить и найти решение","arrow",article.title){SmartHelpUi.advice(this@with,article,close)},space(0,8))
            }
            visible.forEach {problem->
                body.addView(nodes.actionRow(problem.title,problem.detail,"arrow",problem.title){
                    problem.open(this@with,store)
                },space(0,8))
            }
        }
        renderProblems()
        body
    }
    private fun russianDns(activity:MainActivity,store:RoutingStore):Unit=with(activity){
        val simple=ExperienceModeStore(this).load()==ExperienceMode.SIMPLE
        if(simple){
            HelpAdviceUi.show(this,"Для этого нужен экспертный режим",
                "Приложения «Напрямую» могут использовать DNS телефона, а не MCRF. Чтобы задать DNS Яндекса правилу «РФ напрямую», нужен экспертный режим. Перейти и настроить?","Перейти"){
                HelpAdviceUi.show(this,"Включить экспертный режим?","Появятся дополнительные настройки и включится сохранённый набор экспертных маршрутов. Простой набор останется сохранён.","Переключить"){
                    runAfterSuccess(MainActivity.Operation {ExperienceModeStore(this).save(ExperienceMode.EXPERT);"Включён экспертный режим"},false,Runnable {
                        routingScreenCache.clear();navigate(ClientSettingsNavigation.ROUTES);russianDns(this,RoutingStore(this))
                    })
                }
            }
            return@with
        }
        val revision=store.presentationRevision()
        val generation=store.generation()
        HelpAdviceUi.show(this,"Российские сайты не открываются",
            "Без VPN всё работает? Попробуйте DNS Яндекса для «РФ напрямую». Кнопка добавит или включит это правило. Остальные правила и общий DNS сохранятся.","Применить"){
                runAfterSuccess(MainActivity.Operation {
                    val country=GZIPInputStream(assets.open("russia-routes.bin")).use {String(ImportIO.read(it),Charsets.UTF_8)}
                    store.editAtRevision(revision,generation){current->
                        val repaired=RoutingProblemFixes.russiaYandexDns(current,country)
                        current.put("rules",repaired.getJSONArray("rules"))
                    }
                    "Для прямого маршрута включён DNS Яндекса"
                },true,Runnable {
                    McrfVpnService.reloadActiveRoutes(this@with)
                })
            }
    }
}
