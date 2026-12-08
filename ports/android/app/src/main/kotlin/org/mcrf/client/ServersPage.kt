package org.mcrf.client

import android.app.AlertDialog
import android.content.*
import android.content.res.ColorStateList
import android.graphics.Color
import android.text.TextUtils
import android.view.*
import android.widget.*
import org.json.JSONObject
import java.util.function.Consumer
import org.mcrf.client.MainActivity.Operation

class ServersPage @JvmOverloads constructor(private val activity: MainActivity, private val callbacks: ServerPageActions = ServerPageActions()) {
    private companion object {
        const val SORT_ORDER="serverSortOrder"
        const val SORT_BY_PING=2
    }

    private fun sortOrder(expressive:Boolean)=activity.prefs.getInt(SORT_ORDER,
        if(expressive)activity.prefs.getInt("expressiveServerSort",0)else SORT_BY_PING).coerceIn(0,SORT_BY_PING)

    private val catalogue get() = activity.catalogue
    private fun sectionEntries(whitelistOnly:Boolean)=with(activity){
        val features=UsageFeaturesUi.selected(this)
        catalogue.entries().filter {
            val sectionVisible=if(it.whitelists)UsageFeatures.whitelists(features) else UsageFeatures.visible("Главная",features)
            (if(mergedConnections())sectionVisible else ConnectionSections.belongs(it,whitelistOnly))&&UsageFeatures.connection(it,features)
        }
    }
    internal fun measureVisible(whitelistOnly:Boolean){
        val entries=sectionEntries(whitelistOnly)
        val hiddenFromSubscriptions=try {
            catalogue.materialServerGroups().asSequence()
                .filter {it.subscription?.optBoolean("hidden")==true}
                .flatMap {it.entries.asSequence()}.mapTo(hashSetOf()){it.id}
        }catch(_:Exception){
            SubscriptionGrouping.hiddenEntryIds(entries,catalogue.subscriptions())
        }
        measure(ServerVisibility.visible(entries,ServerVisibility.hidden(activity)+hiddenFromSubscriptions))
    }
    @JvmOverloads fun build(page: LinearLayout, includeControls:Boolean=true, whitelistOnly:Boolean=false,
        controlsHost:LinearLayout=page, preview:Boolean=false, scrollHint:Int=0) = with(activity) {
        val sectionEntries=sectionEntries(whitelistOnly)
        val expressive=dashboardLayout()&&controlsHost===page&&includeControls
        val individualHiddenIds=ServerVisibility.hidden(this)
        val grouping=runCatching {
            val byId=sectionEntries.associateBy {it.id}
            catalogue.materialServerGroups().map {group->
                group.copy(entries=group.entries.mapNotNull {byId[it.id]})
            }.filter {it.subscription!=null||it.entries.isNotEmpty()}
        }
        val membership=grouping.getOrElse {listOf(SubscriptionGrouping.Group(null,"Подключения",null,sectionEntries.distinctBy {it.id}))}
        val subscriptions=if(expressive)emptyList()else membership.mapNotNull{it.subscription}
        val hasSubscriptionManagerEntries=subscriptions.isNotEmpty()||runCatching {
            catalogue.materialServerGroups().any {it.id==null&&it.subscription==null&&it.entries.isNotEmpty()}
        }.getOrElse {catalogue.entries().isNotEmpty()}
        val hiddenIds=individualHiddenIds+membership.filter {it.subscription?.optBoolean("hidden")==true}.flatMap {it.entries}.map {it.id}
        val entries=ServerVisibility.visible(sectionEntries,hiddenIds)
        val classic=!orbitEnabled()&&!TvUi.enabled(this)&&!expressive
        val conceptServers=classic&&HomeUiTheme.concept!=null
        val classicFlow=if(!preview&&controlsHost!==page&&HomeUiTheme.mode(prefs).family==HomeUiTheme.Family.CLASSIC&&classic)
            ClassicServerFlow(page) else null
        val sort=sortOrder(expressive)
        val sortTitles=listOf("По порядку добавления","По названию","По пингу")
        val sortItems=sortTitles.map {DropdownPopup.Item(it)}
        fun saveSort(index:Int) {
            if(index==sort)return
            prefs.edit().putInt(SORT_ORDER,index).apply()
            render()
        }
        fun showSort(anchor:View)=DropdownPopup.show(this,anchor,"Сортировка",sortItems,sort){saveSort(it)}
        fun sortButton()=ImageButton(this).apply {
            contentDescription="Сортировка · ${sortTitles[sort]}"
            setImageResource(R.drawable.melodico_sort)
            imageTintList=ColorStateList.valueOf(Loft.MUTED)
            scaleType=ImageView.ScaleType.CENTER_INSIDE
            background=android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(Loft.ripple()),null,flat(Color.WHITE,14,0))
            tag="server-sort"
            setOnClickListener {showSort(it)}
        }
        var updateMeasureAction:(Boolean)->Unit={}
        if(conceptServers)page.addView(LinearLayout(this).apply {
            val stacked=resources.configuration.fontScale>1.3f||resources.configuration.screenWidthDp<360
            orientation=if(stacked)LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            isBaselineAligned=false;tag="concept-server-actions"
            val add=button("Добавить сервер",true).apply {
                tag="concept-server-add";minHeight=dp(48);maxLines=Int.MAX_VALUE;ellipsize=null
                setOnClickListener {serverActionsMenu(it)}
            }
            val subscriptionsButton=button("Подписки · ${subscriptions.size}",false).apply {
                tag="classic-subscriptions";minHeight=dp(48);maxLines=Int.MAX_VALUE;ellipsize=null
                if(subscriptions.any(SubscriptionRulePolicy::pending))text="Подписки · ${subscriptions.size} · обновление правил"
                setOnClickListener(::showSubscriptions)
            }
            addView(add,if(stacked)LinearLayout.LayoutParams(-1,-2).apply {bottomMargin=dp(8)} else LinearLayout.LayoutParams(0,-1,1f).apply {marginEnd=dp(8)})
            addView(subscriptionsButton,if(stacked)LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-1,1f))
        },space(0,12))
        if(classic)page.addView(LinearLayout(this).apply {
            val header=this
            tag="server-list-header";gravity=Gravity.CENTER_VERTICAL;isBaselineAligned=false
            addView(text("Подключения · ${entries.size}",14,Loft.INK).apply {
                maxLines=1;ellipsize=TextUtils.TruncateAt.END
            },LinearLayout.LayoutParams(0,-2,1f))
            if(conceptServers) {
                val slot=FrameLayout(this@with).apply {tag="concept-server-ping"}
                var displayedRunning:Boolean?=null
                updateMeasureAction=update@{running->
                    if(displayedRunning==running)return@update
                    displayedRunning=running
                    slot.removeAllViews()
                    slot.addView(iconButton(if(running)"stop" else "ping",if(running)"Остановить замер" else "Проверить задержку").apply {
                        isEnabled=entries.isNotEmpty()||running
                        setOnClickListener {
                            if(probing())ProbeCoordinator.cancel(this@with)
                            else if(!working())measure(entries)
                        }
                        PingDeadline.bind(this@with,this)
                    },FrameLayout.LayoutParams(-1,-1))
                }
                updateMeasureAction(probing())
                addView(slot,LinearLayout.LayoutParams(dp(48),dp(48)))
            }
            addView(sortButton(),LinearLayout.LayoutParams(dp(48),dp(48)))
            addView(iconButton("more","Меню всего списка подключений").apply {
                tag="server-list-menu"
                setOnClickListener {
                    val hiddenCount=sectionEntries.count {it.id in individualHiddenIds}
                    val actions=buildList<Pair<DropdownPopup.Item,()->Unit>> {
                        add(DropdownPopup.Item("Скрытые серверы · $hiddenCount",icon="eye-off",selectable=false) to {
                            TransportComparisonUi.showHidden(this@with,whitelistOnly,sectionEntries.mapTo(hashSetOf()){it.id}){render()}
                        })
                        if(!whitelistOnly)add(DropdownPopup.Item("A/B · Сравнить транспорты",icon="diagnostic-test",selectable=false) to ::openTransportComparison)
                        if(conceptServers){
                            add(DropdownPopup.Item("Вставить из буфера",icon="clipboard",selectable=false) to ::importFromClipboard)
                            add(DropdownPopup.Item("Обновить подписки",icon="refresh",selectable=false) to {refreshSubscriptions();Unit})
                            add(DropdownPopup.Item("Интервал обновления",icon="refresh",selectable=false) to {
                                SubscriptionGroupingRefreshUi.chooseInterval(this@with,header){};Unit
                            })
                        }
                    }
                    DropdownPopup.show(this@with,header,"Подключения",actions.map {it.first},-1){index->actions[index].second()}
                }
            },LinearLayout.LayoutParams(dp(48),dp(48)))
        },space(0,8))
        if(!classic&&!expressive&&(includeControls||orbitEnabled())&&entries.isNotEmpty())page.addView(LinearLayout(this).apply {
            gravity=Gravity.END
            addView(sortButton(),LinearLayout.LayoutParams(dp(48),dp(48)))
        })
        if(includeControls&&!expressive) {
            FallbackChainUi.entry(activity,controlsHost,whitelistOnly)
        }
        val showTelegram=UsageFeatures.telegram(UsageFeaturesUi.selected(this))
        val tv=TvUi.enabled(this)
        val showWarp=showWarpTools()
        fun openVk() {callbacks.vkSettings?.invoke() ?: navigate(ClientSettingsNavigation.VK)}
        fun openTelegram() {
            try {callbacks.telegramProxy?.invoke() ?: startActivity(Intent(Intent.ACTION_VIEW,android.net.Uri.parse(TelegramBridge.setupLink(TelegramBridge.DEFAULT_PORT))))}
            catch(_:ActivityNotFoundException){alert("Telegram","На телефоне не найден Telegram.")}
        }
        fun openWarp() {callbacks.warp?.invoke() ?: navigate("WARP")}
        fun compare() {
            if(probing()||working())toast("Дождитесь завершения замера")
            else callbacks.compareTransports?.invoke(false) ?: TransportComparisonUi.show(this,false)
        }
        fun chooseInterval(anchor:View,changed:()->Unit={}):Boolean = SubscriptionGroupingRefreshUi.chooseInterval(this,anchor,changed)
        val actionsOnSidePanel=!tv&&!preview&&!EdgePanelAppearance.homeControls(prefs)&&
            (controlsHost!==page||orbitEnabled())
        if(!expressive&&!actionsOnSidePanel&&(!conceptServers||controlsHost!==page)) {
            val actions = LinearLayout(this).apply {tag="server-actions";gravity=Gravity.CENTER_VERTICAL;setPadding(0,dp(8),0,dp(4))}
            val actionCount=ServerToolbarActions.order(whitelistOnly,showWarp).count {showTelegram||it!=ServerToolbarActions.Action.TELEGRAM}
            val inlineAssistant=!tv&&!preview&&controlsHost!==page&&EdgePanelAppearance.homeControls(prefs)
            val narrow=tv||contentWidthDp()-64<(actionCount+if(inlineAssistant)1 else 0)*48
            fun action(view:View,index:Int=actions.childCount){view.minimumWidth=dp(48);view.minimumHeight=dp(48);actions.addView(view,index,if(narrow)LinearLayout.LayoutParams(dp(48),dp(48))else LinearLayout.LayoutParams(0,dp(48),1f))}
            val clipboard = iconButton("clipboard", "Вставить из буфера").apply {
                tag="server-action-clipboard"
                setOnClickListener {importFromClipboard()}
                addConnectionOptionsTo(this)
            }
            action(clipboard)
            val measureSlot=FrameLayout(this).apply {tag="probe-action"};action(measureSlot)
            var showingStop:Boolean?=null
            updateMeasureAction=update@{running->if(showingStop==running)return@update;showingStop=running;measureSlot.removeAllViews()
                measureSlot.addView(iconButton(if(running)"stop" else "ping",if(running)"Остановить замер" else if(whitelistOnly)"Замерить серверы" else "Замерить серверы · удерживайте для выбора времени").apply {setOnClickListener {
                    if(probing()||showingStop==true)ProbeCoordinator.cancel(this@with)
                    else if(!working()){measure(entries);updateMeasureAction(probing())}
                }
                    PingDeadline.bind(this@with,this)
                },FrameLayout.LayoutParams(-1,-1))
            }
            updateMeasureAction(probing())
            val refresh=FrameLayout(this).apply {tag="subscription-refresh";clipChildren=false;clipToPadding=false}
            val refreshIcon=iconButton("refresh","Обновить подписки · удерживайте для настроек подписок")
            val intervalLabel=text("",10,Loft.MUTED).apply {tag="subscription-interval-badge";gravity=Gravity.CENTER;includeFontPadding=false}
            val refreshDescription="Обновить подписки · удерживайте для настроек подписок"
            var intervalRequest=0
            fun intervalText() {
                if(!refresh.isAttachedToWindow)return
                val request=++intervalRequest
                readSubscriptionInterval {minutes->
                    if(request==intervalRequest&&refresh.isAttachedToWindow){
                        intervalLabel.text=minutes?.let(SubscriptionSchedule::badgeMinutes)?:"?"
                        refresh.contentDescription=if(minutes==null)"Обновить подписки · расписание не удалось прочитать" else refreshDescription
                    }
                }
            }
            refresh.contentDescription=refreshDescription;refresh.isFocusable=true
            refresh.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view:View)=intervalText()
                override fun onViewDetachedFromWindow(view:View){intervalRequest++}
            })
            refresh.setOnClickListener {refreshSubscriptions()};refresh.setOnLongClickListener {chooseInterval(it,::intervalText)}
            refreshIcon.isClickable=false;refreshIcon.isLongClickable=false;refreshIcon.isFocusable=false;refreshIcon.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            intervalLabel.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            refresh.addView(refreshIcon,FrameLayout.LayoutParams(-1,-1));refresh.addView(intervalLabel,FrameLayout.LayoutParams(-1,dp(14),Gravity.TOP).apply {if(tv)topMargin=dp(3)});action(refresh)
            ServerToolbarActions.order(whitelistOnly,showWarp).drop(3).forEach {item->
                when(item){
                    ServerToolbarActions.Action.VK -> if(!tv||TvUi.showVkTurn(this@with))action(iconButton("vk","Настройки VK Turn",26).apply {
                        tag="server-action-vk";contentDescription="Настройки VK Turn"
                        setOnClickListener {openVk()}
                    })
                    ServerToolbarActions.Action.TELEGRAM -> if(!tv&&showTelegram)action(iconButton("telegram","Добавить в TG Proxy").apply {
                        tag="server-action-telegram";setOnClickListener {openTelegram()}
                    })
                    ServerToolbarActions.Action.WARP -> action(iconButton("warp","WARP · добавить сервер").apply {
                        tag="server-action-warp";setOnClickListener {openWarp()}
                    })
                    else -> Unit
                }
            }
            if(includeControls&&tv)controlsHost.addView(button("Добавить ссылку",false).apply {
                tag="tv-server-import"
                setOnClickListener {importDialog()}
            },space(0,6))
            if(includeControls&&tv)controlsHost.addView(button("Принять с Android",false).apply {
                tag="tv-server-receive"
                setOnClickListener { TvPairingUi.receive(this@with) }
            },space(0,6))
            if(includeControls){
                if(inlineAssistant)action(homeAssistantButton(),actions.childCount/2)
                val actionRow=if(narrow){
                    HorizontalScrollView(this).apply {
                        isHorizontalScrollBarEnabled=false;defaultFocusHighlightEnabled=false
                        addView(actions,ViewGroup.LayoutParams(-2,-2))
                    }
                }else actions
                controlsHost.addView(actionRow,space(0,0))
            }
        }
        val progressLabel=text("",12,Loft.MUTED).apply { visibility=View.GONE;contentDescription="Ход проверки серверов" }
        if(!expressive)controlsHost.addView(progressLabel,space(0,if(controlsHost===page)12 else 0))
        if(includeControls && !classic && !expressive && sectionEntries.any {it.id in individualHiddenIds})controlsHost.addView(button("Показать скрытые серверы",false).apply {
            tag="server-hidden-restore";setOnClickListener {TransportComparisonUi.showHidden(this@with,whitelistOnly){render()}}
        },space(8,8))
        if (entries.isEmpty()&&!expressive) page.addView(LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL;tag="servers-empty"
            // Orbit pages intentionally have no outer padding; their empty text still needs a safe inset.
            if(orbitEnabled())setPadding(dp(20),0,dp(20),0)
            addView(text(if(sectionEntries.isEmpty())"Пока нет серверов" else "Серверы скрыты",18,Loft.INK))
            addView(text(if(tv)"Добавьте ссылку на сервер или подписку." else "Вставьте ссылку или подписку, либо отсканируйте QR-код.",13,Loft.MUTED),space(8,0))
        },space(0,20))
        val pool = try { catalogue.autoIds() } catch (_: Exception) { emptySet() }
        val results = try { catalogue.presentationProbes() } catch (_: Exception) { JSONObject() }
        val delays=entries.associate {it.id to results.optJSONObject(it.id)?.optLong("delay",-1)}
        var orbitDelays=delays
        var orbitPanel:ServerOrbitPicker.Panel?=null
        val goodLimit=PingStatus.goodLimit(delays.values)
        var liveDelays=delays
        var liveLimit=goodLimit
        var livePool=pool
        val rows=mutableMapOf<String,ServerRow>()
        val orbit=orbitEnabled()
        val ordered=when(sort) {
            1->entries.sortedBy {ServerDisplay.name(it).lowercase(java.util.Locale.ROOT)}
            SORT_BY_PING->PingStatus.sorted(entries) {delays[it.id]}
            else->entries
        }
        if(grouping.isFailure){
            page.addView(text("Не удалось прочитать группы подписок. Все подключения доступны ниже.",12,Loft.ERROR),space(0,8))
        }
        val order=ordered.mapIndexed {index,entry->entry.id to index}.toMap()
        val grouped=membership.map {group->
            val visible=group.entries.filter {it.id in order}
            group.copy(entries=visible.sortedBy {order.getValue(it.id)})
        }
        val groups=grouped.flatMap {group->
            if(!mergedConnections()||group.id!=null)listOf(group)
            else group.entries.groupBy {it.whitelists}.map {(bs,items)->
                group.copy(id=if(bs)"manual-bs" else null,title=if(bs)"БС · вручную" else "Вручную",entries=items)
            }
        }
        val groupKey="expressiveServerGroup"
        var refreshExpressive:((Map<String,Long?>,Boolean)->Unit)?=null
        val displayedGroups=if(expressive) {
            val menu=groups.ifEmpty {listOf(SubscriptionGrouping.Group(null,"Вручную",null,emptyList()))}
            fun key(group:SubscriptionGrouping.Group)=group.id?:"manual"
            fun label(group:SubscriptionGrouping.Group)=if(group.id==null)"Вручную" else group.title
            val preferred=prefs.getString(groupKey,null)
            val group=menu.firstOrNull {key(it)==preferred}?:menu.firstOrNull {group->group.entries.any {it.id==selected}}
                ?:menu.firstOrNull {it.entries.isNotEmpty()}?:menu.first()
            val sorted=group.entries
            val hiddenCount=sectionEntries.count {it.id in individualHiddenIds}
            val hiddenLabel="Скрытые серверы · $hiddenCount"
            fun openHidden() {
                TransportComparisonUi.showHidden(activity,whitelistOnly,sectionEntries.mapTo(hashSetOf()){it.id}){render()}
            }
            refreshExpressive=ExpressiveServersUi.header(this,page,label(group),group.subscription,sorted.size,
                chooseGroup={anchor->
                    ExpressiveContextMenu.show(this,anchor,"Группы подключений",menu.map {candidate->
                        DropdownPopup.Item("${label(candidate)} · ${candidate.entries.size}",icon="globe")
                    },menu.indexOf(group)) {index->prefs.edit().putString(groupKey,key(menu[index])).apply();render()}
                },paste=::importFromClipboard,
                refresh={group.subscription?.let {refreshSubscription(it)}?:refreshSubscriptions()},
                subscriptionActions=group.subscription?.let {subscription->
                    ExpressiveServersUi.SubscriptionActions(
                        info={subscriptionDetails(subscription)},edit={editSubscription(subscription)},
                        share={shareSubscription(subscription,it)},
                        visibility=(if(subscription.optBoolean("hidden"))"Показать серверы подписки" else "Скрыть серверы подписки") to
                            {toggleSubscription(subscription)},
                        delete={removeSubscription(subscription)}
                    )
                },ping={if(probing())ProbeCoordinator.cancel(this)else if(!working()&&sorted.isNotEmpty())
                    measure(sorted, group.subscription?.getString("id"), whitelistOnly)},
                sort={anchor->
                    ExpressiveContextMenu.show(this,anchor,"Сортировка",sortItems,sort,chosen=::saveSort)
                },refreshSettings={chooseInterval(it)},compare=if(whitelistOnly)null else ::compare,
                quickActions=buildList {
                    if(hiddenCount>0)add(ExpressiveServersUi.QuickAction("eye-off",hiddenLabel,"server-hidden-restore"){openHidden()})
                    if(showTelegram)add(ExpressiveServersUi.QuickAction("telegram","Добавить в TG Proxy","server-action-telegram"){openTelegram()})
                    if(!tv||TvUi.showVkTurn(this@with))add(ExpressiveServersUi.QuickAction("vk","Настройки VK Turn","server-action-vk"){openVk()})
                    if(showWarp)add(ExpressiveServersUi.QuickAction("warp","WARP · добавить сервер","server-action-warp"){openWarp()})
                })
            page.addView(progressLabel,space(0,8))
            FallbackChainUi.entry(activity,page,whitelistOnly)
            if(sorted.isEmpty())ExpressiveServersUi.empty(this,page,group.subscription?.optBoolean("hidden")==true)
            listOf(group.copy(entries=sorted))
        } else groups
        if(orbit&&ordered.isNotEmpty()) {
            val inviteIds=grouped.filter {it.id=="invite"||it.title=="Invite"}.flatMap {it.entries}.mapTo(hashSetOf()){it.id}
            val orbitGroups=buildList {
                ordered.filter {it.whitelists&&it.id !in inviteIds}.takeIf {it.isNotEmpty()}?.let {add(ServerOrbitPicker.Group("БС",it))}
                grouped.filter {it.id!=null}.forEach {group->
                    group.entries.filter {it.id in inviteIds||!it.whitelists}.takeIf {it.isNotEmpty()}?.let {add(ServerOrbitPicker.Group(group.title,it))}
                }
                grouped.filter {it.subscription==null&&it.id==null}.flatMap {it.entries}.filterNot {it.whitelists}
                    .takeIf {it.isNotEmpty()}?.let {add(ServerOrbitPicker.Group("",it))}
            }
            val countries=try {catalogue.exitTests()}catch(_:Exception){JSONObject()}
            val owners=grouped.filter {it.subscription!=null}.flatMap {group->group.entries.map {it.id to group}}.toMap()
            orbitPanel=ServerOrbitPicker.build(this,orbitGroups,selected,
                {id->orbitDelays[id]},
                {id->countries.optJSONObject(id)?.optString("country").orEmpty()},
                ::select,{entry->ConnectionEditor(this,entry).show(Runnable {activity.render()})},
                {entry->measure(listOf(entry))},{entry->shareConnection(entry)},::deleteServer,
                subscription={entry->owners[entry.id]?.let {group->
                    val sub=requireNotNull(group.subscription)
                    ServerOrbitPicker.Subscription(group.title,{toggleSubscription(sub)},{editSubscription(sub)},{removeSubscription(sub)})
                }},openSubscriptions=if(hasSubscriptionManagerEntries)::showSubscriptions else null)
            page.addView(orbitPanel.view,LinearLayout.LayoutParams(-1,0,1f))
        }
        if(orbit&&ordered.isEmpty()&&hasSubscriptionManagerEntries)attachOrbitFooter(OrbitSubscriptionsUi.footer(this,null,::showSubscriptions))
        val batches=ExpressiveServersUi.RowBatches(page,preview)
        var initialRows=scrollHint.coerceAtLeast(0)/dp(72).coerceAtLeast(1)+(if(tv)12 else 8)
        if(!orbit)displayedGroups.filter { it.entries.isNotEmpty() }.forEach { group ->
            val list=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;tag="server-group-${group.id ?: "manual"}";setPadding(0,0,0,0)}
            val body=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;tag="server-group-body-${group.id ?: "manual"}"}
            classicFlow?.include(body)
            var renderRows: (Int)->Unit = {}
            if(!expressive) {
                val subscription=group.subscription
                val title=if(subscription==null&&group.id==null) "Вручную" else group.title
                val header=if(subscription!=null) subscriptionHeader(subscription,group.title,group.entries,whitelistOnly)
                    else LinearLayout(this).apply {
                        gravity=Gravity.CENTER_VERTICAL;minimumHeight=dp(48);setPadding(dp(8),0,dp(8),0)
                        addView(text("$title · ${group.entries.size}",14,Loft.INK),LinearLayout.LayoutParams(0,-2,1f))
                    }
                val key=ServerGroupDisclosure.key(group.id)
                var collapsed=prefs.getBoolean(key,false)
                // The header owns the touch target; a Button here leaks its pressed outline into the label.
                val arrow=ImageView(this).apply {
                    setImageDrawable(icon("arrow",Loft.MUTED))
                    scaleType=ImageView.ScaleType.CENTER_INSIDE
                    setPadding(dp(15),dp(15),dp(15),dp(15))
                    background=null
                    isClickable=false;isLongClickable=false;isFocusable=false
                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                header.addView(arrow,0,LinearLayout.LayoutParams(dp(48),dp(48)))
                fun displayDisclosure() {
                    body.visibility=if(collapsed) View.GONE else View.VISIBLE
                    arrow.rotation=if(collapsed) 0f else 90f
                    header.contentDescription=ServerGroupDisclosure.description(title,group.entries.size,collapsed)
                }
                header.tag="server-group-toggle-${group.id ?: "manual"}";header.isFocusable=true
                header.setOnClickListener {
                    collapsed=!collapsed;prefs.edit().putBoolean(key,collapsed).apply();displayDisclosure()
                    if(!collapsed)renderRows(12)
                }
                if(subscription==null)list.addView(header)else {
                    val id=subscription.getString("id")
                    list.addView(ServerSwipeRow(this,header,"subscription-$id",Runnable {removeSubscription(subscription)},emptyList(),
                        Runnable {refreshSubscription(subscription)},subscriptionShare={shareSubscription(subscription)},editSubscription={editSubscription(subscription)}))
                }
                displayDisclosure()
            }
            list.addView(body)
            fun append(entryIndex:Int) {
                val entry=group.entries[entryIndex]
                if(!expressive&&classicFlow==null)divider(body,0,0)
                lateinit var row:ServerRow
                row=ServerRow(this,entry,entry.id==selected,entry.id in livePool,
                    liveDelays[entry.id],Runnable {select(entry.id)},Consumer {value ->
                        if(!saveAutoMark(entry.id,value,Runnable {pageRefresh?.invoke()}))row.restoreAuto()
                    },Runnable {ConnectionEditor(this,entry).show(Runnable {activity.render()})},automatic,ConnectionSections.policy(entry.whitelists),liveLimit,expressive)
                rows[entry.id]=row
                val item=ServerSwipeRow(this,row,entry.id,Runnable {deleteServer(entry)},
                    listOf(
                        ServerSwipeRow.ShareAction("share","Поделиться ${entry.name}",Runnable {shareConnection(entry)}),
                        ServerSwipeRow.ShareAction("qr","QR-код ${entry.name}",Runnable {showQr(entry.name,catalogue.share(entry))}),
                        ServerSwipeRow.ShareAction("share-shield","Поделиться шифрованной ссылкой ${entry.name}",Runnable {encryptedShare(entry.name,catalogue.share(entry),false)}),
                        ServerSwipeRow.ShareAction("qr-shield","Шифрованный QR-код ${entry.name}",Runnable {encryptedShare(entry.name,catalogue.share(entry),true)})
                    ),Runnable {measure(listOf(entry))},entry.configuration==null&&(!entry.needsEngine()||entry.carrier!=null),entryIndex==group.entries.lastIndex,
                    expressiveCorners=if(expressive)ExpressiveServersUi.corners(this,entryIndex==0,entryIndex==group.entries.lastIndex)else null)
                body.addView(item,LinearLayout.LayoutParams(-1,-2).apply {
                    if(expressive&&entryIndex>0)topMargin=dp(2)
                    if(classicFlow!=null){
                        marginStart=dp(2);marginEnd=dp(8)
                        if(entryIndex>0)topMargin=dp(5)
                    }
                })
                if(item.isAttachedToWindow){AppTypography.applyTree(item);MathTextMotion.bindTree(item)}
            }
            page.addView(list,space(0,4))
            var built=false
            renderRows={firstRows->
                if(!built){built=true;batches.appendRows(body,group.entries.size,firstRows,::append)}
            }
            if(body.visibility==View.VISIBLE){
                val visible=minOf(initialRows,group.entries.size)
                renderRows(visible)
                initialRows-=visible
            }
        }
        if(classic&&!conceptServers)page.addView(button("Подписки · ${subscriptions.size}",false).apply {
            tag="classic-subscriptions"
            val pending=subscriptions.count(SubscriptionRulePolicy::pending)
            if(pending>0)text="Подписки · ${subscriptions.size} · обновление правил"
            minHeight=dp(48);maxLines=2
            setOnClickListener(::showSubscriptions)
        },space(8,12))
        fun refreshPage(saved:JSONObject,readPool:Boolean) {
            val current=ProbeCoordinator.measurements
            val measuring=probing()
            updateMeasureAction(measuring)
            progressLabel.text=current?.label().orEmpty();progressLabel.visibility=if(current==null)View.GONE else View.VISIBLE
            val latest=entries.associate {it.id to saved.optJSONObject(it.id)?.optLong("delay",-1)}+(current?.results ?: emptyMap())
            liveDelays=latest
            if(expressive)refreshExpressive?.invoke(displayedGroups.single().entries.associate {it.id to latest[it.id]},measuring)
            if(!preview)orbitDelays=latest
            orbitPanel?.markSelected?.invoke(selected)
            orbitPanel?.refreshDelays?.invoke(latest)
            val limit=PingStatus.goodLimit(latest.values)
            liveLimit=limit
            latest.forEach { (id,delay) ->rows[id]?.showDelay(delay,limit) }
            rows.forEach {(id,row)->row.showChosen(id==selected)}
            if(readPool&&!working()) {
                val marked=try {catalogue.autoIds()}catch(_:Exception){null}
                if(marked!=null){livePool=marked;rows.forEach {(id,row)->row.showAuto(id in marked,automatic)}}
            }
        }
        if(!preview)pageRefresh={refreshPage(try {catalogue.presentationProbes()}catch(_:Exception){results},true)}
        refreshPage(results,false)
    }
    private fun editSubscription(sub:JSONObject)=with(activity) {
        val id=sub.getString("id")
        val current=catalogue.subscriptions().firstOrNull {it.getString("id")==id}?:return@with toast("Подписка уже удалена")
        val url=current.getString("url")
        val name=editor("Название подписки").apply {tag="subscription-title";setSingleLine(true);setText(SubscriptionGrouping.title(current))}
        val input=editor("HTTPS-ссылка подписки").apply {tag="subscription-url";setSingleLine(true);setText(url)}
        var selectedAgent=current.optString("userAgent").ifEmpty {SubscriptionOptionsStore.load(this).userAgent}
        var selectedDeviceHeaders=SubscriptionDeviceConsent.allowed(current,SubscriptionOptionsStore.load(this).sendDeviceHeaders)
        val form=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL;setPadding(dp(20),dp(12),dp(20),dp(8))
            addView(text("Название",13,Loft.MUTED));addView(name,space(4,12))
            addView(text("Ссылка подписки",13,Loft.MUTED));addView(input,space(4,0))
            if(dashboardLayout()){
                addView(button("User-Agent",false).apply {
                    tag="expressive-subscription-agent"
                    setOnClickListener {SubscriptionCompatibilityUi.show(this@with,selectedAgent,selectedDeviceHeaders){next,allowed->selectedAgent=next;selectedDeviceHeaders=allowed}}
                },space(8,4))
                addView(button("Группа правил и автообновление",false).apply {
                    tag="expressive-subscription-policy"
                    setOnClickListener {SubscriptionPolicyUi.show(this@with,id)}
                },space(0,4))
                if(SubscriptionRulePolicy.pending(current))addView(button("Рассмотреть обновление правил",false).apply {
                    setOnClickListener {SubscriptionPolicyUi.review(this@with,id)}
                },space(0,4))
            }
        }
        val expressive=dashboardLayout()
        val dialog=ThemedDialogBuilder(this,centeredWrap=expressive).setTitle("Подписка")
            .setView(if(expressive)routeDialogScroll(this,form)else form)
            .setNegativeButton("Отмена",null).setPositiveButton("Сохранить",null).create()
        dialog.setOnShowListener {dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val address=input.text.toString();val title=name.text.toString().trim();val agent=selectedAgent
            val allowed=selectedDeviceHeaders
            runAfterSuccess(Operation {
                require(title.length in 1..256&&title.none(Char::isISOControl)) {"Название подписки: от 1 до 256 символов без управляющих знаков."}
                if(SubscriptionClient.address(address).toString()==url){catalogue.configureSubscription(id,title,agent,allowed);"Подписка сохранена"}
                else {val fetched=SubscriptionUpdates.fetch(this,address,agent,allowed);val changes=catalogue.editFetched(id,address,fetched,title);reconcileSelection(false);changes.summary()}
            },true,Runnable {dialog.dismiss()})
        }};dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE);dialog.show()
    }
    private fun editSubscriptionAgent(sub:JSONObject)=with(activity){
        val id=sub.getString("id")
        val current=catalogue.subscriptions().firstOrNull {it.getString("id")==id}
            ?:return@with toast("Подписка уже удалена")
        val agent=current.optString("userAgent").ifEmpty {SubscriptionOptionsStore.load(this).userAgent}
        SubscriptionCompatibilityUi.show(this,agent,SubscriptionDeviceConsent.allowed(current,SubscriptionOptionsStore.load(this).sendDeviceHeaders)){next,allowed->
            run(Operation {
                val latest=catalogue.subscriptions().firstOrNull {it.getString("id")==id}
                    ?:throw IllegalArgumentException("Подписка уже удалена.")
                catalogue.configureSubscription(id,SubscriptionGrouping.title(latest),next,allowed)
                "User-Agent сохранён"
            })
        }
    }
    private fun toggleSubscription(sub:JSONObject)=with(activity){
        val id=sub.getString("id")
        run(Operation {
            val current=catalogue.subscriptions().firstOrNull {it.getString("id")==id}?:throw IllegalArgumentException("Подписка уже удалена.")
            val hidden=!current.optBoolean("hidden");catalogue.setSubscriptionHidden(id,hidden)
            if(hidden)"Подписка скрыта"else"Подписка показана"
        })
    }
    private fun showSubscriptions(anchor:View) {
        var closed=false
        fun completed(changed:()->Unit) {
            if(closed)activity.render() else changed()
        }
        fun managerOperation(operation:Operation,changed:()->Unit) {
            if(closed)return
            activity.run(operation,false,Runnable {completed(changed)},rebuildOnFailure=false)
        }
        fun toggle(sub:JSONObject,changed:()->Unit) {
            val id=sub.getString("id")
            managerOperation(Operation {
                val latest=catalogue.subscriptions().firstOrNull {it.getString("id")==id}
                    ?:throw IllegalArgumentException("Подписка уже удалена.")
                val hidden=!latest.optBoolean("hidden")
                catalogue.setSubscriptionHidden(id,hidden)
                if(hidden)"Подписка скрыта"else"Подписка показана"
            },changed)
        }
        fun refresh(sub:JSONObject,changed:()->Unit) {
            val id=sub.getString("id")
            managerOperation(Operation {
                val latest=catalogue.subscriptions().firstOrNull {it.getString("id")==id}
                    ?:throw IllegalArgumentException("Подписка уже удалена.")
                val url=latest.getString("url")
                val fetched=SubscriptionUpdates.fetch(activity,url)
                if(Thread.currentThread().isInterrupted)throw java.util.concurrent.CancellationException("Обновление отменено")
                catalogue.refreshFromStorage()
                require(catalogue.subscriptions().any {it.getString("id")==id&&it.getString("url")==url}) {
                    "Подписка изменена или удалена во время обновления. Откройте её заново."
                }
                val changes=catalogue.refreshFetched(mapOf(url to fetched),mapOf(url to id))
                activity.reconcileSelection(false)
                changes.summary()
            },changed)
        }
        fun manualEntries()=catalogue.materialServerGroups().firstOrNull {it.id==null&&it.subscription==null}?.entries.orEmpty()
        val manual=ManualServersUi.Actions(::manualEntries,
            edit={entry,changed->
                val latest=manualEntries().firstOrNull {it.id==entry.id}
                if(latest==null)activity.toast("Сервер уже удалён или перенесён в подписку.")
                else ConnectionEditor(activity,latest).show(Runnable {completed(changed)})
            },toggle={entry,changed->
                managerOperation(Operation {
                    require(manualEntries().any {it.id==entry.id}) {"Сервер уже удалён или перенесён в подписку."}
                    if(entry.id in ServerVisibility.hidden(activity)) {
                        ServerVisibility.update(activity,restore=setOf(entry.id));"Сервер показан"
                    }else {
                        ServerVisibility.update(activity,hide=setOf(entry.id));"Сервер скрыт"
                    }
                },changed)
            })
        fun closeManager(){closed=true;activity.render()}
        if(activity.orbitEnabled()){
            OrbitSubscriptionsUi.show(activity,anchor,catalogue::subscriptions,::toggle,::editSubscription,
                ::removeSubscription,::editSubscriptionAgent,{SubscriptionPolicyUi.show(activity,it.getString("id"))},
                {activity.importDialog()},::refresh,manual,::closeManager)
            return
        }
        ClassicSubscriptionsUi.show(activity,catalogue::subscriptions,{activity.importDialog()},::refresh,manual,::closeManager) { row,sub,close,changed ->
            val id=sub.getString("id")
            val visibilityAction=(if(sub.optBoolean("hidden")) "Показать серверы" else "Скрыть серверы") to {toggle(sub,changed)}
            val actions=buildList<Pair<String,()->Unit>> {
                add("Данные подписки" to {subscriptionDetails(sub)})
                add("Изменить ссылку и название" to {editSubscription(sub)})
                add("Группа правил и автообновление" to {SubscriptionPolicyUi.show(activity,id)})
                if(SubscriptionRulePolicy.pending(sub))add("Рассмотреть обновление правил" to {SubscriptionPolicyUi.review(activity,id)})
                add("User-Agent" to {editSubscriptionAgent(sub)})
                add("Поделиться подпиской" to {shareSubscription(sub)})
                add(visibilityAction)
                add("Удалить подписку" to {removeSubscription(sub)})
            }
            val menu=ThemedActionMenu(activity,row,SubscriptionGrouping.title(sub))
            actions.forEachIndexed { index,(label,_) -> menu.menu.add(0,index,index,label) }
            menu.setOnMenuItemClickListener {
                val index=it.itemId
                if(actions[index]!==visibilityAction)close()
                actions[index].second();true
            }
            menu.show()
        }
    }
    private fun refreshSubscription(sub:JSONObject)=with(activity) {
        val id=sub.getString("id");val url=sub.getString("url")
        runAfterSuccess(Operation {val fetched=SubscriptionUpdates.fetch(this,url);val changes=catalogue.editFetched(id,url,fetched);reconcileSelection(false);changes.summary()},
            true,Runnable {SubscriptionPolicyUi.review(this,id)})
    }
    private fun removeSubscription(sub:JSONObject)=with(activity) {
        val id=sub.getString("id");val host=SubscriptionClient.address(sub.getString("url")).host
        ThemedDialogBuilder(this).setTitle("Удалить подписку?").setMessage("$host · вручную добавленные серверы останутся.")
            .setNegativeButton("Отмена",null).setPositiveButton("Удалить"){_,_->run(Operation {catalogue.removeSubscription(id);reconcileSelection(false);"Подписка удалена"})}.show()
    }
    private fun shareSubscription(sub:JSONObject,actionAnchor:View?=null)=with(activity) {
        val id=sub.getString("id")
        val options=ServerShareOptions.values().filter {it!=ServerShareOptions.SETTINGS_LINK}
        val transferOptions = listOf("По локальной сети, QR или ключ", "Поделиться несколькими")
        DropdownPopup.show(this,actionAnchor?:window.decorView.findViewWithTag("server-group-toggle-$id")?:window.decorView,"Поделиться подпиской",
            (transferOptions + options.map { if(it==ServerShareOptions.LINK) "Копировать ссылку подписки" else it.title })
                .map { DropdownPopup.Item(it, selectable=false) },-1) {index->
            if (index == 0) {
                ConfigShareUi.chooseMethod(this, setOf(ConfigShare.Scope.SUBSCRIPTIONS), subscriptionId = id)
                return@show
            }
            if (index == 1) {
                ConfigShareUi.chooseServers(this, subscriptionId = id)
                return@show
            }
            // Resolve committed data again: editing a subscription invalidates captured links.
            val current=catalogue.subscriptions().firstOrNull {it.optString("id")==id}
            if(current==null){toast("Подписка уже удалена");return@show}
            val url=current.getString("url");val host=SubscriptionClient.address(url).host;val option=options[index-transferOptions.size]
            fun copy(value:String) {
                try {getSystemService(ClipboardManager::class.java).setPrimaryClip(AndroidDeployClipboard.sensitive(value,"Подписка MCRF"));toast("Ссылка скопирована")}
                catch(_:Exception){alert("Поделиться","Не удалось скопировать ссылку.")}
            }
            if(option.encrypted)CompatibilityImportUi.shareEncrypted(this,url){value->if(option.qr)showQr(host,value)else copy(value)}
            else if(option.qr)showQr(host,url)else copy(url)
        }
    }
    private fun subscriptionHeader(sub:JSONObject,title:String,entries:List<ServerImport.Server>,whitelistOnly:Boolean):LinearLayout=with(activity) {
        LinearLayout(this).apply {
            orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
            setPadding(dp(4),dp(2),dp(4),dp(2));minimumHeight=dp(52)
            addView(LinearLayout(this@with).apply {
                orientation=LinearLayout.VERTICAL
                addView(text(title,14,Loft.INK).apply {maxLines=2;ellipsize=TextUtils.TruncateAt.END})
                addView(text("Серверов: ${entries.size}",11,Loft.MUTED))
                if(sub.optJSONObject("metadata")?.let(SubscriptionRouting::missingExpected)==true)
                    addView(text("Правила подписки не получены",11,Loft.MUTED))
            },LinearLayout.LayoutParams(0,-2,1f))
            addView(iconButton("ping","Проверить серверы подписки $title").apply {setOnClickListener {
                if (probing()) ProbeCoordinator.cancel(this@with) else measure(entries, sub.getString("id"), whitelistOnly)
            }},LinearLayout.LayoutParams(dp(48),dp(48)))
            addView(iconButton("more","Действия с подпиской $title").apply {setOnClickListener {anchor->
                DropdownPopup.show(this@with,anchor,null,listOf(DropdownPopup.Item("Данные подписки",selectable=false),
                    DropdownPopup.Item("Настройки подписки",selectable=false),
                    DropdownPopup.Item("User-Agent",selectable=false),
                    DropdownPopup.Item(if(sub.optBoolean("hidden"))"Показать серверы подписки"else"Скрыть серверы подписки",selectable=false)),-1) {index->when(index){0->subscriptionDetails(sub);1->editSubscription(sub);2->editSubscriptionAgent(sub);else->toggleSubscription(sub)}}
            }},LinearLayout.LayoutParams(dp(48),dp(48)))
        }
    }
    private fun subscriptionDetails(sub: JSONObject) = with(activity) {
        val meta = sub.optJSONObject("metadata") ?: JSONObject()
        val used = meta.optLong("upload", 0).toDouble() + meta.optLong("download", 0).toDouble()
        fun bytes(value: Double) = if (value >= 1_073_741_824) "%.2f ГБ".format(value / 1_073_741_824) else "%.1f МБ".format(value / 1_048_576)
        val expiry = meta.optLong("expire", 0)
        val info = buildString {
            append("Серверов: ${sub.getJSONArray("servers").length()}\n")
            SubscriptionRouting.status(meta)?.let {append(it).append('\n')}
            append("Трафик: ${if (meta.has("upload") || meta.has("download")) bytes(used) else "не указан сервером"}\n")
            append("Лимит: ${if (meta.optLong("total", 0) > 0) bytes(meta.getLong("total").toDouble()) else "не указан сервером"}\n")
            append("Действует до: ${if (expiry > 0 && expiry <= Long.MAX_VALUE / 1000) java.text.DateFormat.getDateTimeInstance().format(java.util.Date(expiry * 1000)) else "не указано сервером"}\n")
            append("Лимит устройств: ${if (meta.has("deviceLimit")) meta.getInt("deviceLimit").toString() else "не указан сервером"}\n\n")
            append("HWID установки: ${SubscriptionUpdates.identity(this@with)}")
            append("\nПередача HWID, модели и версии Android: ${if(SubscriptionDeviceConsent.allowed(sub,SubscriptionOptionsStore.load(this@with).sendDeviceHeaders)) "разрешена пользователем" else "отключена"}")
        }
        alert("Данные подписки", info)
    }
    private fun deleteServer(entry:ServerImport.Server) = with(activity) {
        if(working()){toast("Дождись завершения операции");return@with}
        ThemedDialogBuilder(this).setTitle("Удалить подключение?").setMessage(entry.name)
            .setNegativeButton("Отмена",null).setPositiveButton("Удалить"){_,_->
                run(Operation {catalogue.remove(entry.id);reconcileSelection(false);"Подключение удалено"})
            }.show()
    }
    private fun encryptedShare(label:String, source:String, qr:Boolean) {
        CompatibilityImportUi.shareEncrypted(activity, source) { encrypted ->
            if(qr) activity.showQr(label, encrypted) else activity.share(label, encrypted)
        }
    }
    private fun autoPolicy()=activity.connectionSectionPolicy()
    private fun measureAllOnEnable() = measure(ProbePlan.automatic(ConnectionSections.entries(activity.catalogue.entries(),activity.connectionSectionWhitelists()),autoPolicy()))
    internal fun measure(only: List<ServerImport.Server>? = null, subscriptionId: String? = null,
                         whitelistOnly: Boolean = false) = with(activity) {
        val token = ProbeCoordinator.cancellationToken()
        val deadline = PingDeadline.selected(this)
        val catalogueChanged = java.util.concurrent.atomic.AtomicBoolean()
        val orderMayChange = sortOrder(dashboardLayout())==SORT_BY_PING
        measureServers(Operation {
            val refresh = subscriptionId?.let { id ->
                SubscriptionUpdates.refreshDueForProbe(applicationContext, catalogue, id) {
                    if (ProbeCoordinator.cancellationToken() != token) throw java.util.concurrent.CancellationException()
                }
            }
            catalogueChanged.set(refresh?.changed == true)
            val refreshFailure = refresh?.failure
            if (refreshFailure != null) ClientEvents.record(this, "Подписки", "Перед замером: $refreshFailure")
            val entries=if (subscriptionId == null) only ?: ConnectionSections.entries(catalogue.entries(),connectionSectionWhitelists())
                else {
                    val group = catalogue.materialServerGroups().firstOrNull { it.id == subscriptionId }
                    requireNotNull(group) { "Подписка больше недоступна." }
                    val eligibleIds = sectionEntries(whitelistOnly).mapTo(hashSetOf()) { it.id }
                    ServerVisibility.visible(group.entries.filter { it.id in eligibleIds }, ServerVisibility.hidden(this))
                }
            val eligible=ProbePlan.all(entries,ClientPrimarySelection.selected(applicationContext),explicit=only!=null)
            val measurement = ProbeCoordinator.measureCatalogue(applicationContext, eligible, token, deadline)
            val results = measurement.delays
            catalogue.recordProbes(results)
            val passed = results.values.count { it >= 0 }
            val slow = results.values.count { it == PingStatus.SLOW_RESPONSE }
            val slowSummary = if (slow == 0) "" else " · долгий ответ: $slow"
            val unavailable = measurement.unavailable.joinToString("") { ". ${it.failure}" }
            ClientEvents.record(this, "Замеры", "Проверено серверов: ${results.size}, отвечают: $passed$slowSummary$unavailable")
            "Проверено: ${results.size} из ${entries.size} · отвечают: $passed$slowSummary$unavailable" +
                (if(eligible.size<entries.size) ". Не входят в замер: ${entries.size-eligible.size}" else "") +
                (if(refreshFailure != null) ". Подписка не обновилась, проверены сохранённые серверы." else "")
        }, {catalogueChanged.get()||orderMayChange})
    }
}
