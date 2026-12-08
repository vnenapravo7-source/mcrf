package org.mcrf.client

import android.app.AlertDialog
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import org.json.JSONObject

/** Received rules grouped by source, with edits routed to the owner of each policy. */
internal object SubscriptionRoutingUi {
    private val worker=java.util.concurrent.Executors.newSingleThreadExecutor()
    private const val PAGE_SIZE=20
    private const val COLLAPSED="receivedRoutingCollapsed"
    private val expanded=java.util.WeakHashMap<MainActivity,MutableSet<String>>()

    fun add(activity:MainActivity,page:LinearLayout,entries:List<ServerImport.Server>)=with(activity) {
        val card=LinearLayout(activity).apply {orientation=LinearLayout.VERTICAL;tag="subscription-routing-sources"}
        page.addView(card,space(0,12));refresh(activity,card,entries)
    }

    /** The catalogue can change while the local rules' rendered cache remains valid. */
    fun refresh(activity:MainActivity,root:View,serverSnapshot:List<ServerImport.Server>?=null):Unit=with(activity) {
        val card=root.findViewWithTag<LinearLayout>("subscription-routing-sources")?:return
        card.removeAllViews();card.visibility=View.VISIBLE
        val loading=text("Проверяем полученные правила…",12,Loft.MUTED)
        card.addView(loading,space(6,0))
        val started=android.os.SystemClock.elapsedRealtime()
        val snapshot=catalogue.subscriptions()
        val entries=serverSnapshot?:catalogue.entries()
        val captured=android.os.SystemClock.elapsedRealtime()
        worker.execute {
            val dequeued=android.os.SystemClock.elapsedRealtime()
            val result=runCatching {
                SubscriptionRoutingPresentation.sources(snapshot,entries,ReceivedServerRouting.snapshots(activity,entries,snapshot),routing.snapshot())
            }
            val computed=android.os.SystemClock.elapsedRealtime()
            runOnUiThread {
                if(card.isAttachedToWindow&&loading.parent===card&&!isDestroyed&&!isFinishing) {
                    result.fold({sources->
                        card.removeView(loading)
                        if(sources.isEmpty())card.visibility=View.GONE else {
                            card.background=when {
                                HomeUiTheme.concept!=null->flat(Loft.SURFACE,0,Loft.LINE)
                                dashboardLayout()->DashboardUi.cardSurface(activity,20)
                                else->Loft.popupBackground(activity)
                            }
                            val list=LinearLayout(activity).apply {orientation=LinearLayout.VERTICAL;tag="received-routing-list"}
                            var collapsed=prefs.getBoolean(COLLAPSED,false)
                            val arrow=iconButton("down", "Полученные правила")
                            val header=LinearLayout(activity).apply {
                                tag="received-routing-toggle"
                                gravity=Gravity.CENTER_VERTICAL
                                minimumHeight=dp(48)
                                setPaddingRelative(dp(12),0,dp(4),0)
                                addView(text("Полученные правила",16,Loft.INK).apply {isAccessibilityHeading=true},
                                    LinearLayout.LayoutParams(0,-2,1f))
                                addView(arrow,LinearLayout.LayoutParams(dp(48),dp(48)))
                            }
                            fun update() {
                                list.visibility=if(collapsed)View.GONE else View.VISIBLE
                                arrow.rotation=if(collapsed)0f else 180f
                                arrow.contentDescription=if(collapsed)"Раскрыть полученные правила" else "Свернуть полученные правила"
                                header.contentDescription=arrow.contentDescription
                                if(collapsed)list.removeAllViews()
                                else if(list.childCount==0){
                                    val colors=sourceColors(sources)
                                    pages(activity,list,null,sources,"sources"){container,source,_->
                                        if(container.childCount>0)divider(container,0,0)
                                        container.addView(sourceGroup(activity,source,colors.getValue(source.id)))
                                    }
                                }
                            }
                            fun toggle(){collapsed=!collapsed;prefs.edit().putBoolean(COLLAPSED,collapsed).apply();update()}
                            header.setOnClickListener {toggle()};arrow.setOnClickListener {toggle()}
                            card.addView(header)
                            card.addView(list)
                            update()
                        }
                        if(BuildConfig.DEBUG) {
                            val finished=android.os.SystemClock.elapsedRealtime()
                            android.util.Log.d("McrfRoutesTiming","received capture=${captured-started} queue=${dequeued-captured} compute=${computed-dequeued} uiWait=${finished-computed} total=${finished-started}")
                        }
                    },{loading.text="Не удалось прочитать полученные правила. Сохранённые данные не изменены."})
                }
            }
        }
    }

    private fun sourceColors(sources:List<SubscriptionRoutingPresentation.Source>):Map<String,Int> {
        val used=mutableSetOf<Int>()
        return sources.sortedBy {it.id}.associate {source->
            var hue=(source.id.hashCode().toLong() and 0x7fffffffL).rem(360).toFloat()
            repeat(minOf(sources.size,12)) {if(used.any {kotlin.math.abs(it-hue.toInt())<24||kotlin.math.abs(it-hue.toInt())>336})hue=(hue+137.5f)%360}
            var attempts=0
            while(hue.toInt() in used&&attempts++<360)hue=(hue+137f)%360
            used.add(hue.toInt())
            source.id to android.graphics.Color.HSVToColor(floatArrayOf(hue,if(Loft.dark).42f else .72f,if(Loft.dark).95f else .48f))
        }
    }

    private fun sourceGroup(activity:MainActivity,source:SubscriptionRoutingPresentation.Source,color:Int)=with(activity) {
        val open=expanded.getOrPut(activity){mutableSetOf()}
        val group=LinearLayout(activity).apply {
            orientation=LinearLayout.VERTICAL
            tag="subscription-routing-group-${source.id}"
            if(HomeUiTheme.concept!=null)background=flat(Loft.FIELD,0,Loft.LINE)
            setPaddingRelative(dp(12),dp(6),dp(4),dp(6))
        }
        val header=LinearLayout(activity).apply {orientation=LinearLayout.HORIZONTAL;isBaselineAligned=false;gravity=android.view.Gravity.CENTER_VERTICAL;minimumHeight=dp(48)}
        val labels=LinearLayout(activity).apply {orientation=LinearLayout.VERTICAL}
        val headingColor=if(dashboardLayout()) {
            (0..20).asSequence().map {step->Loft.mix(color,Loft.INK,step/20f)}
                .firstOrNull {candidate->UserThemeColors.contrast(candidate,Loft.SURFACE)>=4.5}
                ?:Loft.INK
        }else color
        labels.addView(text(source.title+" · ${source.matchCount}",16,headingColor).apply {isAccessibilityHeading=true;tag="subscription-routing-source-${source.id}"})
        labels.addView(text("${source.originLabel} · ${source.status}",12,Loft.MUTED).apply {tag="subscription-routing-source-status-${source.id}"},space(4,0))
        header.addView(labels,LinearLayout.LayoutParams(0,-2,1f))
        val arrow=iconButton("down","Раскрыть правила ${source.title}")
        header.addView(arrow,LinearLayout.LayoutParams(dp(48),dp(48)))
        group.addView(header)
        val body=LinearLayout(activity).apply {orientation=LinearLayout.VERTICAL;tag="subscription-routing-body-${source.id}"}
        var built=false
        lateinit var update:()->Unit
        fun toggle(){
            if(source.id in open)open.remove(source.id)else open.add(source.id)
            update()
        }
        // Render lazily: a catalogue with many collapsed sources creates no rule views.
        update={
            val visible=source.id in open
            if(visible&&!built){buildProfile(activity,body,source);built=true}
            if(!visible&&built){body.removeAllViews();built=false}
            body.visibility=if(visible)View.VISIBLE else View.GONE
            arrow.rotation=if(visible)180f else 0f
            arrow.contentDescription=(if(visible)"Свернуть" else "Раскрыть")+" правила ${source.title}"
            header.contentDescription="${source.title}. ${source.originLabel}. ${source.status}. Условий: ${source.matchCount}. "+arrow.contentDescription
        }
        header.setOnClickListener {toggle()};arrow.setOnClickListener {toggle()}
        group.addView(body)
        update()
        group
    }

    private fun buildProfile(activity:MainActivity,body:LinearLayout,source:SubscriptionRoutingPresentation.Source):Unit=with(activity) {
        if(source.profileName.isNotBlank()&&source.profileName!=source.title)body.addView(text(source.profileName,14,Loft.INK),space(8,8))
        body.addView(text(source.status,12,Loft.MUTED).apply {tag="subscription-routing-status"},space(0,8))
        val owner=source.editSource
        if(owner!=null) {
            body.addView(button("Общие настройки правил",false).apply {
                tag="received-rules-settings"
                if(HomeUiTheme.concept!=null) {
                    backgroundTintList=null
                    foreground=null
                    background=android.graphics.drawable.RippleDrawable(
                        android.content.res.ColorStateList.valueOf(Loft.ripple()),
                        flat(Loft.FIELD,0,Loft.mix(Loft.LINE,Loft.INK,.38f)),
                        flat(android.graphics.Color.WHITE,0,0)
                    )
                } else RouteChoiceUi.outline(this)
                setOnClickListener {editDefaults(activity,owner)}
            },space(0,8))
            if(source.pending&&owner.subscriptionId!=null)body.addView(button("Рассмотреть обновление правил",false).apply {
                tag="received-rules-review"
                setOnClickListener {SubscriptionPolicyUi.review(activity,owner.subscriptionId)}
            },space(0,8))
            val actions=LinearLayout(activity).apply {gravity=Gravity.CENTER_VERTICAL;isBaselineAligned=false}
            actions.addView(button("Добавить правило",false).apply {
                tag="received-rules-add"
                setOnClickListener {editRule(activity,owner,null)}
            },LinearLayout.LayoutParams(0,-2,1f))
            if(owner.copyId!=null&&owner.subscriptionId!=null)actions.addView(iconButton("trash","Удалить копию правил").apply {
                setOnClickListener {
                    ThemedDialogBuilder(activity).setTitle("Удалить копию правил?")
                        .setNegativeButton("Отмена",null).setPositiveButton("Удалить") { _, _ ->
                            run(MainActivity.Operation {catalogue.deleteSubscriptionRuleCopy(owner.subscriptionId,owner.copyId);"Копия удалена"})
                        }.show()
                }
            },LinearLayout.LayoutParams(dp(48),dp(48)))
            body.addView(actions,space(0,8))
        }
        if(source.updatedAt>0) {
            body.addView(text("Дата данных: "+java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.SHORT).format(java.util.Date(source.updatedAt)),12,Loft.MUTED).apply {tag="subscription-routing-date"},space(0,8))
        }
        if(source.defaultTarget.isNotBlank())body.addView(text("Остальной трафик: ${SubscriptionRoutingPresentation.targetLabel(source.defaultTarget)}",14,Loft.INK),space(0,8))
        if(source.detailsSummary.isNotBlank()) {
            body.addView(text(preview(source.detailsSummary),12,Loft.MUTED),space(0,8))
            if(preview(source.detailsSummary)!=source.detailsSummary)body.addView(button("Параметры источника",false).apply {setOnClickListener {showCondition(activity,"Параметры источника",source.detailsSummary)}},space(0,8))
        }
        if(source.dnsSummary.isNotBlank()) {
            body.addView(text(preview(source.dnsSummary),13,Loft.MUTED).apply {tag="subscription-routing-dns";setTextIsSelectable(true);defaultFocusHighlightEnabled=false},space(0,8))
            if(preview(source.dnsSummary)!=source.dnsSummary)body.addView(button("Все настройки DNS",false).apply {setOnClickListener {showCondition(activity,"DNS источника",source.dnsSummary)}},space(0,12))
        }
        if(source.lists.isNotEmpty())body.addView(button("Связанные списки · ${source.lists.size}",false).apply {
            tag="subscription-routing-lists-open";setOnClickListener {showLists(activity,source)}
        },space(0,12))
        if(source.rows.isNotEmpty()) {
            val summary=if(source.matchCount==source.rows.size) "Правил: ${source.rows.size}"
                else "Условий: ${source.matchCount} в ${source.rows.size} группах"
            body.addView(text("$summary · порядок сверху вниз",12,Loft.MUTED),space(0,8))
        }
        val rules=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;tag="subscription-routing-rule-page"}
        body.addView(rules)
        pages(activity,rules,null,source.rows,"rules-${source.id}"){container,row,index->
            val ruleView=LinearLayout(activity).apply {
                orientation=LinearLayout.VERTICAL;tag="subscription-routing-rule-${source.id}-$index"
                setPadding(dp(4),dp(4),dp(4),0)
            }
            val editId=row.ruleId
            val title=text(if(row.matches>1)"${row.title} · ${row.matches}" else row.title,14,Loft.INK).apply {
                maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
            }
            ruleView.addView(title)
            val actions=LinearLayout(activity).apply {orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;isBaselineAligned=false}
            actions.addView(text(SubscriptionRoutingPresentation.targetLabel(row.target),12,Loft.MUTED).apply {
                maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END
            },LinearLayout.LayoutParams(0,-2,1f))
            actions.addView(iconButton("info","Условия правила ${row.title}").apply {
                tag="subscription-routing-rule-open-${source.id}-$index"
                setOnClickListener {showCondition(activity,row.title,row.condition,row)}
            },LinearLayout.LayoutParams(dp(48),dp(48)))
            if(owner!=null&&editId!=null) {
                val scope=if(row.sharedConditions>1)"списка, в который входит ${row.title}" else "правила ${row.title}"
                actions.addView(iconButton("edit","Изменить условия $scope").apply {
                    tag="received-rules-edit-${source.id}-$index"
                    setOnClickListener {editRule(activity,owner,editId,row)}
                },LinearLayout.LayoutParams(dp(48),dp(48)))
                actions.addView(iconButton("more","Действия $scope").apply {
                    setOnClickListener {ruleMenu(activity,this,owner,editId,row.title,row.sharedConditions)}
                },LinearLayout.LayoutParams(dp(48),dp(48)))
                actions.addView(Switch(activity).apply {
                    tag="received-rules-enabled-${source.id}-$index";contentDescription="Включение $scope"
                    tune(this);isChecked=row.enabled
                    setOnCheckedChangeListener { _, enabled->
                        if(working()) {
                            setOnCheckedChangeListener(null)
                            isChecked=row.enabled
                            refresh(activity,body.rootView)
                        } else {
                            isEnabled=false
                            mutate(activity,owner,{state->rule(state,editId).put("enabled",enabled)}) { error->
                                alert("Маршруты",error.message.orEmpty())
                                refresh(activity,body.rootView)
                            }
                        }
                    }
                },LinearLayout.LayoutParams(dp(48),dp(48)))
            }
            ruleView.addView(actions)
            container.addView(ruleView)
        }
    }

    private fun settings(activity:MainActivity, owner:SubscriptionRoutingPresentation.EditSource):JSONObject {
        owner.groupId?.let { return requireNotNull(RoutingGroups.importedSettings(activity.routing.snapshot(),it)) {
            "Группа правил удалена."
        } }
        val sub=activity.catalogue.subscriptions().firstOrNull {it.getString("id")==owner.subscriptionId}
            ?:throw IllegalArgumentException("Подписка удалена.")
        val profile=if(owner.copyId==null)SubscriptionRulePolicy.effective(sub)
            else SubscriptionRulePolicy.copies(sub).firstOrNull {it.getString("id")==owner.copyId}
        return requireNotNull(profile) {"Группа правил больше недоступна."}.getJSONObject("settings")
    }

    private fun rule(state:JSONObject,id:String):JSONObject {
        val rules=GeoDataConfig.orderedRules(state)
        return (0 until rules.length()).map(rules::getJSONObject).firstOrNull {it.getString("id")==id}
            ?:throw IllegalArgumentException("Правило удалено.")
    }

    private fun editDefaults(activity:MainActivity,owner:SubscriptionRoutingPresentation.EditSource)=with(activity) {
        if(working())return@with
        try {
            val current=settings(activity,owner)
            val revision=SubscriptionRulePolicy.fingerprint(current)
            val generation=ProfileStore.generation(activity)
            val state=SubscriptionRulePolicy.state(current)
            val targets=arrayOf("proxy","direct","block")
            val target=RouteChoiceUi.spinner(this,arrayOf("VPN / прокси","Напрямую","Блок"),
                targets.indexOf(state.getString("defaultTarget"))).apply {tag="received-settings-target"}
            val global=state.getJSONObject("globalDns")
            val advanced=AdvancedDnsConfig.value(state)
            val mainDns=DnsEditor(this,global,routeChoices=true,anchorPrefix="received-global-dns")
            val direct=DnsEditor(this,advanced.getJSONObject("direct"),routeChoices=true,anchorPrefix="received-direct-dns")
            val local=DnsEditor(this,advanced.getJSONObject("local"),routeChoices=true,anchorPrefix="received-bootstrap-dns")
            val finals=arrayOf("remote","direct")
            val finalDns=RouteChoiceUi.spinner(this,arrayOf("DNS через VPN","DNS прямого выхода"),
                finals.indexOf(advanced.getString("final"))).apply {tag="received-settings-dns-final"}
            val form=EditorLayout.profileBody(this)
            form.addView(field("Остальной трафик",target),space(0,12))
            divider(form,0,12)
            for((title,dns) in listOf("DNS через VPN" to mainDns,"DNS прямого выхода" to direct,
                "DNS для подключения к серверам" to local)){
                form.addView(card().apply {
                    background=flat(Loft.mix(Loft.SURFACE,Loft.ACCENT,.07f),16,
                        Loft.mix(Loft.LINE,Loft.INK,.3f))
                    addView(text(title,16,Loft.INK).apply {
                        isAccessibilityHeading=true
                        typeface=android.graphics.Typeface.DEFAULT_BOLD
                    })
                    divider(this,10,10)
                    addView(dns.view)
                },space(0,12))
            }
            divider(form,0,4)
            form.addView(field("DNS по умолчанию",finalDns),space(0,8))
            val errorLine=text("",12,Loft.ERROR).apply {visibility=View.GONE}
            form.addView(errorLine,space(4,0))
            val dialog=ThemedDialogBuilder(this,centeredWrap=true,outlineActions=true).setTitle("Общие настройки правил")
                .setView(routeDialogScroll(this,form)).setNegativeButton("Отмена",null).setPositiveButton("Сохранить",null).create()
            fun failure(error:Exception) {
                errorLine.text=error.message?:"Не удалось сохранить настройки группы."
                errorLine.visibility=View.VISIBLE
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled=true
            }
            dialog.setOnShowListener {
                val saveButton=dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {tag="received-settings-save"}
                saveButton.setOnClickListener {
                    try {
                        val action=targets[target.selectedItemPosition]
                        val dns=mainDns.value()
                        val directValue=direct.value()
                        val localValue=local.value()
                        val final=finals[finalDns.selectedItemPosition]
                        val next=JSONObject(advanced.toString())
                        var changedAdvanced=false
                        for((key,value) in listOf("direct" to directValue,"local" to localValue)){
                            AdvancedDnsEditorChanges.resolver(advanced.getJSONObject(key),value)?.let {
                                next.put(key,it);changedAdvanced=true
                            }
                        }
                        if(final!=advanced.getString("final")){next.put("final",final);changedAdvanced=true}
                        if(changedAdvanced){next.put("enabled",true);AdvancedDnsConfig.validate(next)}
                        DnsConfig.build(dns,"d","b")
                        saveButton.isEnabled=false
                        save(activity,owner,revision,generation,{draft->
                            if(action!=state.getString("defaultTarget"))draft.put("defaultTarget",action)
                            AdvancedDnsEditorChanges.resolver(global,dns)?.let {draft.put("globalDns",it)}
                            if(changedAdvanced)draft.put("advancedDns",next)
                        },dialog::dismiss,::failure)
                    }catch(error:Exception){failure(error)}
                }
            }
            dialog.show()
        }catch(error:Exception){alert("Маршруты",error.message?:"Не удалось открыть настройки группы.")}
    }

    private fun editRule(activity:MainActivity,owner:SubscriptionRoutingPresentation.EditSource,id:String?,row:SubscriptionRoutingPresentation.Row?=null)=with(activity) {
        if(working())return@with
        try {
            val settings=settings(activity,owner)
            val revision=SubscriptionRulePolicy.fingerprint(settings)
            val generation=ProfileStore.generation(activity)
            val snapshot=SubscriptionRulePolicy.state(settings)
            val original=id?.let {rule(snapshot,it)}
            RouteRuleUi(activity,object:RouteRuleUi.Session {
                override val scope=RouteRuleUi.Scope.PROFILE
                override fun snapshot()=snapshot
                override fun revision()=revision
                override fun generation()=generation
                override fun editable(rule:JSONObject)=TextGeoRules.editable(rule)
                override fun commit(revision:String,generation:String,edit:(JSONObject)->Unit,saved:()->Unit,failed:(Exception)->Unit) {
                    save(activity,owner,revision,generation,edit,saved,failed)
                }
            }).edit(original,displayTitle=row?.title,selectedReference=row?.reference)
        } catch(error:Exception) {alert("Маршруты",error.message?:"Не удалось открыть редактор.")}
    }

    private fun mutate(activity:MainActivity,owner:SubscriptionRoutingPresentation.EditSource,edit:(JSONObject)->Unit,failed:(Exception)->Unit) {
        try {
            val revision=SubscriptionRulePolicy.fingerprint(settings(activity,owner))
            save(activity,owner,revision,ProfileStore.generation(activity),edit,{},failed)
        } catch(error:Exception) {failed(error)}
    }

    private fun save(activity:MainActivity,owner:SubscriptionRoutingPresentation.EditSource,revision:String,generation:String,
                     edit:(JSONObject)->Unit,saved:()->Unit,failed:(Exception)->Unit) {
        worker.execute {
            val result=runCatching {
                if(owner.groupId!=null) {
                    val store=activity.routing
                    val (_,routeGeneration)=store.snapshotWithGeneration()
                    require(ProfileStore.generation(activity)==generation) {"Настройки восстановлены. Откройте редактор заново."}
                    store.editInGeneration(routeGeneration) { RoutingGroups.editImported(it,owner.groupId,revision,edit) }
                } else {
                    activity.catalogue.editSubscriptionRules(requireNotNull(owner.subscriptionId),owner.copyId,revision,generation,edit)
                }
            }
            activity.runOnUiThread {
                if(!activity.isDestroyed&&!activity.isFinishing)result.fold({
                    saved();activity.render()
                },{error->failed(error as? Exception ?: IllegalStateException("Не удалось сохранить правило.",error))})
            }
        }
    }

    private fun ruleMenu(activity:MainActivity,anchor:View,owner:SubscriptionRoutingPresentation.EditSource,id:String,title:String,sharedConditions:Int) {
        val shared=sharedConditions>1
        val actions=if(shared)listOf("Поднять список", "Опустить список", "Удалить список") else listOf("Поднять", "Опустить", "Удалить")
        DropdownPopup.show(activity,anchor,title,actions.map {DropdownPopup.Item(it,selectable=false)},-1){index->
            fun change()=mutate(activity,owner,{state->
                val arrays=listOfNotNull(state.getJSONArray("rules"),state.optJSONObject("geoData")?.optJSONArray("providerRules"))
                val rows=arrays.firstOrNull {list->(0 until list.length()).any {list.getJSONObject(it).getString("id")==id}}
                    ?:throw IllegalArgumentException("Правило удалено.")
                val position=(0 until rows.length()).first {rows.getJSONObject(it).getString("id")==id}
                if(index==2) {
                    rows.remove(position)
                    GeoDataConfig.retireUnreferencedProviderSelectors(state)
                } else {
                    val other=position+if(index==0)-1 else 1
                    require(other in 0 until rows.length()) {"Правило уже на границе своего списка."}
                    val saved=rows.getJSONObject(other)
                    rows.put(other,rows.getJSONObject(position)).put(position,saved)
                }
            }) {error->activity.alert("Маршруты",error.message.orEmpty())}
            if(index!=2)change()else ThemedDialogBuilder(activity).setTitle(if(shared)"Удалить список?" else "Удалить правило?")
                .setMessage(if(shared)"Будут удалены все условия списка, в том числе $title." else title)
                .setNegativeButton("Отмена",null).setPositiveButton("Удалить") { _, _ -> change() }.show()
        }
    }

    private fun showLists(activity:MainActivity,source:SubscriptionRoutingPresentation.Source)=with(activity) {
        val body=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8));tag="subscription-routing-lists"}
        val scroll=ScrollView(this).apply {defaultFocusHighlightEnabled=false;addView(body)}
        pages(activity,body,scroll,source.lists,"lists"){container,list,_->
                container.addView(button(list.title,false).apply {
                    tag="subscription-routing-list-${list.id}";setSingleLine(false);maxLines=4
                    setOnClickListener {showCondition(activity,list.title,list.content)}
                },space(0,6))
        }
        ThemedDialogBuilder(this).setTitle("Связанные списки").setView(scroll).setNegativeButton("Закрыть",null).show()
    }

    /** Replace a page instead of accumulating unbounded native views in one ScrollView. */
    private fun <T> pages(activity:MainActivity,body:LinearLayout,scroll:ScrollView?,items:List<T>,kind:String,
                          row:(LinearLayout,T,Int)->Unit)=with(activity) {
        var page=0
        fun render(reveal:Boolean=false) {
            body.removeAllViews()
            val first=page*PAGE_SIZE;val end=minOf(first+PAGE_SIZE,items.size)
            for(index in first until end)row(body,items[index],index)
            if(items.size>PAGE_SIZE) {
                val navigation=LinearLayout(activity).apply {isBaselineAligned=false;gravity=android.view.Gravity.CENTER_VERTICAL}
                navigation.addView(button("Назад",false).apply {
                    tag="subscription-routing-prev-$kind";isEnabled=page>0
                    setOnClickListener {if(page>0){page--;render(true)}}
                },LinearLayout.LayoutParams(0,-2,1f))
                navigation.addView(text("${page+1}/${(items.size+PAGE_SIZE-1)/PAGE_SIZE}",12,Loft.MUTED).apply {
                    tag="subscription-routing-page-$kind";gravity=android.view.Gravity.CENTER;setPadding(dp(8),0,dp(8),0)
                })
                navigation.addView(button("Далее",false).apply {
                    tag="subscription-routing-more-$kind";isEnabled=end<items.size
                    setOnClickListener {if((page+1)*PAGE_SIZE<items.size){page++;render(true)}}
                },LinearLayout.LayoutParams(0,-2,1f))
                body.addView(navigation,space(4,0))
            }
            scroll?.scrollTo(0,0)
            scroll?.post {if(body.isAttachedToWindow)scroll.scrollTo(0,0)}
            if(reveal&&scroll==null)body.post {
                if(body.isAttachedToWindow)body.requestRectangleOnScreen(android.graphics.Rect(0,0,body.width,minOf(body.height,dp(96))),false)
            }
        }
        render()
    }

    private fun prefix(text:String,size:Int):String {
        var end=minOf(text.length,size)
        if(end>0&&end<text.length&&Character.isHighSurrogate(text[end-1])&&Character.isLowSurrogate(text[end]))end--
        return text.substring(0,end)
    }

    private fun preview(text:String):String {
        val value=prefix(text,600).lineSequence().take(6).joinToString("\n")
        return if(value.length<text.length)value+"…"else value
    }

    private fun textPages(text:String,size:Int):List<String> {
        val pages=mutableListOf<String>();var start=0
        while(start<text.length) {
            var end=(start+size).coerceAtMost(text.length)
            if(end<text.length&&Character.isHighSurrogate(text[end-1])&&Character.isLowSurrogate(text[end]))end--
            pages.add(text.substring(start,end));start=end
        }
        return pages
    }
    private fun showCondition(activity:MainActivity,title:String,condition:String,row:SubscriptionRoutingPresentation.Row?=null)=with(activity) {
        // A valid remote rule can contain thousands of conditions. Bound each text layout,
        // while preserving access to the complete received content without truncation.
        val pages=textPages(condition,4000).ifEmpty {listOf("Нет условий")}
        var index=0
        val value=text(pages.first(),14,Loft.INK).apply {
            tag="subscription-routing-condition";setTextIsSelectable(true);defaultFocusHighlightEnabled=false
            setLineSpacing(dp(3).toFloat(),1f)
        }
        val body=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL;setPadding(dp(20),dp(8),dp(20),dp(16))
            if(row!=null) {
                fun heading(title:String)=text(title,14,Loft.INK).apply {
                    setAccessibilityHeading(true);setTypeface(typeface,android.graphics.Typeface.BOLD)
                }
                addView(heading("Действие"),space(0,4))
                val status=if(row.ruleId!=null&&!row.enabled)"\nПравило выключено" else ""
                addView(text(SubscriptionRoutingPresentation.targetLabel(row.target)+status,14,Loft.INK),space(0,16))
                addView(heading("Условия совпадения"),space(0,4))
                if(row.sharedConditions>1)addView(text("Это одно из ${row.sharedConditions} условий общего списка.",13,Loft.MUTED),space(0,8))
            }
            addView(value)
        }
        val scroll=routeDialogScroll(this,body)
        val paged=pages.size>1
        val dialog=ThemedDialogBuilder(this,centeredWrap=true,outlineActions=true)
            .setTitle(if(paged)"$title · 1/${pages.size}" else title).setView(scroll).setNegativeButton("Закрыть",null)
            .apply {if(paged){setNeutralButton("Назад",null);setPositiveButton("Далее",null)}}.create()
        fun refresh() {
            value.text=pages[index];scroll.scrollTo(0,0)
            dialog.setTitle(if(pages.size==1)title else "$title · ${index+1}/${pages.size}")
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled=index>0
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled=index<pages.lastIndex
        }
        if(paged)dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {if(index>0){index--;refresh()}}
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {if(index<pages.lastIndex){index++;refresh()}}
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled=false
        }
        dialog.show()
    }
}
