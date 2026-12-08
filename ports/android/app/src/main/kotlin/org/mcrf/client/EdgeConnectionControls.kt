package org.mcrf.client

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch

/** In-app edge tab: never a system overlay and never a second service/session owner. */
class EdgeConnectionControls(private val activity:MainActivity, private val telegram:TelegramBridge, connection:(Boolean,Boolean)->Unit):LinearLayout(activity) {
    private var downX=0f
    private var downY=0f
    private var startY=0f
    private var dragging=false
    private var gestureLeft=false
    private var gestureCollapsed=false
    private val pinned=activity.isEdgePanelPinned()
    private val panelWidth=EdgePanelAppearance.width(activity.prefs)
    private val panelScale=panelWidth/64f
    private fun scaledDp(value:Int)=kotlin.math.round(activity.dp(value)*panelScale).toInt()
    private val orbit=activity.orbitEnabled()
    private val gradientBackground=orbit&&HomeUiTheme.amoledGradient
    private val dividerColor=if(orbit)0x40363547 else Loft.LINE
    internal val particleEye=AppearanceMotion.eye(activity)
    private val lockedOpen get()=pinned
    private val collapsed:Boolean
        get()=!lockedOpen&&when {
            activity.dashboardLayout()->activity.dashboardEdgeCollapsed
            orbit->activity.prefs.getBoolean(EdgePanelAppearance.ORBIT_COLLAPSED,false)
            else->activity.edgeConnectionState.collapsed
        }
    private var left=EdgePanelAppearance.left(activity.prefs)
    private lateinit var expandedSurface:GradientDrawable
    private val collapsedSurface by lazy {GradientDrawable().apply {
        setColor(if(orbit)0xff0b0a10.toInt()else Loft.SURFACE)
        setStroke(activity.dp(1),if(orbit)0x50363547 else Loft.LINE)
    }}
    private val content=LinearLayout(activity).apply {orientation=VERTICAL;gravity=Gravity.CENTER_HORIZONTAL}
    internal fun editContent()=content
    private fun scrollView()=findViewWithTag<ScrollView>(if(pinned)"edge-pinned-scroll"else"edge-overlay-scroll")
    private var pendingScroll:Int?=null
    internal fun scrollOffset()=pendingScroll?:scrollView()?.scrollY?:0
    internal fun restoreScroll(y:Int){
        if(y<=0)return
        val scroll=scrollView()?:return
        pendingScroll=y
        scroll.viewTreeObserver.addOnPreDrawListener(object:android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw():Boolean{
                scroll.viewTreeObserver.removeOnPreDrawListener(this)
                scroll.scrollTo(0,y);pendingScroll=null
                return true
            }
        })
    }
    private fun handle(label:String)=Button(activity).apply {
        text=label;textSize=20f;isAllCaps=false;setTextColor(Loft.ACCENT)
        minWidth=0;minimumWidth=0;minHeight=0;minimumHeight=0;setPadding(0,0,0,0)
        background=activity.flat(android.graphics.Color.TRANSPARENT,12,0)
    }
    private val hide=handle("›").apply {
        tag="edge-hide";contentDescription="Скрыть панель подключения"
        setOnClickListener {setCollapsed(true)}
    }
    private val restore=handle("‹").apply {
        textSize=20f*panelScale
        tag="edge-restore";contentDescription="Показать панель подключения"
        setOnClickListener {setCollapsed(false)}
    }
    private fun surface(){
        val chosen=if(collapsed)collapsedSurface else expandedSurface
        if(background!==chosen)background=chosen
        elevation=activity.dp(if(orbit||collapsed)0 else 4).toFloat()
        if(orbit||collapsed)chosen.cornerRadii=(if(left)floatArrayOf(0f,0f,16f,16f,16f,16f,0f,0f) else floatArrayOf(16f,16f,0f,0f,0f,0f,16f,16f)).map{activity.dp(it.toInt()).toFloat()}.toFloatArray()
        hide.text=if(left)"‹"else"›";restore.text=if(left)"›"else"‹"
    }
    private fun place(rawX:Float, top:Float,save:Boolean){
        val host=parent as? android.view.View?:return
        val location=IntArray(2);host.getLocationOnScreen(location)
        left=if(pinned)EdgePanelAppearance.left(activity.prefs)else rawX-location[0]<host.width/2f
        val available=(host.height-height).coerceAtLeast(0)
        val y=top.coerceIn(0f,available.toFloat())
        val edge=if(left)Gravity.LEFT else Gravity.RIGHT
        val alignment=(if(collapsed)Gravity.TOP else Gravity.CENTER_VERTICAL) or edge
        val margin=if(collapsed)y.toInt() else 0
        val params=layoutParams as FrameLayout.LayoutParams
        if(params.gravity!=alignment||params.topMargin!=margin){
            params.gravity=alignment;params.topMargin=margin;layoutParams=params
        }
        surface()
        if(save)activity.prefs.edit().putBoolean("edgeLeft",left).apply {
            if(collapsed)putFloat("edgeY",if(available==0)0.5f else y/available)
        }.apply()
    }
    private fun rememberedPosition(){
        // A pinned panel is vertically centered by the host and only changes side.
        if(pinned)return
        val host=parent as? android.view.View?:return
        val location=IntArray(2);host.getLocationOnScreen(location)
        place(location[0]+if(left)0f else host.width.toFloat(),(host.height-height).coerceAtLeast(0)*activity.prefs.getFloat("edgeY",0.5f).coerceIn(0f,1f),false)
    }
    private fun setCollapsed(value:Boolean){
        if(lockedOpen)return
        when {
            activity.dashboardLayout()->activity.dashboardEdgeCollapsed=value
            orbit->activity.prefs.edit().putBoolean(EdgePanelAppearance.ORBIT_COLLAPSED,value).apply()
            else->activity.edgeConnectionState.collapsed=value
        }
        renderCollapsed();post {rememberedPosition()}
    }
    private fun renderCollapsed(){
        content.visibility=if(collapsed)View.GONE else View.VISIBLE
        findViewWithTag<ScrollView>("edge-overlay-scroll")?.visibility=if(collapsed)View.GONE else View.VISIBLE
        restore.visibility=if(collapsed)View.VISIBLE else View.GONE
        hide.visibility=if(lockedOpen)View.GONE else View.VISIBLE
        setPadding(if(collapsed)0 else scaledDp(7),if(collapsed)0 else scaledDp(8),if(collapsed)0 else scaledDp(7),if(collapsed)0 else scaledDp(8))
        (layoutParams as? FrameLayout.LayoutParams)?.let {
            it.width=if(collapsed)scaledDp(28)else activity.dp(panelWidth)
            if(!collapsed){
                it.gravity=Gravity.CENTER_VERTICAL or if(left)Gravity.LEFT else Gravity.RIGHT
                it.topMargin=0
            }
            layoutParams=it
        }
        contentDescription=when {
            collapsed->"Панель подключения скрыта. Нажмите стрелку или смахните от края, чтобы открыть."
            lockedOpen->"Панель подключения. Смахните в сторону другого края, чтобы переместить."
            else->"Панель подключения. Смахните к краю, чтобы скрыть."
        }
        surface()
    }
    override fun onAttachedToWindow(){super.onAttachedToWindow();renderCollapsed();post {rememberedPosition()}}
    private fun begin(event:MotionEvent){
        downX=event.rawX;downY=event.rawY;startY=top.toFloat();dragging=false
        gestureLeft=left;gestureCollapsed=collapsed
    }
    override fun onInterceptTouchEvent(event:MotionEvent):Boolean {
        if(event.actionMasked==MotionEvent.ACTION_DOWN)begin(event)
        if(event.actionMasked==MotionEvent.ACTION_MOVE&&!scrollingControls(event)&&dragStarted(event)){
            dragging=true;parent.requestDisallowInterceptTouchEvent(true);return true
        }
        return super.onInterceptTouchEvent(event)
    }
    private fun scrollingControls(event:MotionEvent):Boolean {
        if(gestureCollapsed)return false
        val dy=event.rawY-downY
        return kotlin.math.abs(event.rawX-downX)<=kotlin.math.abs(dy)*1.25f&&
            scrollView()?.canScrollVertically(if(dy<0)1 else -1)==true
    }
    private fun dragStarted(event:MotionEvent):Boolean {
        val dx=kotlin.math.abs(event.rawX-downX)
        val dy=kotlin.math.abs(event.rawY-downY)
        val slop=ViewConfiguration.get(context).scaledTouchSlop
        return if(!gestureCollapsed)dx>slop&&dx>dy*1.25f else kotlin.math.hypot(dx,dy)>slop
    }
    override fun onTouchEvent(event:MotionEvent):Boolean {
        if(event.actionMasked==MotionEvent.ACTION_DOWN){begin(event);return true}
        if(event.actionMasked==MotionEvent.ACTION_MOVE&&!dragging&&dragStarted(event)){dragging=true;parent.requestDisallowInterceptTouchEvent(true)}
        if(!dragging)return super.onTouchEvent(event)
        if(pinned){
            val dx=event.rawX-downX
            val towardsOther=if(gestureLeft)dx>0 else dx<0
            when(event.actionMasked){
                MotionEvent.ACTION_MOVE->translationX=if(towardsOther)dx else 0f
                MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL->{
                    translationX=0f;dragging=false;parent.requestDisallowInterceptTouchEvent(false)
                    if(event.actionMasked==MotionEvent.ACTION_UP&&towardsOther&&kotlin.math.abs(dx)>=activity.dp(48)){
                        activity.prefs.edit().putBoolean("edgeLeft",!gestureLeft).apply()
                        activity.render()
                    }
                }
            }
            return true
        }
        when(event.actionMasked){MotionEvent.ACTION_MOVE->place(event.rawX,startY+event.rawY-downY,false)
            MotionEvent.ACTION_UP->{
                when(if(lockedOpen)EdgePanelGesture.Action.MOVE else EdgePanelGesture.finish(gestureLeft,gestureCollapsed,event.rawX-downX,event.rawY-downY,activity.dp(24).toFloat())){
                    EdgePanelGesture.Action.HIDE->{left=gestureLeft;setCollapsed(true)}
                    EdgePanelGesture.Action.SHOW->{left=gestureLeft;setCollapsed(false)}
                    EdgePanelGesture.Action.MOVE->place(event.rawX,startY+event.rawY-downY,true)
                }
                dragging=false;parent.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_CANCEL->{left=gestureLeft;rememberedPosition();dragging=false;parent.requestDisallowInterceptTouchEvent(false)}}
        return true
    }
    override fun onInitializeAccessibilityNodeInfo(info:AccessibilityNodeInfo){
        super.onInitializeAccessibilityNodeInfo(info)
        if(!collapsed&&!lockedOpen)info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS)
    }
    override fun performAccessibilityAction(action:Int,args:android.os.Bundle?):Boolean {
        if(action==AccessibilityNodeInfo.ACTION_DISMISS&&!collapsed&&!lockedOpen){setCollapsed(true);return true}
        return super.performAccessibilityAction(action,args)
    }
    private val vpnLabel=activity.text("VPN",10,if(activity.orbitEnabled())android.graphics.Color.WHITE else Loft.MUTED).apply {gravity=Gravity.CENTER;setSingleLine(true)}
    private val whitelistLabel=activity.text("БС",10,Loft.MUTED).apply {gravity=Gravity.CENTER;setSingleLine(true);contentDescription="Белые списки"}
    private val whitelistDivider=View(activity).apply {setBackgroundColor(dividerColor)}
    private val tgLabel=activity.text("TG WS",10,Loft.MUTED).apply {gravity=Gravity.CENTER}
    private val tgDivider=View(activity).apply {setBackgroundColor(dividerColor)}
    private val connectionStyle = ToggleConnectionButton.selectedStyle(activity, sidebar = true)
    val vpn: ToggleConnectionButton = ToggleConnectionButton(activity, { connection(false, wantsConnection(false)) }, connectionStyle, gradientTrack=gradientBackground, sidebar=true)
        .apply { tag = "edge-vpn" }
    val whitelist: ToggleConnectionButton = ToggleConnectionButton(activity, { connection(true, wantsConnection(true)) }, connectionStyle, gradientTrack=gradientBackground, sidebar=true)
        .apply { tag = "edge-whitelists" }
    val tg = ToggleConnectionButton(activity, {
        try {
            telegram.setEnabled(!telegram.state.wanted)
        } catch (_: Exception) {
            updateTelegram()
            activity.alert("TG WS", "Не удалось изменить состояние прокси.")
        }
    }, connectionStyle, gradientTrack=gradientBackground, sidebar=true).apply { tag = "edge-telegram" }
    private fun wantsConnection(whitelists: Boolean) = !(if (whitelists) whitelist else vpn).isChecked
    private val autoDivider=View(activity).apply {setBackgroundColor(dividerColor)}
    private val autoSettings=activity.button("Авто",false).apply {
        tag="edge-auto-settings";DropdownStyle.value(activity,this)
        minWidth=0;minimumWidth=0;setPadding(activity.dp(2),0,activity.dp(2),0)
        setSingleLine(true);setAutoSizeTextTypeUniformWithConfiguration(9,12,1,android.util.TypedValue.COMPLEX_UNIT_SP)
        setCompoundDrawablesRelative(null,null,activity.icon("down",Loft.MUTED).apply {setBounds(0,0,activity.dp(8),activity.dp(8))},null)
        setOnClickListener {AutoControlsUi.showCombinedSettings(activity)}
    }
    private val autoSelectionEnd=View(activity).apply {setBackgroundColor(dividerColor)}
    private val routes=activity.iconButton("routes","Группа маршрутов",20).apply {
        tag="edge-routing-group";minWidth=0;minimumWidth=0;setPadding(0,0,0,0)
        setOnClickListener {RoutingGroupsUi.choose(activity,it)}
    }
    private val modeDivider=View(activity).apply {setBackgroundColor(dividerColor)}
    private val modeSwitch=ModeSwitch(activity,activity.prefs.getBoolean("tun",true),
        java.util.function.Consumer(activity::changeMode),listOf("VPN","Прокси"),listOf("shield","proxy"),compact=true,vertical=true)
        .apply {tag="edge-vpn-proxy-mode"}

    private fun action(icon:String,label:String,click:()->Unit)=activity.iconButton(icon,label,20).apply {
        tag="edge-action-$icon"
        setOnClickListener {click()}
    }
    private val paste=action("clipboard","Вставить из буфера",activity::importFromClipboard).apply {
        activity.addConnectionOptionsTo(this)
    }
    private val ping=action("ping","Проверить задержку серверов",activity::measureEdgeServers).apply {
        PingDeadline.bind(activity,this)
    }
    private val telegramSetup=action("telegram","Добавить в TG Proxy",activity::openEdgeTelegram)
    private val hiddenServers=action("eye-off","Показать скрытые серверы",activity::openEdgeHiddenServers)
    private val refresh=action("refresh","Обновить подписки · удерживайте для настройки автообновления",activity::refreshSubscriptions).apply {
        setOnLongClickListener {anchor->SubscriptionGroupingRefreshUi.chooseInterval(activity,anchor){}}
    }
    private val vk=action("vk","Настройки VK Turn"){activity.navigate(ClientSettingsNavigation.VK)}
    private val warp=action("warp","WARP · добавить сервер"){activity.navigate("WARP")}

    private fun addActions(){
        addPanelDivider()
        val actions=listOf(paste,ping,refresh,vk,telegramSetup,warp,hiddenServers)
        actions.forEach {content.addView(it,LayoutParams(activity.dp(48),activity.dp(48)))}
    }

    private fun addPanelDivider(){
        content.addView(View(activity).apply {setBackgroundColor(dividerColor)},LayoutParams(-1,activity.dp(1)).apply {
            topMargin=activity.dp(5);bottomMargin=activity.dp(5)
        })
    }
    init {
        tag="connection-edge"
        orientation=VERTICAL;gravity=Gravity.CENTER_HORIZONTAL;elevation=activity.dp(if(orbit)0 else 4).toFloat()
        setPadding(scaledDp(7),scaledDp(8),scaledDp(7),scaledDp(8))
        val theme=HomeUiTheme.palette(Loft.dark)
        val standardColors=if(Loft.dark)intArrayOf(
            Loft.mix(theme.surface,theme.end,.42f),
            Loft.mix(theme.surface,theme.end,.75f),
            theme.end
        )else intArrayOf(Loft.SURFACE,Loft.FIELD)
        expandedSurface=(if(gradientBackground)HomeUiTheme.gradient() else
            GradientDrawable(GradientDrawable.Orientation.TL_BR,
                if(orbit)intArrayOf(0xff0b0a10.toInt(),0xff030305.toInt())else standardColors)).apply {
            setStroke(activity.dp(1),if(orbit)0x50363547 else Loft.LINE)
            if(!orbit)cornerRadius=activity.dp(16).toFloat()
        }
        val viewport=ScrollView(activity).apply {
            tag=if(pinned)"edge-pinned-scroll" else "edge-overlay-scroll"
            isVerticalScrollBarEnabled=false;overScrollMode=View.OVER_SCROLL_NEVER
            // A real child transform keeps drawing, hit testing and accessibility
            // bounds together. The wrapper reports the scaled scroll extent.
            addView(object:FrameLayout(activity){
                init {clipChildren=false;clipToPadding=false;addView(content)}
                override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int){
                    val available=View.MeasureSpec.getSize(widthMeasureSpec)
                    val canonicalWidth=kotlin.math.round(available/panelScale).toInt().coerceAtLeast(1)
                    content.measure(View.MeasureSpec.makeMeasureSpec(canonicalWidth,View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
                    content.pivotX=0f;content.pivotY=0f
                    content.scaleX=panelScale;content.scaleY=panelScale
                    setMeasuredDimension(available,kotlin.math.ceil(content.measuredHeight*panelScale).toInt())
                }
                override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int){
                    content.layout(0,0,content.measuredWidth,content.measuredHeight)
                }
            })
        }
        addView(viewport,LayoutParams(-1,-2))
        addView(restore,LayoutParams(-1,scaledDp(72)))
        content.addView(hide,LayoutParams(-1,activity.dp(24)))
        fun connectionSlot() = LayoutParams(activity.dp(ToggleConnectionButton.COMPACT_WIDTH_DP), activity.dp(ToggleConnectionButton.COMPACT_HEIGHT_DP))
        content.addView(vpnLabel,LayoutParams(-1,-2));content.addView(vpn,connectionSlot())
        content.addView(whitelistDivider,LayoutParams(-1,activity.dp(1)).apply {topMargin=activity.dp(3);bottomMargin=activity.dp(7)})
        content.addView(whitelistLabel,LayoutParams(-1,-2));content.addView(whitelist,connectionSlot())
        content.addView(modeDivider,LayoutParams(-1,activity.dp(1)).apply {
            topMargin=activity.dp(5);bottomMargin=activity.dp(5)
        })
        content.addView(modeSwitch,LayoutParams(-1,-2).apply {topMargin=activity.dp(6);bottomMargin=activity.dp(6)})
        updateFeatureVisibility()
        addActions()
        content.addView(tgDivider,LayoutParams(-1,activity.dp(1)).apply {topMargin=activity.dp(3);bottomMargin=activity.dp(7)})
        content.addView(tgLabel,LayoutParams(-1,-2));content.addView(tg,connectionSlot())
        particleEye?.let { content.addView(it, LayoutParams(activity.dp(48), activity.dp(48))) }
        content.addView(autoDivider,LayoutParams(-1,activity.dp(1)).apply {topMargin=activity.dp(3);bottomMargin=activity.dp(7)})
        content.addView(autoSettings,LayoutParams(activity.dp(48),activity.dp(48)))
        content.addView(autoSelectionEnd,LayoutParams(-1,activity.dp(1)).apply {topMargin=activity.dp(3);bottomMargin=activity.dp(7)})
        content.addView(routes,LayoutParams(activity.dp(48),activity.dp(48)).apply {topMargin=activity.dp(4)})
        listOf(vpn,whitelist,tg).forEach { it.minimumHeight = activity.dp(ToggleConnectionButton.COMPACT_HEIGHT_DP) }
        renderCollapsed();updateTelegram();updateAutoDetection();updateAutoSelection()
    }
    fun updateFeatureVisibility() {
        val features=UsageFeaturesUi.selected(activity)
        val showMode=UsageFeatures.showModeSwitch(features)
        modeSwitch.visibility=if(showMode)View.VISIBLE else View.GONE
        modeDivider.visibility=modeSwitch.visibility
    }
    fun updateConnection(running:Boolean,pending:Boolean,enabled:Boolean,vpnMode:Boolean,runningWhitelists:Boolean,pendingWhitelists:Boolean?=null) {
        val vpnChecked=EdgeConnectionState.indicator(false,running,pending,runningWhitelists,pendingWhitelists)
        val whitelistChecked=EdgeConnectionState.indicator(true,running,pending,runningWhitelists,pendingWhitelists)
        val unified=activity.mergedConnections()
        val vpnOn = if (unified) vpnChecked || whitelistChecked else vpnChecked
        vpn.state(vpnOn, pending && vpnOn, enabled, vpnOn, false,
            "${if(vpnMode)"VPN" else "Прокси"} · ${if(vpnOn)"отключить" else "подключить"}")
        whitelist.state(whitelistChecked, pending && whitelistChecked, enabled, whitelistChecked, false,
            "Белые списки · ${if(whitelistChecked)"отключить" else "подключить"}")
        vpnLabel.text=if(pending&&vpn.isChecked)"…" else if(unified||vpnMode)"VPN" else "ПРОКСИ"
        whitelistLabel.text=if(pending&&whitelistChecked)"…"else"БС"
        updateFeatureVisibility()
        modeSwitch.setMode(vpnMode,true)
        modeSwitch.setAvailable(enabled)
        val visible=UsageFeatures.Feature.WHITELIST in UsageFeaturesUi.selected(activity)||whitelistChecked
        listOf(whitelist,whitelistLabel,whitelistDivider).forEach {it.visibility=if(visible)View.VISIBLE else View.GONE}
        applyAppearance()
    }
    fun updateTelegram(){
        val wanted = telegram.state.wanted
        tg.state(wanted, false, true, wanted, false, "TG WS · ${if(wanted)"выключить" else "включить"}")
        val features=UsageFeaturesUi.selected(activity)
        val visible=UsageFeatures.telegram(features,telegram.state.wanted,telegram.state.running)
        listOf(tg,tgLabel,tgDivider).forEach {it.visibility=if(visible)View.VISIBLE else View.GONE}
        applyAppearance()
    }
    fun updateAutoDetection(){
        updateAutoSelection();applyAppearance()
    }
    fun updateAutoSelection(){
        autoSettings.contentDescription="Авто · Автовыбор: ${if(AutoControlsUi.mode(activity)!=BsAutoSelectionPolicy.OFF)"включён"else"выключен"} · Автоопределение БС: ${if(activity.prefs.getBoolean(BsDetectionMonitor.KEY,false))"включено"else"выключено"}"
    }
    fun hasVisibleItems()=lockedOpen||orbit||!EdgePanelAppearance.hidden(activity.prefs)
    fun applyAppearance(){
        val observed=listOf(vpn,vpnLabel,whitelist,whitelistLabel,whitelistDivider,tg,tgLabel,tgDivider,autoSettings,autoDivider,routes,paste,ping,refresh,vk,telegramSetup,warp,hiddenServers,autoSelectionEnd)
        val before=observed.map {it.visibility}
        val features=UsageFeaturesUi.selected(activity)
        val ordinary=UsageFeatures.visible("Главная",features)
        val serverActions=ordinary||UsageFeatures.whitelists(features)
        listOf(paste,ping,refresh).forEach {it.visibility=if(serverActions)View.VISIBLE else View.GONE}
        telegramSetup.visibility=if(UsageFeatures.Feature.TGWS in features)View.VISIBLE else View.GONE
        warp.visibility=if(UsageFeatures.Feature.WARP in features && activity.showWarpTools())View.VISIBLE else View.GONE
        hiddenServers.visibility=if(serverActions&&ServerVisibility.hidden(activity).isNotEmpty())View.VISIBLE else View.GONE
        fun show(key:String,available:Boolean,views:List<View>){val visible=EdgePanelAppearance.shown(activity.prefs,key)&&available;views.forEach {it.visibility=if(visible)View.VISIBLE else View.GONE}}
        show("edgeShowVpn",true,listOf(vpn,vpnLabel))
        if(lockedOpen||activity.mergedConnections()){vpn.visibility=View.VISIBLE;vpnLabel.visibility=View.VISIBLE}
        show("edgeShowBs",!activity.mergedConnections()&&(UsageFeatures.Feature.WHITELIST in features||whitelist.isChecked),listOf(whitelist,whitelistLabel,whitelistDivider))
        show(EdgePanelAppearance.TELEGRAM,UsageFeatures.telegram(features,telegram.state.wanted,telegram.state.running),listOf(tg,tgLabel,tgDivider))
        show(EdgePanelAppearance.AUTO,serverActions,listOf(autoSettings,autoDivider,autoSelectionEnd))
        show("edgeShowRoutes",ExperienceModeStore(activity).load()==ExperienceMode.EXPERT,listOf(routes))
        vk.visibility=if(UsageFeatures.visible(ClientSettingsNavigation.VK,features))View.VISIBLE else View.GONE
        visibility=if(hasVisibleItems())View.VISIBLE else View.GONE
        activity.enforceConstructorVisibility()
        if(before!=observed.map {it.visibility})post {rememberedPosition()}
    }
}
