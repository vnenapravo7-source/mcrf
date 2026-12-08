package org.mcrf.client

import android.app.AlertDialog
import android.content.Context
import android.view.*
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.function.Consumer
import org.mcrf.client.MainActivity.Operation

internal object AnubisRouteAccess {
    fun allowed(context:Context,features:Set<UsageFeatures.Feature> = UsageFeatures.decode(
        context.getSharedPreferences("MainActivity",Context.MODE_PRIVATE).getString(UsageFeatures.KEY,null)
    )) = !TvUi.enabled(context)&&UsageFeatures.usesVpn(features)
}

class RoutingPage @JvmOverloads constructor(private val activity: MainActivity, private val store: RoutingStore, private val features:Set<UsageFeatures.Feature> = UsageFeaturesUi.selected(activity), private val openWarp: (() -> Unit)? = null, private val draftSaved:((JSONObject)->Unit)?=null) {
    private val counts=mutableMapOf<String,Int>()
    private val pageMode=ExperienceModeStore(activity).load()
    private var content:LinearLayout?=null
    private var renderedGroup=""
    private var renderedBound=false
    private var editPending=false
    private var rulesReady=false
    private fun change(operation:Operation,after:()->Unit={},failed:((Exception)->Unit)?=null,redraw:Boolean=true) {
        if(editPending||activity.working()) {
            failed?.invoke(IllegalArgumentException("Дождитесь завершения текущей операции и повторите сохранение."));return
        }
        editPending=true
        loader.execute {
            val generation=store.generation()
            try {
                val message=synchronized(store){
                    val before=if(draftSaved==null&&McrfVpnService.hasActiveSession())
                        RoutingAppPolicies.systemScope(store.snapshot()).direct else null
                    operation.run().also {
                        if(before!=null&&before!=RoutingAppPolicies.systemScope(store.snapshot()).direct)requestActiveReload()
                    }
                }
                activity.runOnUiThread {
                    editPending=false
                    if(!activity.isDestroyed&&!activity.isFinishing){after();if(redraw)activity.render();if(message.isNotBlank())activity.toast(message)}
                }
            }catch(error:Exception){activity.runOnUiThread {
                editPending=false
                if(!activity.isDestroyed&&!activity.isFinishing)if(error is PresetAssets.DownloadRequired) {
                    activity.offerPresetDownload(error,cancelled={failed?.invoke(IllegalArgumentException("Загрузка списков отменена."))}) {
                        if(store.generation()==generation)change(operation,after,failed,redraw)
                        else {
                            val message="Списки загружены. Маршруты изменились, повтори действие."
                            if(failed!=null)failed(IllegalArgumentException(message))else activity.toast(message)
                        }
                    }
                } else if(failed!=null)failed(error)else activity.alert("Маршруты",when(error){
                    is IllegalArgumentException->error.message.orEmpty()
                    is org.json.JSONException->"Некорректные данные правила. Проверьте поля; черновик сохранён в открытом окне."
                    is java.io.IOException->"Не удалось записать маршруты на устройство. Проверьте свободное место."
                    else->"Не удалось сохранить правило (${error.javaClass.simpleName}). Черновик оставлен открытым."
                })
            }}
        }
    }
    private val toggles=mutableMapOf<String,(Boolean)->Unit>()
    private fun updateLocal(next:JSONObject,revision:String) {
        renderedBound=RoutingConnectionBinding.enabled(next)
        val rules=next.getJSONArray("rules")
        repeat(rules.length()){i->val rule=rules.getJSONObject(i);toggles[rule.getString("id")]?.invoke(rule.optBoolean("enabled",true))}
        val root=content?:return
        RoutingConflictUi.highlight(root,null)
        if(store.presentationRevision()==revision) {
            store.presentationCache.put(revision,RoutingPresentation(next,counts.toMap()))
            activity.routingScreenCache.put(store,revision,Loft.dark,root)
        }
    }
    private fun save(state:JSONObject) {
        require(ExperienceModeStore(activity).load()==pageMode){"Режим интерфейса изменился. Открой маршруты заново."}
        if(draftSaved!=null)draftSaved.invoke(state)else store.save(state)
    }
    private fun editSaved(revision:String,generation:String,edit:(JSONObject)->Unit) {
        require(ExperienceModeStore(activity).load()==pageMode){"Режим интерфейса изменился. Открой маршруты заново."}
        if(draftSaved!=null) {
            require(store.presentationRevision()==revision&&store.generation()==generation){"Маршруты изменились. Открой редактор заново."}
            val next=store.snapshot();edit(next);save(next)
        } else store.editAtRevision(revision,generation,edit)
    }
    private fun requestActiveReload() {
        // Persist first, then rebuild the active session with the new rule state.
        // Never START a disconnected tunnel as a side effect of editing routes.
        activity.runOnUiThread {
            if(!activity.isFinishing&&!activity.isDestroyed)McrfVpnService.reloadActiveRoutes(activity)
        }
    }
    fun build(page:LinearLayout) {
        if(ExperienceModeStore(activity).load()==ExperienceMode.SIMPLE) {
            addAppRouteActions(page)
            SimpleRoutingUi.build(activity,page,store,::save,::chooseGlobalApps)
            val state = store.snapshot()
            renderedGroup = RoutingGroups.active(state)
            renderedBound = RoutingConnectionBinding.enabled(state)
            val servers by lazy(LazyThreadSafetyMode.NONE) {activity.catalogue.entries()}
            if(draftSaved==null&&UsageFeaturesUi.advancedRouting(activity))page.addView(activity.card().apply {addView(defaultExit(state,servers))},activity.space(0,12))
            if (!RoutingGroups.isImported(renderedGroup)) {
                val rules = state.getJSONArray("rules")
                for (index in 0 until rules.length()) {
                    val rule = rules.getJSONObject(index)
                    if (AppDestinationTimeout.selected(rule)) {
                        counts[rule.getString("id")] = RouteRules.parse(rule.getString("text")).values.sumOf { it.size } +
                            PresetRules.ids(rule).size
                        addRule(page, rule, index, rules.length())
                    }
                }
            }
            if(draftSaved==null)SubscriptionRoutingUi.add(activity,page,servers)
            return
        }
        val revision=store.presentationRevision()
        activity.routingScreenCache.get(store,revision,Loft.dark)?.let {cached->
            (cached.parent as? ViewGroup)?.removeView(cached)
            RoutingConflictUi.highlight(cached,store.conflicts?.takeIf {it.first==revision}?.second)
            page.addView(cached)
            if(draftSaved==null)SubscriptionRoutingUi.refresh(activity,cached)
            return
        }
        val body=LinearLayout(activity).apply {orientation=LinearLayout.VERTICAL;tag="routing-content"}
        page.addView(body)
        buildContent(body)
    }
    private fun anubisEntry()=with(activity) {
        button("Anubis",false).apply {
            tag="routing-anubis"
            contentDescription="Anubis. Правила запуска и заморозка приложений"
            setOnClickListener {navigate(ClientSettingsNavigation.ANUBIS)}
        }
    }
    private fun buildContent(page:LinearLayout) {
        val expected=store.presentationRevision()
        store.presentationCache.get(expected)?.let {cached->
            counts.putAll(cached.counts);render(page,cached.state,expected);return
        }
        val loading=routingNote("Загрузка маршрутов…")
        page.addView(loading)
        loader.execute {
            try {
                val (revision,state)=store.presentationSnapshot()
                val catalogue=PresetAssets.catalogue(activity).associateBy {it.id}
                val computed=mutableMapOf<String,Int>();val rules=state.getJSONArray("rules")
                repeat(rules.length()){i->val rule=rules.getJSONObject(i)
                    computed[rule.getString("id")]=rule.optJSONObject("nativeMatch")?.let(RemoteRoutingImports::recordCount)
                        ?: (RouteRules.parse(rule.getString("text")).values.sumOf {it.size}+PresetRules.ids(rule).sumOf {catalogue[it]?.records?:0})
                }
                val presentation=RoutingPresentation(state,computed.toMap())
                activity.runOnUiThread {
                    if(store.presentationRevision()!=revision){
                        if(page.isAttachedToWindow&&!activity.isDestroyed){page.removeView(loading);buildContent(page)}
                    }else{
                        store.presentationCache.put(revision,presentation)
                        if(page.isAttachedToWindow&&!activity.isDestroyed){counts.putAll(computed);page.removeView(loading);render(page,state,revision)}
                    }
                }
            } catch(_:Exception) {
                activity.runOnUiThread {if(page.isAttachedToWindow&&!activity.isDestroyed)loading.text="Не удалось прочитать маршруты. Сохранённые данные не изменены."}
            }
        }
    }
    private fun render(page: LinearLayout,state:JSONObject,revision:String) = with(activity) {
        try {
            rulesReady=false
            content=page;renderedGroup=RoutingGroups.active(state);renderedBound=RoutingConnectionBinding.enabled(state);toggles.clear()
            if(UsageFeaturesUi.advancedRouting(activity))page.addView(card().apply {
                tag="routing-group-binding-card"
                if(dashboardLayout())background=DashboardUi.cardSurface(activity)
                addView(text("Группа маршрутов",if(dashboardLayout())16 else 12,if(dashboardLayout())Loft.INK else Loft.MUTED),space(0,8))
                addView(RoutingGroupsUi.row(this@with,state),space(0,8))
                addView(RoutingConnectionBindingUi.row(this@with,store,state,::updateLocal))
            },space(0,20))
            val servers by lazy(LazyThreadSafetyMode.NONE) {catalogue.entries()}
            val defaults = card().apply {if(dashboardLayout())background=DashboardUi.cardSurface(activity)}; val target = CarrierOption(this,TARGET_LABELS.map {CarrierOption.Value(it,"")},TARGETS.indexOf(state.getString("defaultTarget")),{})
            defaults.tag="routing-default-traffic"
            val compactPolicies=routePaneWidthDp()<372
            val stackControls=stackRouteControls()
            target.describe("Остальной трафик","Выход для соединений, не совпавших ни с одним правилом активной группы. Изменения применяются при следующем подключении.",wrap=compactPolicies&&!largeRouteText())
            target.routeChoices(compact=compactPolicies&&!stackControls,stacked=stackControls)
            defaults.addView(target)
            target.onSelectionChanged = { index -> val chosen = TARGETS[index]
                try { if (chosen != state.getString("defaultTarget")) run(Operation { val candidate = store.snapshot(); candidate.put("defaultTarget", chosen); save(candidate);state.put("defaultTarget",chosen); "Маршрут остального трафика сохранён" }, false) }
                catch (_: Exception) { }
            }
            val exclusions=card().apply {
                if(dashboardLayout())background=DashboardUi.cardSurface(activity)
                tag="global-app-policies";addView(text("Приложения",16,Loft.INK));addView(text("Глобальный приоритет над правилами сайтов",12,Loft.MUTED),space(6,12))}
            val policies=LinearLayout(this).apply {
                isBaselineAligned=false;gravity=Gravity.CENTER_VERTICAL
                orientation=if(stackControls)LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            }
            fun policyLayout(gapAfter:Boolean=false)=if(stackControls)space(0,0)
                else LinearLayout.LayoutParams(0,dp(48),1f).apply {if(gapAfter)marginEnd=dp(8)}
            fun policyButton(label:String,count:Int,description:String,action:()->Unit):View {
                val control=button(if(stackControls)"$label · ${CompactUi.count(count)}" else label,false).apply {
                    textSize=12f;maxLines=if(stackControls)Int.MAX_VALUE else 1;gravity=Gravity.CENTER
                    if(stackControls)ellipsize=null
                    setPadding(dp(4),0,dp(4),0);contentDescription="$description · $count";setOnClickListener {action()}
                    RouteChoiceUi.style(this@with,this)
                    if(!stackControls){
                        includeFontPadding=false
                        setAutoSizeTextTypeUniformWithConfiguration(10,12,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                    }
                }
                return if(stackControls)control else RouteChoiceUi.policyBadge(this@with,control,count,stackCount=compactPolicies)
            }
            policies.addView(policyButton("Напрямую",state.getJSONArray("excludedApps").length(),"Приложения только напрямую"){chooseGlobalApps("excludedApps")},policyLayout(gapAfter=true))
            val vpnLabel="VPN"
            policies.addView(policyButton(vpnLabel,state.optJSONArray("vpnApps")?.length()?:0,"Приложения только в VPN"){chooseGlobalApps("vpnApps")},policyLayout(gapAfter=true))
            if(UsageFeatures.usesVpn(features))policies.addView(policyButton("RU-app",RoutingDefaultsRussianAppsPolicy.selected(state).size,"RU-app — напрямую") {RoutingDefaultsRussianAppsUi.show(this@with,store)}.apply {tag="routing-ru-app"},policyLayout())
            val vpnFeatures=UsageFeatures.usesVpn(features)
            val savedPolicies=state.getJSONArray("excludedApps").length()>0||(state.optJSONArray("vpnApps")?.length()?:0)>0||state.optString("appMode","all")=="include"
            exclusions.addView(policies)
            if(vpnFeatures&&state.optString("appMode")=="include"&&ClientPrimarySelection.selected(this)==ClientXrayPrimaryIdentity.KIND)
                exclusions.addView(text("Xray подключает выбранные приложения. MCRF также использует VPN для проверки трафика.",12,Loft.INK),space(8,4))
            addAppRouteActions(exclusions,inside=true)
            if(!vpnFeatures&&savedPolicies){
                exclusions.addView(text("Сохранены политики приложений для VPN. Для прокси они не подходят; можно вернуть VPN через «Скрыть разделы» или явно убрать только эти глобальные политики. Маршруты останутся.",12,Loft.MUTED),space(8,8))
                exclusions.addView(button("Убрать политики приложений",false).apply {DropdownStyle.apply(this@with,this);tag="clear-global-app-policies";setOnClickListener {
                    val generation=store.snapshotWithGeneration().second
                    RoutingAppPoliciesUi.confirm(this@with){run(Operation {
                            store.editInGeneration(generation,RoutingAppPolicies::clearGlobal)
                            requestActiveReload()
                            "Глобальные политики приложений убраны"
                        })}
                }},space(0,8))
            }
            if(UsageFeatures.showGlobalAppPolicies(features,savedPolicies))page.addView(exclusions,space(0,20))
            else addAppRouteActions(page)
            if(draftSaved==null&&UsageFeaturesUi.advancedRouting(activity)){
                divider(defaults,8,8)
                defaults.addView(defaultExit(state,servers))
            }
            page.addView(defaults, space(0, 20))
            val rules = state.getJSONArray("rules")
            page.addView(LinearLayout(this).apply {gravity=Gravity.CENTER_VERTICAL;tag="rules-heading"
                orientation=if(stackControls)LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                setPaddingRelative(dp(12),dp(4),dp(4),dp(4))
                background=Loft.buttonBackground(activity)
                addView(LinearLayout(this@with).apply {
                    orientation=LinearLayout.VERTICAL
                    addView(text("Правила · ${rules.length()}",18,Loft.INK).apply {isAccessibilityHeading=true})
                    addView(text("Приоритет верхних",12,Loft.INK).apply {
                        tag="routing-rule-order"
                        if(!stackControls){maxLines=1;setAutoSizeTextTypeUniformWithConfiguration(9,12,1,android.util.TypedValue.COMPLEX_UNIT_SP)}
                    },space(4,0))
                },if(stackControls)space(0,0) else LinearLayout.LayoutParams(0,-2,1f))
                val actions=if(stackControls)LinearLayout(this@with).apply {
                    orientation=LinearLayout.HORIZONTAL;gravity=Gravity.END
                }.also {addView(it,space(0,0))}else this
                actions.addView(iconButton("routes","Проверить конфликты правил").apply {tag="routing-conflict-check";setOnClickListener {RoutingConflictUi.show(this@with,store,::updateLocal)}},LinearLayout.LayoutParams(dp(48),dp(48)).apply {marginEnd=dp(8)})
                actions.addView(iconButton("add","Добавить список").apply {setOnClickListener {edit(null)}},LinearLayout.LayoutParams(dp(48),dp(48)))
                actions.addView(button("",false).apply {
                    tag="routing-temporary-rules"
                    contentDescription="Временные правила";setPadding(dp(13),0,0,0)
                    background=android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Loft.ripple()),flat(android.graphics.Color.TRANSPARENT,14,0),flat(android.graphics.Color.WHITE,14,0))
                    setCompoundDrawablesRelativeWithIntrinsicBounds(TemporaryRuleIcon(Loft.MUTED,resources.displayMetrics.density),null,null,null)
                    setOnClickListener {TemporaryRulesUi.show(this@with,store)}
                },LinearLayout.LayoutParams(dp(48),dp(48)).apply {marginStart=dp(4)})
            },space(0,8))
            if(draftSaved==null)SubscriptionRoutingUi.add(activity,page,servers)
            if (draftSaved!=null||!RoutingGroups.isImported(renderedGroup)) {
                if (rules.length() == 0) page.addView(card().apply { addView(text("Правил пока нет", 18, Loft.INK)); addView(text("Добавь домены, IP-подсети или приложения и выбери, куда направлять их трафик.", 13, Loft.MUTED), space(8, 0)) }, space(0, 16))
                if(rules.length()>24&&page.isAttachedToWindow) {
                    var next=0
                    fun appendBatch() {
                        if(!page.isAttachedToWindow||content!==page||activity.isDestroyed)return
                        val end=minOf(next+8,rules.length())
                        while(next<end) {
                            addRule(page,rules.getJSONObject(next),next,rules.length())
                            next++
                        }
                        if(next<rules.length())page.postOnAnimation {appendBatch()}
                        else finishRules(page,revision)
                    }
                    appendBatch()
                    return@with
                }
                repeat(rules.length()) { addRule(page, rules.getJSONObject(it), it, rules.length()) }
            } else {
                repeat(rules.length()) { index ->
                    val rule = rules.getJSONObject(index)
                    if (AppDestinationTimeout.selected(rule)) addRule(page, rule, index, rules.length())
                }
            }
            finishRules(page,revision)
        } catch (_: Exception) { page.addView(routingNote("Не удалось прочитать маршрутизацию. Исходные настройки не изменены.")) }
    }
    private fun finishRules(page:LinearLayout,revision:String) {
        rulesReady=true
        RoutingConflictUi.highlight(page,store.conflicts?.takeIf {it.first==revision}?.second)
        if(store.presentationRevision()==revision)activity.routingScreenCache.put(store,revision,Loft.dark,page)
    }

    private fun routingNote(message:String)=with(activity) {
        text(message,13,Loft.INK).apply {
            setPaddingRelative(dp(12),dp(10),dp(12),dp(10))
            background=readableBackground()
        }
    }
    private fun readableBackground()=android.graphics.drawable.GradientDrawable().apply {
        setColor(Loft.dialogSurface())
        cornerRadius=activity.dp(16).toFloat()
        setStroke(activity.dp(1),Loft.LINE)
    }
    private fun largeRouteText()=activity.resources.configuration.fontScale>=1.3f

    private fun stackRouteControls()=routePaneWidthDp()<372&&largeRouteText()

    private fun routePaneWidthDp():Int = with(activity) {
        val width=contentWidthDp()
        if(dashboardLayout()&&ExpressiveBackdrop.wide(width))width/2 else width
    }

    private fun addAppRouteActions(parent:LinearLayout,inside:Boolean=false) = with(activity) {
        if(!UsageFeaturesUi.advancedRouting(activity))return@with
        val compact=inside&&routePaneWidthDp()<372
        val stacked=stackRouteControls()
        val row=LinearLayout(this).apply {
            tag="routing-special-actions";isBaselineAligned=false
            orientation=if(stacked)LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        }
        fun actionLayout(second:Boolean=false)=if(stacked)space(if(second)8 else 0,0)
            else LinearLayout.LayoutParams(0,-2,1f).apply {if(second)marginStart=dp(8)}
        val timeout=button(if(compact&&!stacked)"Подмена ответов\nдля ru-app" else AppDestinationTimeout.LABEL,false).apply {
            tag="routing-add-timeout";minWidth=0;minimumWidth=0;minimumHeight=dp(56)
            maxLines=Int.MAX_VALUE;ellipsize=null
            setPaddingRelative(dp(8),dp(4),dp(8),dp(4))
            contentDescription=AppDestinationTimeout.LABEL
            if(compact&&!stacked)textSize=12f
            setOnClickListener {edit(null,addTimeout=true)}
        }
        row.addView(timeout,actionLayout())
        if(draftSaved==null&&AnubisRouteAccess.allowed(this,features))
            row.addView(anubisEntry().apply {minimumHeight=dp(56)},actionLayout(second=true))
        parent.addView(row,if(inside)space(8,0)else space(0,12))
    }

    private fun defaultExit(state:JSONObject,servers:List<ServerImport.Server>):CarrierOption = with(activity) {
        val revision=store.presentationRevision()
        val generation=store.generation()
        val currentId=RouteServerPlan.defaultExitId(state)
        val entryId=prefs.getString("selected","").orEmpty()
        val primary=ClientPrimarySelection.selected(this)
        val entry=servers.singleOrNull {it.id==entryId}
        val wgInput=entry?.endpoint!=null&&WgAddonPolicy.isWireGuard(entry.protocol)
        val bsInput=entry?.carrier?.let {BsNativeContract.routerTransport(this,it,false)}==true
        val standaloneInput=primary==null&&entry!=null&&StandaloneOptionalRouter.hint(this,entry)
        val nativeExit=primary=="steer"||primary!="singbox"&&(wgInput||bsInput||standaloneInput)
        val xray=primary==ClientXrayPrimaryIdentity.KIND&&!wgInput&&!bsInput
        val xrayProtocols=if(xray)ClientXrayPrimaryRuntime.chainProtocolsHint(this) else emptySet()
        fun xrayChainPeer(server:ServerImport.Server)=server.outbound?.optString("type") in xrayProtocols&&
            RouteServerPlan.xrayPrimaryChainEligible(server)
        val xrayEntry=xray&&entry!=null&&xrayChainPeer(entry)
        val advancedDns=AdvancedDnsConfig.value(state)
        val xrayFakeIp=xray&&advancedDns.optBoolean("enabled")&&advancedDns.optBoolean("fakeIp")
        val xrayWgExit=xrayEntry&&entry?.outbound?.optString("type")=="vless"&&
            !xrayFakeIp&&ClientXrayPrimaryRuntime.wireGuardExitHint(this)
        val xrayAwgExit=xrayEntry&&entry?.outbound?.optString("type")=="vless"&&
            !xrayFakeIp&&ClientXrayPrimaryRuntime.awgExitHint(this)
        val packetExitAllowed=entry!=null&&(primary=="singbox"&&(wgInput||RouteServerPlan.singBoxWireGuardEntryEligible(entry))||
            (wgInput||bsInput&&entry.protocol in SwgProfile.TYPES||primary=="steer"&&SteerDefaultExitPlan.supportsPacketExitEntry(entry)||
                standaloneInput)&&WgAddonPolicy.flowHint(this))
        val choices=servers.asSequence().filter {it.id!=entryId}.filter {
            val packetExit=RouteServerPlan.wireGuardExitEligible(it)
            when {
                xray->entry!=null&&NativeDefaultExit.distinctPeers(entry,it)&&(xrayEntry&&xrayChainPeer(it)||
                    (xrayWgExit&&RouteServerPlan.xrayPrimaryWireGuardExitEligible(it)||
                        xrayAwgExit&&ClientXrayPrimaryRuntime.awgExitEligible(it))&&
                        (it.port!=443||entry.outbound?.optString("flow")!="xtls-rprx-vision"))
                packetExit->packetExitAllowed&&runCatching {NativeDefaultExit.wireGuardExitDial(it,entry)}.isSuccess
                nativeExit->runCatching {NativeDefaultExit.preflight(it,entry)}.isSuccess
                else->RouteServerPlan.singBoxDefaultExitEligible(entry,it)
            }
        }.distinctBy {it.id}
            .sortedBy {it.name.lowercase(java.util.Locale.ROOT)}
            .toList()
        val unavailable=currentId!=null&&choices.none {it.id==currentId}
        val labels=listOf("Сервер входа")+choices.map {it.name}+
            if(unavailable)listOf("Недоступен с текущим подключением")else emptyList()
        val initial=if(unavailable)labels.lastIndex else choices.indexOfFirst {it.id==currentId}+1
        CarrierOption(this,labels.map {CarrierOption.Value(it,"")},initial,{}).apply {
            tag="routing-default-exit-choice"
            val hint="Трафик VPN проходит через выбранное подключение и выходит в интернет с этого сервера. Прямые правила сохраняются. Список зависит от текущего подключения и движка. Для выхода WG/AWG нужен совместимый модуль и вход с поддержкой UDP."
            val xrayHint=when {
                xrayFakeIp->" Для выхода WireGuard в Xray требуется отключить FakeIP."
                xrayWgExit->" С выходом WireGuard локальный прокси Xray принимает только числовые IP-адреса."
                else->""
            }
            val compact=routePaneWidthDp()<(if(largeRouteText())372 else 300)
            describe("Сервер выхода",hint+xrayHint,wrap=compact&&!largeRouteText())
            val stacked=stackRouteControls()
            routeChoices(compact=compact&&!stacked,alignMenuToRow=true,stacked=stacked)
            fun rollback(){
                val listener=onSelectionChanged
                onSelectionChanged=null
                setSelection(initial)
                onSelectionChanged=listener
            }
            onSelectionChanged=select@{index->
                if(index==initial)return@select
                val id=choices.getOrNull(index-1)?.id
                if(index>0&&id==null||id!=null&&id==prefs.getString("selected","")){
                    rollback()
                    toast("Выберите доступный сервер, отличный от сервера входа.")
                    return@select
                }
                change(Operation {
                    editSaved(revision,generation) {settings->
                        if(id==null)settings.remove(RouteServerPlan.DEFAULT_EXIT)
                        else settings.put(RouteServerPlan.DEFAULT_EXIT,id)
                    }
                    "Сервер выхода сохранён. Применится при следующем подключении."
                },failed={error->rollback();toast(error.message?:"Не удалось сохранить сервер выхода.")})
            }
        }
    }

    private fun addRule(page: LinearLayout, rule: JSONObject, index: Int, count: Int) = with(activity) {
        val id = rule.getString("id")
        val card = card().apply {
            tag="routing-rule:$id"
            if(dashboardLayout())background=DashboardUi.cardSurface(activity,20)
        }
        val group=renderedGroup
        val title=rule.getString("name")
        val records=counts[id]?:0
        val handle=text("$title · $records",14,Loft.INK).apply {
            maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
            tag="routing-drag:$id"
        }
        card.addView(handle)
        val startMove=View.OnLongClickListener {
            if(editPending||working())false else {
                val drag=RuleDrag(page,id,group,store.presentationRevision(),store.generation())
                card.startDragAndDrop(null,View.DragShadowBuilder(card),drag,0)
            }
        }
        if(count>1){
            card.setOnLongClickListener(startMove)
            handle.setOnLongClickListener(startMove)
        }
        if(count>1)card.setOnDragListener {view,event->
            val drag=event.localState as? RuleDrag
            if(drag==null||drag.page!==page||drag.group!=group)return@setOnDragListener false
            when(event.action){
                DragEvent.ACTION_DRAG_ENTERED->if(drag.id!=id)view.alpha=.72f
                DragEvent.ACTION_DRAG_EXITED,DragEvent.ACTION_DRAG_ENDED->view.alpha=1f
                DragEvent.ACTION_DROP->if(drag.id!=id)dropRule(drag,id,event.y>=view.height/2f)
            }
            true
        }
        val enabled = Switch(this).apply {
            contentDescription="Правило $title";tune(this);minHeight=dp(48)
            isChecked=rule.optBoolean("enabled",true);tag="routing-enabled:$id"
        }
        val target = TARGETS.indexOf(rule.optString("target", "proxy")).coerceAtLeast(0); val mode = MODES.indexOf(rule.optString("mode", "any")).coerceAtLeast(0)
        val summary=text("",12,Loft.MUTED).apply {
            tag="routing-drag-body:$id"
            maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END
        }
        fun showSummary() {
            val base=if(AppDestinationTimeout.selected(rule)) "${AppDestinationTimeout.LABEL} · назначения выбранных приложений"
                else if(RouteRules.countryPreset(rule)) "Сайты и IP РФ — напрямую"
                else if(rule.has("nativeMatch")) "${TARGET_LABELS[target]} · точное условие"
                else "${TARGET_LABELS[target]} · ${MODE_LABELS[mode]}${if(rule.optBoolean("invert")) " · кроме указанных" else ""}"
            summary.text=buildString {
                append(base)
                rule.optJSONObject("dns")?.let {append(" · DNS ${it.getString("provider")} / ${it.getString("protocol")}")}
                if(!renderedBound&&RouteServerPlan.ids(rule).isNotEmpty())
                    append(if(rule.optBoolean(RouteServerPlan.VIA_CURRENT))" · Через текущий VPN" else " · Сервер маршрута")
            }
        }
        showSummary()
        val actions=LinearLayout(this).apply {gravity=Gravity.CENTER_VERTICAL;isBaselineAligned=false}
        actions.addView(summary,LinearLayout.LayoutParams(0,-2,1f))
        if(count>1)summary.setOnLongClickListener(startMove)
        var suppress = false
        toggles[id]={checked->suppress=true;enabled.isChecked=checked;rule.put("enabled",checked);showSummary();suppress=false}
        enabled.setOnCheckedChangeListener { _, value ->
            if (!suppress) { if (working()) { suppress = true; enabled.isChecked = !value; suppress = false }
                else {
                    var scopeChanged=false
                    RoutingUiMutation.submit(this@with,store,enabled,{candidate->
                        require(RoutingGroups.active(candidate)==group){"Группа изменилась. Открой маршруты заново."}
                        val before=if(draftSaved==null&&McrfVpnService.hasActiveSession())
                            RoutingAppPolicies.systemScope(candidate).direct else null
                        find(candidate,id).put("enabled",value)
                        scopeChanged=before!=null&&before!=RoutingAppPolicies.systemScope(candidate).direct
                    },{next,savedRevision->
                        updateLocal(next,savedRevision)
                        if(scopeChanged)requestActiveReload()
                    }, {suppress=true;enabled.isChecked=!value;suppress=false})
                }
            }
        }
        actions.addView(iconButton("edit","Изменить маршрут $title").apply {setOnClickListener {edit(rule)}},LinearLayout.LayoutParams(dp(48),dp(48)))
        actions.addView(iconButton("more","Действия маршрута $title").apply {setOnClickListener {anchor->
            val siblings=(0 until page.childCount).map(page::getChildAt)
                .filter {(it.tag as? String)?.startsWith("routing-rule:")==true}
            val position=siblings.indexOf(card)
            val commands=buildList {
                if(position>0)add("Поднять" to -1)
                if(position in 0 until siblings.lastIndex)add("Опустить" to 1)
                add("Удалить" to 0)
            }
            DropdownPopup.show(this@with,anchor,title,commands.map {DropdownPopup.Item(it.first,selectable=false)},-1){which->
                val direction=commands[which].second
                if(direction!=0)move(id,direction)
                else ThemedDialogBuilder(this@with).setTitle("Удалить список?").setMessage(title).setNegativeButton("Отмена",null)
                    .setPositiveButton("Удалить") { _, _ -> change(Operation { val candidate = store.snapshot();require(RoutingGroups.active(candidate)==group){"Группа изменилась. Повторите удаление в нужной группе."};val removed = find(candidate,id)
                        val rules = candidate.getJSONArray("rules")
                        val remaining = JSONArray()
                        repeat(rules.length()) { if (rules.getJSONObject(it).getString("id") != id) remaining.put(rules.getJSONObject(it)) }
                        candidate.put("rules", remaining)
                        save(candidate)
                        val removedProtection = removed.optBoolean("enabled", true) &&
                            (RouteRules.countryPreset(removed) || id == RoutingDefaultsRussianAppsPolicy.RULE_ID ||
                                id == RoutingDefaultsRussianAppsPolicy.INVITE_RULE_ID ||
                                remaining.length() == 0 && removed.optString("target") in setOf("direct", "block"))
                        if (draftSaved == null && removedProtection && candidate.optString("defaultTarget") == "proxy" &&
                            McrfVpnService.ownsSystemTunnel()) {
                            RuAppTunnelNotice.routeRemoved(activity)
                        }
                        "Список удалён" }) }.show()
            }
        }},LinearLayout.LayoutParams(dp(48),dp(48)))
        actions.addView(enabled,LinearLayout.LayoutParams(dp(48),dp(48)))
        card.addView(actions)
        card.addView(text("",12,Loft.MUTED).apply {tag="routing-conflict:$id";visibility=View.GONE},space(0,4))
        page.addView(card,space(0,8))
    }
    private data class RuleDrag(val page:LinearLayout,val id:String,val group:String,val revision:String,val generation:String)

    private fun dropRule(drag:RuleDrag,target:String,after:Boolean) {
        var saved:Pair<String,JSONObject>?=null
        change(Operation {
            editSaved(drag.revision,drag.generation) {state->
                require(RoutingGroups.active(state)==drag.group) {"Группа изменилась. Повторите перестановку."}
                val rules=state.getJSONArray("rules")
                val ordered=(0 until rules.length()).map(rules::getJSONObject).toMutableList()
                val from=ordered.indexOfFirst {it.getString("id")==drag.id}
                require(from>=0) {"Перетаскиваемое правило уже удалено."}
                val moved=ordered.removeAt(from)
                val index=ordered.indexOfFirst {it.getString("id")==target}
                require(index>=0) {"Целевое правило уже удалено."}
                ordered.add(index+if(after)1 else 0,moved)
                state.put("rules",JSONArray(ordered))
            }
            saved=store.presentationSnapshot()
            ""
        },after={
            val page=drag.page
            val source=page.findViewWithTag<View>("routing-rule:${drag.id}")
            val destination=page.findViewWithTag<View>("routing-rule:$target")
            if(page.isAttachedToWindow&&source!=null&&source.parent===page&&destination?.parent===page) {
                val row=source
                page.removeView(row)
                page.addView(row,page.indexOfChild(destination)+if(after)1 else 0)
                val (revision,state)=requireNotNull(saved)
                if(store.presentationRevision()==revision) {
                    store.presentationCache.put(revision,RoutingPresentation(state,counts.toMap()))
                    if(rulesReady)finishRules(page,revision)
                }
            }
        },redraw=false)
    }

    private fun move(id: String, direction: Int) = change(Operation {
        val state = store.snapshot(); val rules = state.getJSONArray("rules")
        require(RoutingGroups.active(state)==renderedGroup){"Группа изменилась. Откройте её заново перед перестановкой."}
        val index = (0 until rules.length()).firstOrNull { rules.getJSONObject(it).getString("id") == id } ?: return@Operation "Порядок не изменён"
        if (index + direction !in 0 until rules.length()) return@Operation "Порядок не изменён"
        val other = rules.getJSONObject(index + direction); rules.put(index + direction, rules.getJSONObject(index)); rules.put(index, other); save(state); "Порядок сохранён"
    })
    @JvmOverloads fun edit(original: JSONObject?, addTimeout: Boolean = false): AlertDialog? = RouteRuleUi(activity,object:RouteRuleUi.Session {
        override val scope=RouteRuleUi.Scope.LIVE
        override fun snapshot()=store.snapshot()
        override fun revision()=store.presentationRevision()
        override fun generation()=store.generation()
        override fun editable(rule:JSONObject)=if(draftSaved!=null)TextGeoRules.editable(rule)else store.editable(rule)
        override fun commit(revision:String,generation:String,edit:(JSONObject)->Unit,saved:()->Unit,failed:(Exception)->Unit) {
            change(Operation {editSaved(revision,generation,edit);"Список сохранён"},saved,failed)
        }
    },features).edit(original, addTimeout = addTimeout)
    private fun chooseGlobalApps(field: String) {
        val generation=store.generation()
        AppPicker.showLoading(activity,
        if(field=="vpnApps")"Только VPN"else"Только напрямую",
        java.util.function.Supplier {
            store.snapshot().optJSONArray(field)?.let {list->(0 until list.length()).map {list.getString(it)}.toSet()}.orEmpty()
        },Consumer { chosen -> activity.run(Operation {
            require(store.generation()==generation){"Данные или режим изменились. Открой выбор приложений заново."}
            val state = store.snapshot(); state.put(field, JSONArray(chosen)); val opposite = if (field == "vpnApps") "excludedApps" else "vpnApps"
            val old = state.optJSONArray(opposite); val remaining = JSONArray(); if (old != null) repeat(old.length()) { if (old.getString(it) !in chosen) remaining.put(old.getString(it)) }
            state.put(opposite, remaining); save(state)
            if(draftSaved==null)requestActiveReload()
            "Политика приложений сохранена"
        }) })
    }
    private fun find(state: JSONObject, id: String): JSONObject { val rules = state.getJSONArray("rules"); return (0 until rules.length()).map { rules.getJSONObject(it) }.firstOrNull { it.getString("id") == id } ?: throw IllegalArgumentException("Список уже удалён.") }
    companion object {
        /** Shared by both route pages, outside the cached rules content. */
        fun sections(activity:MainActivity,current:String,open:(String)->Unit):LinearLayout=with(activity) {
            LinearLayout(this).apply {
                tag="routes-sections";gravity=Gravity.CENTER_VERTICAL;isBaselineAligned=false
                val narrow=contentWidthDp()<370
                fun control(destination:String,label:String,size:Int):TextView=text(label,size,if(dashboardLayout())materialHeadingColor(current==destination) else if(current==destination)Loft.INK else Loft.MUTED).apply {
                    tag=if(destination==ClientSettingsNavigation.ROUTES)"routes-section-rules"else"routes-section-schedule"
                    typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL)
                    minimumHeight=dp(48);gravity=Gravity.CENTER_VERTICAL;isSelected=current==destination
                    maxLines=1
                    if(narrow&&destination==ClientSettingsNavigation.ROUTES)maxWidth=dp(((contentWidthDp()-36)*.46f).toInt().coerceAtLeast(64))
                    setAutoSizeTextTypeUniformWithConfiguration(9,size,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                    setAccessibilityHeading(true);background=Loft.foldHeaderBackground(activity)
                    if(dashboardLayout())adaptWallpaperText(this,currentTextColor)
                    contentDescription="$label · раздел маршрутов";isFocusable=true
                    if(android.os.Build.VERSION.SDK_INT>=30)stateDescription=if(isSelected)"Выбран"else"Не выбран"
                    setOnClickListener {open(destination)}
                }
                addView(control(ClientSettingsNavigation.ROUTES,"Маршруты",if(narrow)16 else 20),
                    LinearLayout.LayoutParams(-2,dp(48)))
                addView(text("·",20,Loft.MUTED).apply {
                    gravity=Gravity.CENTER;importantForAccessibility=android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },LinearLayout.LayoutParams(dp(if(narrow)12 else 18),dp(48)))
                addView(control(ClientSettingsNavigation.SCHEDULE,"Расписание",if(narrow)16 else 20),
                    LinearLayout.LayoutParams(0,dp(48),1.1f))
            }
        }
        private val loader=java.util.concurrent.Executors.newSingleThreadExecutor {task->Thread(task,"mcrf-route-presentation").apply {isDaemon=true}}
        private val TARGETS = arrayOf("proxy", "direct", "block")
        private val TARGET_LABELS = arrayOf("VPN / прокси", "Напрямую", "Блок")
        private val MODES = arrayOf("any", "addresses", "apps", "in-apps", "except-apps")
        private val MODE_LABELS = arrayOf("Домены/IP или приложения", "Только домены/IP", "Только приложения", "Домены/IP внутри приложений", "Домены/IP кроме приложений")
    }
}
