package org.mcrf.client

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** Synthetic profiles only. Never starts a VPN or changes a production package. */
class SubscriptionRulesUiInstrumentation:Instrumentation() {
    override fun onCreate(arguments:Bundle?){super.onCreate(arguments);start()}
    override fun onStart() {
        val report=Bundle();var code=Activity.RESULT_CANCELED;var activity:MainActivity?=null
        if(targetContext.packageName!="org.mcrf.client.onboardingfixture"){finish(code,report);return}
        val prefs=targetContext.getSharedPreferences("MainActivity",0)
        val keys=listOf(HomeUiTheme.MODE_KEY,ExperienceModeStore.KEY,AppearanceMotion.MATH,AppearanceMotion.MATH_BODY,EdgePanelAppearance.PINNED,EdgePanelAppearance.CLASSIC_PINNED,EdgePanelAppearance.ORBIT_COLLAPSED,EdgePanelAppearance.HIDDEN)
        val before=prefs.all.filterKeys {it in keys || it=="receivedRoutingCollapsed"}
        val owned=mutableSetOf<String>()
        val manualId="received-ui-manual"
        val dragTargetId="received-ui-drag-target"
        var originalRoutingGroup:String?=null
        fun main(action:()->Unit){val error=AtomicReference<Throwable?>();runOnMainSync {try{action()}catch(t:Throwable){error.set(t)}};error.get()?.let {throw it}}
        fun views(view:View):List<View> = listOf(view)+if(view is ViewGroup)(0 until view.childCount).flatMap {views(view.getChildAt(it))}else emptyList()
        fun roots()=android.view.inspector.WindowInspector.getGlobalWindowViews()
        fun tagged(tag:String):View?=roots().firstNotNullOfOrNull {it.findViewWithTag<View>(tag)}
        fun await(tag:String):View {val end=SystemClock.elapsedRealtime()+20000;var found:View?=null
            while(found==null&&SystemClock.elapsedRealtime()<end){main {found=tagged(tag)};if(found==null)Thread.sleep(60)}
            return checkNotNull(found){"Missing $tag"}
        }
        fun capture(name:String){Thread.sleep(1250);waitForIdleSync();val bitmap=checkNotNull(uiAutomation.takeScreenshot());File(targetContext.getExternalFilesDir(null),"subscription-rules-$name.png").outputStream().use {bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};bitmap.recycle()}
        fun close(tag:String){main {roots().first {it.findViewWithTag<View>(tag)!=null}.findViewById<View>(android.R.id.button2).performClick()};Thread.sleep(150)}
        fun reveal(id:String,overview:Boolean=false){main {
            val view=tagged(if(overview)"subscription-routing-sources"else"subscription-routing-group-$id")!!
            var ancestor=view.parent;while(ancestor is View&&ancestor !is ScrollView)ancestor=ancestor.parent
            val scroll=ancestor as ScrollView
            val location=IntArray(2).also(view::getLocationOnScreen);val viewport=IntArray(2).also(scroll::getLocationOnScreen)
            scroll.scrollTo(0,(scroll.scrollY+location[1]-viewport[1]-24).coerceAtLeast(0))
        };Thread.sleep(100)}
        fun toggle(id:String){main {(tagged("subscription-routing-source-$id")!!.parent!!.parent as View).performClick()}}
        fun row(id:String,index:Int)="subscription-routing-rule-$id-$index"
        fun drag(scroll:View){
            val position=IntArray(2);main {scroll.getLocationOnScreen(position)}
            val x=position[0]+scroll.width*.45f;val from=position[1]+scroll.height*.8f;val to=position[1]+scroll.height*.25f
            val down=SystemClock.uptimeMillis()
            fun send(action:Int,y:Float){val e=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0).apply {source=InputDevice.SOURCE_TOUCHSCREEN};try{check(uiAutomation.injectInputEvent(e,true))}finally{e.recycle()}}
            send(MotionEvent.ACTION_DOWN,from);for(i in 1..12){Thread.sleep(35);send(MotionEvent.ACTION_MOVE,from+(to-from)*i/12)};Thread.sleep(120);send(MotionEvent.ACTION_UP,to);Thread.sleep(200)
        }
        try {
            check(!targetContext.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked){"Unlock device"}
            ReceivedServerRoutingChecks.run(targetContext)
            prefs.edit().putString(HomeUiTheme.MODE_KEY,HomeUiTheme.Mode.DARK.key)
                .putBoolean(AppearanceMotion.MATH,false).putBoolean(AppearanceMotion.MATH_BODY,false)
                .putString(ExperienceModeStore.KEY,ExperienceMode.EXPERT.id)
                .putBoolean(EdgePanelAppearance.PINNED,false).putBoolean(EdgePanelAppearance.ORBIT_COLLAPSED,true).putBoolean(EdgePanelAppearance.HIDDEN,true).commit()
            val host=startActivitySync(Intent(targetContext,MainActivity::class.java).putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity;activity=host
            await("vpn-connection-card")
            host.routing.save(host.routing.snapshot().apply {
                originalRoutingGroup=RoutingGroups.active(this)
                RoutingGroups.select(this,RoutingGroups.ids.first())
                getJSONArray("rules").put(JSONObject().put("id",manualId).put("name","Ручное правило UI").put("text","manual-ui.test").put("mode","addresses").put("target","direct").put("enabled",true))})
            host.routing.save(host.routing.snapshot().apply {
                getJSONArray("rules").put(JSONObject().put("id",dragTargetId).put("name","Второе правило UI")
                    .put("text","drag-ui.test").put("mode","addresses").put("target","direct").put("enabled",true))
            })
            val url="https://fixture.invalid/received-routing-ui"
            val node=ServerImport.read("vless://11111111-1111-4111-8111-111111111111@fixture.invalid:443?security=tls#Received-routes-UI").single()
            fun profile(name:String):JSONObject {
                val document=JSONObject().put("Name",name).put("DirectSites",JSONArray(listOf("geosite:private","geosite:category-ru","geosite:whitelist","geosite:microsoft","geosite:apple","geosite:epicgames","geosite:riot","geosite:escapefromtarkov","geosite:steam","geosite:twitch","geosite:pinterest","geosite:faceit")))
                    .put("DirectIp",JSONArray(listOf("geoip:private","geoip:direct")))
                    .put("ProxySites",JSONArray(listOf("geosite:google-play","geosite:github","geosite:twitch-ads","geosite:youtube","geosite:telegram")))
                    .put("BlockSites",JSONArray(listOf("geosite:win-spy","geosite:torrent","geosite:category-ads")))
                    .put("DomesticDns","77.88.8.8").put("RemoteDns","8.8.8.8")
                    .put("RemoteDNSType","DoH").put("RemoteDNSDomain","https://8.8.8.8/dns-query").put("RemoteDNSIP","8.8.8.8")
                    .put("DomesticDNSType","DoH").put("DomesticDNSDomain","https://77.88.8.8/dns-query").put("DomesticDNSIP","77.88.8.8")
                val parsed=ImportedRoutingProfile.parse(document.toString())
                return JSONObject().put("name",parsed.name).put("settings",parsed.settings).put("updatedAt",System.currentTimeMillis())
            }
            fun receive(name:String){host.catalogue.importFetched("",mapOf(url to SubscriptionClient.Downloaded(listOf(node),JSONObject().put("title","Тестовая подписка").put("routingExpected",true).put("routing",profile(name)))))}
            receive("RoscomVPN UI")
            val id=host.catalogue.subscriptions().single {it.getString("url")==url}.getString("id");owned.add(id)
            val missingUrl=url+"-missing"
            host.catalogue.importFetched("",mapOf(missingUrl to SubscriptionClient.Downloaded(ServerImport.read("socks://127.0.0.1:18081"),JSONObject().put("title","Пустая подписка").put("routingExpected",true))))
            val missingId=host.catalogue.subscriptions().single {it.getString("url")==missingUrl}.getString("id");owned.add(missingId)
            val config=JSONObject("""{"outbounds":[{"type":"vless","tag":"vpn","server":"fixture.invalid","server_port":443,"uuid":"00000000-0000-4000-8000-000000000001"},{"type":"direct","tag":"bypass"}],"route":{"final":"vpn","rules":[{"domain_suffix":["direct.test"],"outbound":"bypass"}]}}""")
            val configNode=ServerImport.read(config.toString()).single()
            val configUrl=url+"-config"
            host.catalogue.importFetched("",mapOf(configUrl to SubscriptionClient.Downloaded(listOf(configNode),JSONObject().put("title","Конфигурация UI"))))
            owned.add(host.catalogue.subscriptions().single {it.getString("url")==configUrl}.getString("id"))
            val configSource="connection:"+configNode.id
            val results=mutableListOf<String>()
            results.add("Encrypted received-policy ownership, invalidation and late-event checks PASS")
            prefs.edit().putBoolean("receivedRoutingCollapsed",false).commit()
            for(theme in HomeUiTheme.Mode.entries) {
                var openedAt=0L
                main {
                    prefs.edit().putString(HomeUiTheme.MODE_KEY,theme.key).putString(ExperienceModeStore.KEY,ExperienceMode.EXPERT.id).commit()
                    host.applyUserThemeColors()
                    openedAt=SystemClock.elapsedRealtime()
                    host.navigate(ClientSettingsNavigation.ROUTES)
                }
                val sourceTag="subscription-routing-source-$id";await(sourceTag);await("routing-group-binding-card")
                results.add("${theme.key} routing and received controls ready: ${SystemClock.elapsedRealtime()-openedAt} ms")
                if(theme==HomeUiTheme.Mode.EXPRESSIVE_DARK) {
                    repeat(3) {
                        main {host.navigate("Главная")}
                        waitForIdleSync()
                        var started=0L
                        main {started=SystemClock.elapsedRealtime();host.navigate(ClientSettingsNavigation.ROUTES)}
                        await(sourceTag)
                        results.add("Material dark home to warm routes: ${SystemClock.elapsedRealtime()-started} ms")
                    }
                }
                await("subscription-routing-source-$missingId")
                await("subscription-routing-source-$configSource")
                main {
                    check((tagged("subscription-routing-source-status-$missingId") as TextView).text.contains("Не получены"))
                    val received=tagged("subscription-routing-sources")!!
                    val parent=received.parent as ViewGroup
                    check(parent.indexOfChild(received)>parent.indexOfChild(tagged("rules-heading"))) {"Received groups are not below the rules heading"}
                    check(parent.indexOfChild(received)<parent.indexOfChild(tagged("routing-rule:$manualId"))) {"Received groups are not above manual rules"}
                    check((tagged("subscription-routing-source-$id") as TextView).currentTextColor!=(tagged("subscription-routing-source-$missingId") as TextView).currentTextColor)
                    check(tagged("subscription-routing-group-$id")!!.foreground==null)
                    check(received.background!=null)
                    check(tagged(row(id,0))==null) {"Collapsed groups eagerly created rules"}
                    val disclosure=requireNotNull(tagged("received-routing-toggle"))
                    check(disclosure.performClick())
                    check(tagged(sourceTag)==null && requireNotNull(tagged("received-routing-list")).visibility==View.GONE)
                    check(prefs.getBoolean("receivedRoutingCollapsed",false))
                    if(theme.expressive){
                        check(tagged("expressive-backdrop")==null) {"Routes should use the lightweight Material navigation surface"}
                        val sections=tagged("routes-sections")
                        check(sections!=null&&sections.background==null)
                        for(tag in listOf("routes-section-rules","routes-section-schedule"))
                            check((tagged(tag) as TextView).currentTextColor ushr 24==255)
                    }
                    check(disclosure.performClick())
                    check(tagged(sourceTag)?.visibility==View.VISIBLE && !prefs.getBoolean("receivedRoutingCollapsed",true))
                    check(views(tagged("subscription-routing-sources")!!).filterIsInstance<TextView>().none {it.text.toString()=="Получены из подписок. Приоритет выбирается в настройках подключения."})
                }
                if(theme==HomeUiTheme.Mode.DARK){
                    val source=await("routing-drag-body:$manualId")
                    val destination=await("routing-rule:$dragTargetId")
                    val from=IntArray(2)
                    val to=IntArray(2)
                    main {
                        var ancestor:android.view.ViewParent?=source.parent
                        while(ancestor is View&&ancestor !is ScrollView)ancestor=ancestor.parent
                        val viewport=ancestor as ScrollView
                        val sourceLocation=IntArray(2).also(source::getLocationOnScreen)
                        val viewportLocation=IntArray(2).also(viewport::getLocationOnScreen)
                        viewport.scrollBy(0,sourceLocation[1]-viewportLocation[1]-viewport.height/3)
                    }
                    Thread.sleep(250)
                    main {
                        check(source.getGlobalVisibleRect(android.graphics.Rect())&&destination.getGlobalVisibleRect(android.graphics.Rect()))
                        source.getLocationOnScreen(from)
                        destination.getLocationOnScreen(to)
                        from[0]+=source.width/2
                        from[1]+=source.height/2
                        to[0]+=destination.width/2
                        to[1]+=destination.height*3/4
                    }
                    val down=SystemClock.uptimeMillis()
                    fun send(action:Int,x:Float,y:Float){
                        val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0).apply {this.source=InputDevice.SOURCE_TOUCHSCREEN}
                        try{check(uiAutomation.injectInputEvent(event,true))}finally{event.recycle()}
                    }
                    send(MotionEvent.ACTION_DOWN,from[0].toFloat(),from[1].toFloat())
                    Thread.sleep(android.view.ViewConfiguration.getLongPressTimeout()+200L)
                    for(step in 1..16){
                        val progress=step/16f
                        send(MotionEvent.ACTION_MOVE,from[0]+(to[0]-from[0])*progress,from[1]+(to[1]-from[1])*progress)
                        Thread.sleep(20)
                    }
                    val releasedAt=SystemClock.elapsedRealtime()
                    send(MotionEvent.ACTION_UP,to[0].toFloat(),to[1].toFloat())
                    fun order():List<String> = host.routing.snapshot().getJSONArray("rules").let {rules->
                        (0 until rules.length()).map {rules.getJSONObject(it).getString("id")}
                    }
                    val deadline=SystemClock.elapsedRealtime()+5000
                    var reordered=order()
                    while(reordered.indexOf(manualId)<reordered.indexOf(dragTargetId)&&SystemClock.elapsedRealtime()<deadline){
                        Thread.sleep(50);reordered=order()
                    }
                    check(reordered.indexOf(manualId)>reordered.indexOf(dragTargetId)) {"Long-press drag did not change saved priority"}
                    await(sourceTag)
                    while(SystemClock.elapsedRealtime()<deadline){
                        var shown=false
                        main {
                            val moved=tagged("routing-rule:$manualId")
                            val anchor=tagged("routing-rule:$dragTargetId")
                            val parent=moved?.parent as? ViewGroup
                            shown=parent!=null&&anchor?.parent===parent&&parent.indexOfChild(moved)>parent.indexOfChild(anchor)
                        }
                        if(shown)break
                        Thread.sleep(16)
                    }
                    check(SystemClock.elapsedRealtime()<deadline){"Saved order did not appear on screen"}
                    results.add("Drag release to persisted and visible order: ${SystemClock.elapsedRealtime()-releasedAt} ms")
                    results.add("Native long-press drag from rule summary changes saved priority PASS")
                }
                reveal(id,true)
                capture("${theme.key}-sources")
                toggle(configSource);await(row(configSource,0))
                main {
                    val texts=views(tagged("subscription-routing-body-$configSource")!!).filterIsInstance<TextView>().map {it.text.toString()}
                    check(texts.any {it=="Напрямую"})
                    check(tagged("received-rules-enabled-$configSource-0")==null)
                }
                main {tagged("subscription-routing-rule-open-$configSource-0")!!.performClick()}
                await("subscription-routing-condition")
                main {check((tagged("subscription-routing-condition") as TextView).text.contains("direct.test"))}
                close("subscription-routing-condition")
                toggle(configSource)
                toggle(id);await(row(id,0))
                main {
                    val body=tagged("subscription-routing-body-$id")!!
                    check((tagged("subscription-routing-dns") as TextView).text.contains("77.88.8.8"))
                    check(tagged(row(id,19))!=null)
                    val first=tagged(row(id,0)) as ViewGroup
                    check(first.childCount==2) {"Expected compact name and controls rows"}
                    check(views(body).any {it is android.widget.Switch}) {"Provider rules have no edit controls"}
                }
                reveal(id)
                capture("${theme.key}-profile")
                var scroll:ScrollView?=null;main {var ancestor=tagged(sourceTag)!!.parent;while(ancestor is View&&ancestor !is ScrollView)ancestor=ancestor.parent;scroll=ancestor as ScrollView}
                val beforeScroll=scroll!!.scrollY
                drag(scroll!!);main {check(scroll!!.scrollY>beforeScroll){"Received rules do not scroll in ${theme.key}"};tagged("subscription-routing-more-rules-$id")!!.performClick()}
                await(row(id,21))
                Thread.sleep(350)
                main {check(tagged(row(id,0))==null){"Old rule views accumulated after paging"}}
                main {check(tagged(row(id,20))!!.getGlobalVisibleRect(android.graphics.Rect())){"Paging left the received rules outside viewport"}}
                main {tagged("subscription-routing-prev-rules-$id")!!.performClick()};await(row(id,0))
                main {
                    check(tagged(row(id,21))==null)
                    check(views(tagged(row(id,14))!!).filterIsInstance<TextView>().any {it.text=="Riot Games"})
                }
                main {tagged("subscription-routing-rule-open-$id-0")!!.performClick()};await("subscription-routing-condition")
                main {
                    val root=roots().first {it.findViewWithTag<View>("subscription-routing-condition")!=null}
                    val texts=views(root).filterIsInstance<TextView>().map {it.text.toString()}
                    check(texts.containsAll(listOf("Действие","Условия совпадения","Блок","geosite:win-spy")))
                }
                close("subscription-routing-condition");toggle(id)
                if(theme==HomeUiTheme.Mode.DARK) {
                    toggle(missingId)
                    main {check(views(tagged("subscription-routing-body-$missingId")!!).filterIsInstance<TextView>().none {it.text.startsWith("Получены:")})}
                    reveal(missingId);capture("missing");toggle(missingId)
                    val revision=host.routing.presentationRevision()
                    var cached:View?=null;main {cached=tagged("routing-content")}
                    receive("RoscomVPN refreshed")
                    main {host.render()};await(sourceTag)
                    main {
                        check(tagged("routing-content")===cached){"Local routing cache was not reused"}
                    }
                    toggle(id);await(row(id,0))
                    main {check(views(tagged("subscription-routing-body-$id")!!).filterIsInstance<TextView>().any {it.text.contains("refreshed")})}
                    toggle(id)
                    check(host.routing.presentationRevision()==revision){"Viewing provider rules changed local routes"}
                    receive("RoscomVPN UI")
                }
                results.add("${theme.key}: grouped compact rules, edit controls, DNS, scroll, pagination/details PASS")
            }
            main {HomeUiTheme.editMode(prefs,HomeUiTheme.Mode.DARK).putBoolean(EdgePanelAppearance.CLASSIC_PINNED,true).commit();host.applyUserThemeColors()}
            await("subscription-routing-source-$id")
            lateinit var pinnedSourceWidth:Pair<Int,Int>
            main {
                val source=tagged("subscription-routing-source-$id")!!;val location=IntArray(2).also(source::getLocationOnScreen)
                pinnedSourceWidth=location[0] to source.width
                prefs.edit().putBoolean(EdgePanelAppearance.CLASSIC_PINNED,false).commit();host.applyUserThemeColors()
            }
            await("subscription-routing-source-$id")
            main {
                val source=tagged("subscription-routing-source-$id")!!;val location=IntArray(2).also(source::getLocationOnScreen)
                val inset=host.dp(EdgePanelAppearance.width(prefs))
                val left=if(EdgePanelAppearance.left(prefs))inset else 0
                check(kotlin.math.abs(source.width-pinnedSourceWidth.second-inset)<=1&&
                    kotlin.math.abs(pinnedSourceWidth.first-location[0]-left)<=1) {
                    "Pinned source-card inset: before=$pinnedSourceWidth after=${location[0] to source.width} expected=$inset left=$left"
                }
            }
            results.add("Pinned side panel reserves selected width without overlapping source cards PASS")
            val linked=JSONObject().put("tag","mcrf-import-0").put("behavior","domain").put("format","text")
                .put("payload",JSONArray((0 until 1000).map {"inline-$it.test"}))
            val linkedRule=JSONObject().put("id","inline").put("name","Встроенный список").put("text","").put("mode","addresses").put("target","direct").put("enabled",true)
                .put("nativeMatch",JSONObject().put("rule_set",JSONArray().put("mcrf-import-0")))
            val linkedSettings=JSONObject().put("rules",JSONArray().put(linkedRule)).put("defaultTarget","proxy").put("globalDns",DnsConfig.defaults())
                .put("geoData",GeoDataConfig.defaults().put("ruleProviders",JSONArray().put(linked)).put("cacheNamespace","profile-"+"0".repeat(32)))
            host.catalogue.importFetched("",mapOf(url to SubscriptionClient.Downloaded(listOf(node),JSONObject().put("routing",JSONObject().put("name","Список UI").put("settings",linkedSettings)))))
            main {host.render()};await("subscription-routing-source-$id")
            toggle(id);await("subscription-routing-lists-open")
            main {tagged("subscription-routing-lists-open")!!.performClick()};await("subscription-routing-list-mcrf-import-0")
            main {tagged("subscription-routing-list-mcrf-import-0")!!.performClick()};await("subscription-routing-condition")
            main {check((tagged("subscription-routing-condition") as TextView).text.contains("inline-0.test"))}
            repeat(5) {main {
                val root=roots().first {it.findViewWithTag<View>("subscription-routing-condition")!=null}
                val next=root.findViewById<View>(android.R.id.button1);if(next.isEnabled)next.performClick()
            }}
            main {check((tagged("subscription-routing-condition") as TextView).text.contains("inline-999.test"))}
            close("subscription-routing-condition");close("subscription-routing-lists");toggle(id)
            receive("RoscomVPN UI")
            results.add("Linked inline list: full 1000 conditions accessible through text pagination PASS")
            main {host.render()}
            await("subscription-routing-source-$id")
            toggle(id)
            val enabledTag="received-rules-enabled-$id-0"
            await(enabledTag)
            main {
                check((tagged(enabledTag) as android.widget.Switch).isChecked)
                tagged(enabledTag)!!.performClick()
            }
            val editDeadline=SystemClock.elapsedRealtime()+20000
            fun savedLocal()=host.catalogue.subscriptions().single {it.getString("id")==id}
            while(!SubscriptionRulePolicy.locallyEdited(savedLocal())&&SystemClock.elapsedRealtime()<editDeadline)Thread.sleep(60)
            check(SubscriptionRulePolicy.locallyEdited(savedLocal())) {"Provider toggle was not persisted as a local edit"}
            val editedSettings=requireNotNull(SubscriptionRulePolicy.effective(savedLocal())).getJSONObject("settings")
            check(!editedSettings.getJSONObject("geoData").getJSONArray("providerRules").getJSONObject(0).getBoolean("enabled"))
            await("received-rules-edit-$id-0")
            main {tagged("received-rules-edit-$id-0")!!.performClick()}
            await("route-native-name")
            var closedHeight=0
            main {
                val root=roots().first {it.findViewWithTag<View>("route-native-name")!=null}
                closedHeight=root.height
                check(tagged("route-native-match-open")!!.foreground!=null)
            }
            main {tagged("route-native-match-open")!!.performClick()}
            await("route-native-match")
            Thread.sleep(180)
            main {check(tagged("route-native-condition-panel")!!.isShown);tagged("route-native-match-open")!!.performClick()}
            Thread.sleep(220)
            main {
                val root=roots().first {it.findViewWithTag<View>("route-native-name")!=null}
                check(!tagged("route-native-condition-panel")!!.isShown)
                check(kotlin.math.abs(root.height-closedHeight)<=host.dp(16)){"Collapsed editor retained expanded height"}
                tagged("route-native-match-open")!!.performClick()
            }
            main {
                val match=tagged("route-native-match") as android.widget.EditText
                check(match.text.toString().lines()==listOf("geosite:win-spy","geosite:torrent","geosite:category-ads"))
                match.setText("geosite:win-spy\ngeosite:category-ads")
                tagged("routing-editor-save")!!.performClick()
            }
            val expected="""["mcrf-geo-0","mcrf-geo-2"]"""
            fun savedReferences()=requireNotNull(SubscriptionRulePolicy.effective(savedLocal())).getJSONObject("settings")
                .getJSONObject("geoData").getJSONArray("providerRules").getJSONObject(0).getJSONObject("nativeMatch").getJSONArray("rule_set").toString()
            val conditionDeadline=SystemClock.elapsedRealtime()+20000
            while(savedReferences()!=expected&&SystemClock.elapsedRealtime()<conditionDeadline)Thread.sleep(60)
            check(savedReferences()==expected){"Editing geodata conditions did not preserve indexes and order"}
            results.add("Provider rule toggle persisted locally. Geodata conditions edit through category names and preserve stored bindings PASS")
            await("received-rules-settings")
            main {tagged("received-rules-settings")!!.performClick()}
            await("received-settings-target")
            main {
                val control=tagged("received-settings-target") as android.widget.Spinner
                control.setSelection(2)
                check(tagged("received-global-dns-provider")!=null)
                tagged("received-settings-save")!!.performClick()
            }
            val defaultsDeadline=SystemClock.elapsedRealtime()+12000
            fun savedTarget()=requireNotNull(SubscriptionRulePolicy.effective(savedLocal())).getJSONObject("settings").getString("defaultTarget")
            while(savedTarget()!="block"&&SystemClock.elapsedRealtime()<defaultsDeadline)Thread.sleep(60)
            check(savedTarget()=="block"&&savedReferences()==expected){"Group defaults edit lost stored rules"}
            results.add("Native editor collapse restored original height. Group default target saved on the subscription and left its rule edited earlier intact PASS")
            val existingHappId=host.catalogue.subscriptions().firstOrNull {
                runCatching {java.net.URI(it.getString("url")).host=="13.140.9.158"}.getOrDefault(false)
            }?.optString("id")?.takeIf(String::isNotBlank)
            if(existingHappId!=null) {
                main {
                    host.navigate(ClientSettingsNavigation.ROOT)
                    host.navigate(ClientSettingsNavigation.ROUTES)
                }
                await("subscription-routing-source-$existingHappId")
                reveal(existingHappId,true)
                toggle(existingHappId)
                await(row(existingHappId,0))
                main {
                    val group=checkNotNull(tagged("subscription-routing-group-$existingHappId"))
                    check(views(group).filterIsInstance<TextView>().any {it.text.toString().contains("Riot",true)})
                }
                results.add("Existing Happ subscription: Riot rule title visible in the saved source PASS")
            }
            main {prefs.edit().putString(ExperienceModeStore.KEY,ExperienceMode.SIMPLE.id).commit();host.applyUserThemeColors();host.navigate(ClientSettingsNavigation.ROUTES)}
            await("simple-routing-apps");await("subscription-routing-source-$id");reveal(id,true);capture("simple-sources")
            results.add("Simple UI PASS; metadata refresh bypasses local cache without editing local routes")
            report.putString("result",results.joinToString("\n"));code=Activity.RESULT_OK
        }catch(error:Throwable){val out=java.io.StringWriter();error.printStackTrace(java.io.PrintWriter(out));report.putString("failure",out.toString())}
        finally {
            main {
                roots().asReversed().filter {it.findViewWithTag<View>("subscription-routing-condition")!=null||it.findViewWithTag<View>("subscription-routing-profile")!=null||it.findViewWithTag<View>("subscription-routing-lists")!=null}.forEach {it.findViewById<View>(android.R.id.button2)?.performClick()}
            }
            activity?.let {host->
                owned.forEach(host.catalogue::removeSubscription)
                prefs.edit().putString(ExperienceModeStore.KEY,ExperienceMode.EXPERT.id).commit()
                originalRoutingGroup?.let { group ->
                    host.routing.save(host.routing.snapshot().apply {
                        RoutingGroups.select(this,RoutingGroups.ids.first())
                        val rules=getJSONArray("rules")
                        for(i in rules.length()-1 downTo 0)if(rules.getJSONObject(i).optString("id") in setOf(manualId,dragTargetId))rules.remove(i)
                        RoutingGroups.select(this,group)
                    })
                }
            }
            main {prefs.edit().apply {keys.forEach(::remove);remove("receivedRoutingCollapsed");before.forEach {(k,v)->when(v){is String->putString(k,v);is Boolean->putBoolean(k,v)}}}.commit();activity?.applyUserThemeColors()}
        }
        finish(code,report)
    }
}
