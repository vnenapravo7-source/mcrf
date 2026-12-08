package org.mcrf.client

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalTime
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.pow

/** Android Views rendering of the Material 3 Expressive shell. */
internal object DashboardUi {
    private val selectionEase=android.view.animation.PathInterpolator(.23f,1f,.32f,1f)

    fun motionEnabled(context:Context)=android.animation.ValueAnimator.areAnimatorsEnabled()&&
        android.provider.Settings.Global.getInt(context.contentResolver,"remove_animations",0)==0

    fun selectionFeedback(view:View) {
        view.performHapticFeedback(if(Build.VERSION.SDK_INT>=34)HapticFeedbackConstants.SEGMENT_TICK
            else HapticFeedbackConstants.CLOCK_TICK)
    }

    fun styleSwitch(control:android.widget.Switch) {
        val disabled=-android.R.attr.state_enabled
        val checked=android.R.attr.state_checked
        fun states(on:Int,off:Int,disabledOn:Int,disabledOff:Int)=ColorStateList(
            arrayOf(intArrayOf(disabled,checked),intArrayOf(disabled),intArrayOf(checked),intArrayOf()),
            intArrayOf(disabledOn,disabledOff,on,off)
        )
        val disabledTrack=Loft.mix(Loft.SURFACE,Loft.INK,.12f)
        val disabledInk=Loft.mix(Loft.SURFACE,Loft.INK,.38f)
        control.apply {
            trackTintList=states(Loft.ACCENT,Loft.LINE,disabledTrack,Loft.SURFACE)
            thumbTintList=states(Loft.MUTED,Loft.MUTED,disabledInk,disabledInk)
            setTextColor(ColorStateList(arrayOf(intArrayOf(disabled),intArrayOf()),intArrayOf(disabledInk,Loft.INK)))
        }
    }

    fun themeColorKeys(dark:Boolean)=if(dark)listOf("expressiveDarkPrimary","expressiveDarkSecondary")
        else listOf("expressiveLightPrimary","expressiveLightSecondary")

    fun palette(context:Context?,dark:Boolean,customColors:Boolean=true):HomeUiTheme.Palette {
        val base=if(dark)intArrayOf(0xff141218.toInt(),0xff211f26.toInt(),0xff2b2930.toInt(),0xff49454f.toInt(),
            0xffe6e0e9.toInt(),0xffcac4d0.toInt(),0xffd0bcff.toInt(),0xff4a4458.toInt(),0xff381e72.toInt())
        else intArrayOf(0xfffff7ff.toInt(),0xfff3edf7.toInt(),0xffede6f0.toInt(),0xffcac4d0.toInt(),
            0xff1d1b20.toInt(),0xff49454f.toInt(),0xff6750a4.toInt(),0xffe8def8.toInt(),Color.WHITE)
        if(context!=null&&Build.VERSION.SDK_INT>=31) {
            val colors=if(dark)intArrayOf(android.R.color.system_neutral1_900,android.R.color.system_neutral1_800,
                android.R.color.system_neutral2_800,android.R.color.system_neutral2_600,android.R.color.system_neutral1_100,
                android.R.color.system_neutral2_200,android.R.color.system_accent1_200,android.R.color.system_accent2_700,
                android.R.color.system_accent1_800)
            else intArrayOf(android.R.color.system_neutral1_10,android.R.color.system_neutral1_50,
                android.R.color.system_neutral2_100,android.R.color.system_neutral2_200,android.R.color.system_neutral1_900,
                android.R.color.system_neutral2_700,android.R.color.system_accent1_600,android.R.color.system_accent2_100,
                android.R.color.system_accent1_0)
            colors.forEachIndexed {index,id -> base[index]=context.getColor(id) }
        }
        val palette=HomeUiTheme.Palette(base[0],base[0],base[1],base[2],base[3],base[4],base[5],base[6],base[6],base[7],base[8])
        val prefs=context?.getSharedPreferences("MainActivity",Context.MODE_PRIVATE)
        if(!customColors||prefs==null)return palette
        if(prefs.getBoolean(ExpressiveWallpaper.ENABLED,false)&&prefs.getBoolean(ExpressiveWallpaper.MATCH_COLORS,true))
            ExpressiveWallpaper.colorChoice()?.let {return UserThemeColors.customize(palette,dark,it)}
        val (primaryKey,secondaryKey)=themeColorKeys(dark)
        val primary=prefs.getString(primaryKey,"").orEmpty()
        val secondary=prefs.getString(secondaryKey,"").orEmpty()
        if(primary.isBlank()&&secondary.isBlank())return palette
        val choice=UserThemeColors.Choice(
            runCatching {UserThemeColors.parse(primary)}.getOrDefault(palette.accent),
            runCatching {UserThemeColors.parse(secondary)}.getOrDefault(palette.selected))
        return UserThemeColors.customize(palette,dark,choice)
    }

    fun surface(activity:MainActivity,color:Int,radius:Int)=GradientDrawable().apply {
        setColor(color);cornerRadius=activity.dp(radius).toFloat()
    }

    fun cardSurface(activity:MainActivity,radius:Int=28)=surface(activity,cardColor(activity),radius)

    fun cardColor(activity:MainActivity,minimumOpacity:Int=0):Int=wallpaperSurface(activity,Loft.SURFACE,minimumOpacity)

    fun wallpaperSurface(activity:MainActivity,color:Int,minimumOpacity:Int=0):Int {
        if(!activity.prefs.getBoolean(ExpressiveWallpaper.ENABLED,false))return color
        val opacity=ExpressiveWallpaper.Option.SURFACE_OPACITY.read(activity.prefs).coerceAtLeast(minimumOpacity)
        return ExpressiveBackdrop.withOpacity(color,opacity)
    }

    fun clickableSurface(activity:MainActivity,color:Int,radius:Int)=RippleDrawable(
        ColorStateList.valueOf(Loft.ripple()),surface(activity,color,radius),surface(activity,Color.WHITE,radius)
    )

    fun icon(activity:MainActivity,id:Int,color:Int,size:Int)=ImageView(activity).apply {
        setImageResource(id);setColorFilter(color)
        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams=LinearLayout.LayoutParams(activity.dp(size),activity.dp(size))
    }

    private data class Tab(val id:String,val label:String,val icon:Int,val selected:Boolean,val filled:Int=icon)
    const val SETTINGS_GEAR="expressive-settings-gear"

    fun navigation(activity:MainActivity,nav:ExpressiveNavigationBar,tabs:List<NavigationTab>,page:String,
        previousSelection:String?,previousGearCenter:Float?,priorGeometry:ExpressiveNavigationBar.Geometry?,backdrop:ExpressiveBackdrop?,
        openTab:(String)->Unit,openPage:(String)->Unit,back:()->Unit):String?=with(activity) {
        nav.orientation=LinearLayout.HORIZONTAL
        nav.gravity=Gravity.CENTER
        val width=activity.expressiveNavigationWidthDp()
        val narrow=width<360
        val margin=if(narrow)8 else if(width<400)16 else 32
        val auxiliarySize=if(narrow)52 else 64
        val auxiliaryGap=if(narrow)8 else 12
        nav.setPaddingRelative(dp(margin),dp(12),dp(margin),dp(12))
        nav.removeAllViews()
        val settings=tabs.any {it.id==ClientSettingsNavigation.ROOT&&it.chosen}
        val compact=width<600
        val overHome=ConnectionAppearance.isConnection(page)||activity.expressiveWideLayout()
        val surfaceColor=if(overHome)cardColor(activity)else Loft.SURFACE
        val indicatorOpacity=when {
            backdrop!=null->ExpressiveBackdrop.intensity(prefs)
            overHome&&prefs.getBoolean(ExpressiveWallpaper.ENABLED,false)->
                ExpressiveWallpaper.Option.SURFACE_OPACITY.read(prefs)
            else->100
        }
        fun View.stylePill(clickable:Boolean=false) {
            val material=backdrop?.pill(this,surfaceColor)?:surface(activity,surfaceColor,32)
            background=if(clickable)RippleDrawable(ColorStateList.valueOf(Loft.ripple()),material,
                surface(activity,Color.WHITE,32))else material
            clipToOutline=true
            elevation=dp(3).toFloat()
            outlineAmbientShadowColor=0x0f000000
            outlineSpotShadowColor=0x1f000000
        }
        fun circle(drawable:Int,description:String,animateGear:Boolean=false,action:()->Unit)=FrameLayout(this).apply {
            stylePill(clickable=true)
            if(drawable==R.drawable.melodico_settings)tag=SETTINGS_GEAR
            contentDescription=description
            isFocusable=true
            setOnClickListener {selectionFeedback(this);action()}
            addView(icon(this@with,drawable,Loft.INK,24).apply {
                if(animateGear) {
                    rotation=120f
                    alpha=.2f
                    animate().rotation(0f).alpha(1f).setDuration(210).setInterpolator(selectionEase).start()
                }
            },FrameLayout.LayoutParams(dp(24),dp(24),Gravity.CENTER))
            accessibilityDelegate=object:View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host:View,info:AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host,info);info.className=Button::class.java.name
                }
            }
        }
        val main=tabs.filter {it.id!=ClientSettingsNavigation.ROOT}.map {tab->
            when(tab.id) {
                ClientSettingsNavigation.SERVERS -> Tab(tab.id,"VPN",R.drawable.melodico_servers,tab.chosen)
                ClientSettingsNavigation.ROUTES -> Tab(tab.id,ClientSettingsNavigation.tabTitle(tab.id),R.drawable.melodico_route,tab.chosen)
                ClientSettingsNavigation.TRAFFIC -> Tab(tab.id,"Статистика",R.drawable.melodico_stats,tab.chosen)
                else -> Tab(tab.id,"Главная",R.drawable.melodico_home,tab.chosen,R.drawable.melodico_home_fill)
            }
        }
        val categories=listOf(
            Tab(ClientSettingsNavigation.ROOT,"Основные",R.drawable.melodico_tune,
                page!=ClientSettingsNavigation.APPEARANCE),
            Tab(ClientSettingsNavigation.APPEARANCE,"Интерфейс",R.drawable.melodico_appearance,
                page==ClientSettingsNavigation.APPEARANCE,R.drawable.melodico_appearance_fill)
        )
        val group=LinearLayout(this).apply {
            orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
            stylePill()
            setPaddingRelative(dp(8),dp(8),dp(8),dp(8))
        }
        val visibleTabs=if(settings)categories else main
        val selection=visibleTabs.firstOrNull {it.selected}?.id
        val animateSelection=previousSelection!=null&&selection!=previousSelection&&nav.isInTouchMode&&motionEnabled(this)
        val faceChanged=animateSelection&&(previousSelection?.let(ExpressiveNavigationBar.settingsTabs::contains)==true)!=settings
        nav.transitionFrom(priorGeometry.takeIf {animateSelection})
        val idleWidth=if(compact)36 else 48
        val spacing=if(compact)2 else 4
        val selectedPadding=if(compact&&visibleTabs.size>=4)8 else 12
        val labelStart=if(compact)6 else 8
        val labelEnd=if(compact)2 else 4
        val labelWidth=(width-2*margin-auxiliarySize-auxiliaryGap-16-24-2*selectedPadding-
            (visibleTabs.size-1)*(idleWidth+spacing)-labelStart-labelEnd).coerceAtLeast(0)
        for((index,tab) in visibleTabs.withIndex()) {
            val cell=FrameLayout(this).apply {
                tag="expressive-tab-${tab.id}";contentDescription=tab.label
                isSelected=tab.selected;isFocusable=true
                setOnClickListener {
                    if(!tab.selected)selectionFeedback(this)
                    if(settings)openPage(tab.id)else openTab(tab.id)
                }
                val changed=animateSelection&&(tab.id==previousSelection||tab.selected)
                val fill=surface(this@with,ExpressiveBackdrop.withOpacity(Loft.selection(),indicatorOpacity),24)
                val targetAlpha=if(tab.selected)255 else 0
                fill.alpha=if(changed)255-targetAlpha else targetAlpha
                background=RippleDrawable(ColorStateList.valueOf(Loft.ripple()),fill,surface(this@with,Color.WHITE,24))
                if(changed)android.animation.ObjectAnimator.ofInt(fill,"alpha",fill.alpha,targetAlpha).apply {
                    duration=150L
                    interpolator=selectionEase
                    start()
                }
                val tint=if(tab.selected)Loft.INK else Loft.MUTED
                addView(LinearLayout(this@with).apply {
                    gravity=Gravity.CENTER
                    if(tab.selected)setPaddingRelative(dp(selectedPadding),0,dp(selectedPadding),0)
                    val target=if(tab.selected)tab.filled else tab.icon
                    val source=if(tab.selected)tab.icon else tab.filled
                    addView(FrameLayout(this@with).apply {
                        if(changed&&source!=target)addView(icon(activity,source,if(tab.selected)Loft.MUTED else Loft.INK,24).apply {
                            animate().alpha(0f).setDuration(150).setInterpolator(selectionEase).start()
                        },FrameLayout.LayoutParams(-1,-1))
                        addView(icon(activity,target,tint,24).apply {
                            if(changed&&source!=target) {
                                alpha=0f
                                animate().alpha(1f).setDuration(150).setInterpolator(selectionEase).start()
                            }
                        },FrameLayout.LayoutParams(-1,-1))
                    },LinearLayout.LayoutParams(dp(24),dp(24)))
                    if(tab.selected)addView(text(tab.label,14,tint).apply {
                        tag="expressive-active-tab-label"
                        maxLines=1;ellipsize=TextUtils.TruncateAt.END
                        maxWidth=dp(labelWidth)
                        AppTypography.applyTree(this)
                        val required=paint.measureText(tab.label)
                        if(required>maxWidth&&maxWidth>0) {
                            val scale=(maxWidth.toFloat()/required).coerceAtLeast(.68f)
                            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,textSize*scale)
                        }
                        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        if(animateSelection){
                            alpha=0f
                            translationX=dp(5).toFloat()*(if(layoutDirection==View.LAYOUT_DIRECTION_RTL)-1 else 1)
                            animate().alpha(1f).translationX(0f).setDuration(170).setInterpolator(selectionEase).start()
                        }
                    },LinearLayout.LayoutParams(-2,-2).apply {marginStart=dp(labelStart);marginEnd=dp(labelEnd)})
                    if(faceChanged) {
                        alpha=.4f
                        scaleX=.85f;scaleY=.85f
                        animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(210).setInterpolator(selectionEase).start()
                    }
                },FrameLayout.LayoutParams(-2,-1,Gravity.CENTER))
                accessibilityDelegate=object:View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(host:View,info:AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(host,info);info.className=Button::class.java.name
                    }
                }
            }
            val cellWidth=if(tab.selected)LinearLayout.LayoutParams.WRAP_CONTENT else dp(idleWidth)
            group.addView(cell,LinearLayout.LayoutParams(cellWidth,dp(48)).apply {
                if(index>0)marginStart=dp(spacing)
            })
        }
        val groupSize=LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,dp(64))
        if(settings) {
            nav.addView(circle(R.drawable.melodico_arrow_back,"Назад",action=back),
                LinearLayout.LayoutParams(dp(auxiliarySize),dp(auxiliarySize)).apply {marginEnd=dp(auxiliaryGap)})
            nav.addView(group,groupSize)
            if(faceChanged&&previousGearCenter!=null) {
                nav.viewTreeObserver.addOnPreDrawListener(object:android.view.ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw():Boolean {
                        nav.viewTreeObserver.removeOnPreDrawListener(this)
                        if(!nav.isAttachedToWindow)return true
                        val size=dp(24)
                        val left=(previousGearCenter-size/2).toInt().coerceIn(0,(nav.width-size).coerceAtLeast(0))
                        val top=(nav.height-size)/2
                        val gear=icon(this@with,R.drawable.melodico_settings,Loft.INK,24)
                        gear.layout(left,top,left+size,top+size)
                        nav.overlay.add(gear)
                        gear.animate().rotation(120f).alpha(0f).setDuration(180).setInterpolator(selectionEase)
                            .withEndAction {nav.overlay.remove(gear)}.start()
                        return true
                    }
                })
            }
        } else {
            nav.addView(group,groupSize.apply {marginEnd=dp(auxiliaryGap)})
            nav.addView(circle(R.drawable.melodico_settings,"Настройки",faceChanged) {openTab(ClientSettingsNavigation.ROOT)},
                LinearLayout.LayoutParams(dp(auxiliarySize),dp(auxiliarySize)))
        }
        selection
    }

    fun routingPreview(activity:MainActivity,page:LinearLayout,destination:String)=with(activity) {
        page.addView(RoutingPage.sections(this,destination){},space(0,12))
        if(destination==ClientSettingsNavigation.SCHEDULE) {
            page.addView(text("Загрузка профилей…",14,Loft.MUTED),space(0,12))
        }else {
            // A swipe preview must not detach the reusable editor from the current screen.
            val state=routing.presentationCache.get(routing.presentationRevision())?.state
            if(state!=null)page.addView(card().apply {
                addView(text("Группа маршрутов",12,Loft.MUTED),space(0,8))
                addView(RoutingGroupsUi.row(activity,state))
            },space(0,12))
            else page.addView(text("Загрузка маршрутов…",13,Loft.MUTED),space(0,12))
        }
    }

    fun connection(activity:MainActivity,page:LinearLayout,toggleConnection:()->Unit=activity::toggleConnection,
        dock:LinearLayout?=null,openServers:()->Unit):
        (String,ExpressivePowerButton.Phase,Boolean,Boolean)->Unit=with(activity) {
        page.gravity=Gravity.BOTTOM
        val panel=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;tag="dashboard-connection-card"}
        val greeting=when(LocalTime.now().hour) {
            in 5..11->"Доброе утро"
            in 12..16->"Добрый день"
            in 17..22->"Добрый вечер"
            else->"Доброй ночи"
        }
        val welcome=text(greeting,45,Loft.INK).apply {isAccessibilityHeading=true}
        panel.addView(welcome,space(0,16))
        val state=ConnectionCaptionView(this).apply {
            textSize=14f;maxLines=2
            setPaddingRelative(dp(12),dp(7),dp(12),dp(7))
            minimumHeight=dp(32)
            gravity=Gravity.CENTER_VERTICAL
            typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL)
            compoundDrawablePadding=dp(6)
            accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        if(EdgePanelAppearance.homeControls(prefs)){
            panel.addView(LinearLayout(this).apply {
                gravity=Gravity.CENTER_VERTICAL
                isBaselineAligned=false
                addView(FrameLayout(this@with).apply {
                    addView(state,FrameLayout.LayoutParams(-2,-2,Gravity.START or Gravity.CENTER_VERTICAL))
                },LinearLayout.LayoutParams(0,-2,1f))
                addView(homeAssistantButton(),LinearLayout.LayoutParams(dp(48),dp(48)).apply {marginStart=dp(8)})
            },LinearLayout.LayoutParams(-1,-2).apply {bottomMargin=dp(12)})
        }else panel.addView(state,LinearLayout.LayoutParams(-2,-2).apply {bottomMargin=dp(12)})
        val serverGroup=text("",12,Loft.MUTED)
        val serverTitle=text("",16,Loft.INK).apply {
            setSingleLine(true);ellipsize=TextUtils.TruncateAt.END
            typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL)
        }
        val server=LinearLayout(this).apply {
            tag="dashboard-server-picker";orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
            isFocusable=true;setOnClickListener {openServers()}
            background=clickableSurface(this@with,cardColor(this@with),28)
            setPaddingRelative(dp(16),dp(16),dp(16),dp(16))
            addView(FrameLayout(this@with).apply {
                background=surface(this@with,Loft.selection(),12)
                addView(icon(this@with,R.drawable.melodico_public,Loft.INK,24),FrameLayout.LayoutParams(dp(24),dp(24),Gravity.CENTER))
            },LinearLayout.LayoutParams(dp(40),dp(40)).apply {marginEnd=dp(16)})
            addView(LinearLayout(this@with).apply {orientation=LinearLayout.VERTICAL;addView(serverGroup);addView(serverTitle)},LinearLayout.LayoutParams(0,-2,1f))
            addView(icon(this@with,R.drawable.melodico_chevron_right,Loft.MUTED,20))
        }
        panel.addView(server,space(0,16))
        val power=ExpressivePowerButton(this,toggleConnection)
        (dock?:panel).addView(power,LinearLayout.LayoutParams(-1,dp(64)).apply {bottomMargin=dp(8)})
        page.addView(panel,space(0,0))
        var previousDark:Boolean?=null
        var previousConnected:Boolean?=null
        var previousEntries:List<ServerImport.Server>?=null
        var previousSelected:ServerImport.Server?=null
        return@with {status,phase,enabled,modeVpn ->
            val connected=phase==ExpressivePowerButton.Phase.CONNECTED
            val dark=if(prefs.getBoolean(ExpressiveWallpaper.ENABLED,false))
                ExpressiveWallpaper.darkBackdrop(activity.expressiveHomeWallpaperDim(),Loft.BACKGROUND)?:Loft.dark
            else Loft.dark
            if(previousDark!=dark) {
                previousDark=dark
                val textPalette=palette(activity,dark)
                welcome.setTextColor(textPalette.ink)
            }
            if(previousConnected!=connected) {
                previousConnected=connected
                val tint=if(connected)Loft.INK else Loft.MUTED
                state.setTextColor(tint)
                state.background=surface(activity,wallpaperSurface(activity,if(connected)Loft.selection()else Loft.SURFACE),8)
                val dot=GradientDrawable().apply {
                    shape=GradientDrawable.OVAL
                    if(connected)setColor(tint)else setStroke(dp(2),tint)
                    setBounds(0,0,dp(10),dp(10))
                }
                state.setCompoundDrawablesRelative(dot,null,null,null)
            }
            val entries=catalogue.entries()
            val running=if(connected)entries.firstOrNull {it.id==McrfVpnService.selectedId}else null
            val traffic=TrafficState.current
            val streams=if(running?.carrier?.optString("type") in setOf("csqtt","wdtt","qwdtt") &&
                traffic.turn&&traffic.streams>=0&&traffic.server==running?.name)TrafficState.streamLabel(traffic)else ""
            val caption=if(streams.isBlank())status else "$status · $streams"
            if(state.contentDescription!=caption)state.label(caption)
            val selected=running?:findSelected()
            power.submit(phase,enabled,selected!=null,modeVpn)
            if(previousEntries!==entries||previousSelected!==selected) {
                previousEntries=entries
                previousSelected=selected
                val name=selected?.let(ServerDisplay::name)
                val group=selected?.let {entry->
                    catalogue.materialServerGroups().firstOrNull {list->list.entries.any {it.id==entry.id}}?.title
                }
                serverGroup.text=if(name==null)"Добавьте сервер или подписку"else "${group?:"Подключения"} →"
                serverTitle.text=name?:"Нет серверов"
                server.contentDescription=name?.let {"Сервер: $it. Открыть список серверов"}?:"Выбрать сервер"
            }
        }
    }

    fun traffic(activity:MainActivity,page:LinearLayout,preview:Boolean=false,includeLogPreview:Boolean=true):()->Unit=with(activity) {
        val uploadColor=if(Build.VERSION.SDK_INT>=31)getColor(if(Loft.dark)android.R.color.system_accent3_200
            else android.R.color.system_accent3_600) else if(Loft.dark)0xffefb8c8.toInt() else 0xff7d5260.toInt()
        fun smallLabel(value:String,color:Int=Loft.MUTED)=text(value,12,color).apply {
            typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL)
        }
        fun chartHeader(drawable:Int,title:String,trailing:TextView?=null)=LinearLayout(this).apply {
            gravity=Gravity.CENTER_VERTICAL
            minimumHeight=dp(20)
            addView(icon(activity,drawable,Loft.INK,18),LinearLayout.LayoutParams(dp(18),dp(18)).apply {marginEnd=dp(8)})
            addView(text(title,14,Loft.INK).apply {
                isAccessibilityHeading=true
                typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL)
            },LinearLayout.LayoutParams(0,-2,1f))
            trailing?.let {addView(it,LinearLayout.LayoutParams(-2,-2).apply {marginStart=dp(8)})}
        }
        fun legend(color:Int,label:TextView)=LinearLayout(this).apply {
            gravity=Gravity.CENTER_VERTICAL
            addView(View(this@with).apply {background=surface(activity,color,2)},
                LinearLayout.LayoutParams(dp(12),dp(3)).apply {marginEnd=dp(6)})
            addView(label)
        }
        val session=smallLabel("").apply {
            tag="dashboard-session-time"
            visibility=View.GONE
        }
        val week=WeekChart(activity,uploadColor).apply {tag="dashboard-traffic-week-chart"}
        val weekEmpty=text("Данных за неделю пока нет",14,Loft.MUTED).apply {gravity=Gravity.CENTER}
        val weekTotal=text("",14,Loft.INK).apply {
            typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL)
        }
        page.addView(card().apply {
            tag="dashboard-traffic-week"
            addView(chartHeader(R.drawable.melodico_stats,"Неделя",weekTotal),space(0,8))
            addView(weekEmpty,LinearLayout.LayoutParams(-1,dp(120)))
            addView(week,LinearLayout.LayoutParams(-1,dp(128)))
        },space(0,12))
        val panel=card().apply {tag="dashboard-traffic-data"}
        val download=smallLabel("Загрузка")
        val upload=smallLabel("Отдача")
        val total=text("Всего 0 Б",14,Loft.INK).apply {
            typeface=android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL)
        }
        val chart=RateChart(activity,uploadColor).apply {tag="dashboard-traffic-rate"}
        val empty=text("Подключитесь, чтобы увидеть график",14,Loft.MUTED).apply {gravity=Gravity.CENTER}
        val peak=smallLabel("Пик 0 Б/с")
        panel.addView(chartHeader(R.drawable.melodico_download,"Трафик",total),space(0,8))
        panel.addView(LinearLayout(this).apply {
            addView(legend(Loft.ACCENT,download),LinearLayout.LayoutParams(-2,-2).apply {marginEnd=dp(16)})
            addView(legend(uploadColor,upload),LinearLayout.LayoutParams(-2,-2))
        },space(0,8))
        panel.addView(empty,LinearLayout.LayoutParams(-1,dp(160)))
        panel.addView(chart,LinearLayout.LayoutParams(-1,dp(160)))
        panel.addView(LinearLayout(this).apply {
            addView(smallLabel("Последние 15 мин"),LinearLayout.LayoutParams(0,-2,1f))
            addView(peak)
        },space(8,0))
        panel.addView(session,space(8,0))
        page.addView(panel,space(0,12))
        val missing=text("",14,Loft.MUTED).apply {gravity=Gravity.CENTER;tag="dashboard-http-loss-state"}
        val percentage=text("—",14,Loft.MUTED).apply {tag="dashboard-http-loss-percent"}
        val lossChart=LossChart(activity).apply {tag="dashboard-http-loss-chart"}
        val lossCard=object:LinearLayout(this) {
            var onForegroundChanged: (()->Unit)?=null
            var onDetached: (()->Unit)?=null
            override fun onAttachedToWindow(){
                super.onAttachedToWindow()
                onForegroundChanged?.invoke()
            }
            override fun onWindowFocusChanged(hasWindowFocus:Boolean) {
                super.onWindowFocusChanged(hasWindowFocus)
                onForegroundChanged?.invoke()
            }
            override fun onWindowVisibilityChanged(visibility:Int) {
                super.onWindowVisibilityChanged(visibility)
                onForegroundChanged?.invoke()
            }
            override fun onVisibilityChanged(changedView:View,visibility:Int) {
                super.onVisibilityChanged(changedView,visibility)
                onForegroundChanged?.invoke()
            }
            override fun onDetachedFromWindow() {
                onDetached?.invoke()
                super.onDetachedFromWindow()
            }
        }.apply {
            tag="dashboard-http-loss"
            orientation=LinearLayout.VERTICAL
            setPadding(dp(16),dp(16),dp(16),dp(16))
            background=cardSurface(activity)
            addView(chartHeader(R.drawable.melodico_scan_delete,"Потери запросов",percentage),space(0,8))
            addView(missing,LinearLayout.LayoutParams(-1,dp(72)))
            addView(lossChart,LinearLayout.LayoutParams(-1,dp(72)))
            addView(smallLabel("Доля неудачных HTTPS-проверок за 15 минут"),space(8,0))
        }
        page.addView(lossCard,space(0,12))
        lateinit var drawLink:()->Unit
        val link=StatisticsLinkProbe(lossCard,statisticsLinkHistory){drawLink()}
        drawLink={
            val connected=ConnectionPresentation.connected(McrfVpnService.status)
            val samples=link.observations
            val loss=LinkProbeHistory.percent(samples)
            percentage.text=if(samples.isEmpty())"—"else "$loss%"
            percentage.setTextColor(if(loss>0)Loft.ERROR else Loft.MUTED)
            missing.visibility=if(samples.isEmpty())View.VISIBLE else View.GONE
            lossChart.visibility=if(samples.isEmpty())View.GONE else View.VISIBLE
            lossChart.submit(samples)
            val ready=McrfVpnService.statisticsRoute()!=null
            missing.text=when {
                !connected->"Подключитесь, чтобы увидеть график"
                !ready||!link.supported->"Путь подключения недоступен для проверки"
                else->"Собираем результаты…"
            }
        }
        if(!preview) {
            lossCard.onForegroundChanged={link.sync();drawLink()}
            lossCard.onDetached=link::stop
        }
        if(includeLogPreview) {
            val logPreview=text("Читаем последние события…",13,Loft.MUTED).apply {
                tag="dashboard-log-preview"
                maxLines=6
                ellipsize=TextUtils.TruncateAt.END
            }
            page.addView(card().apply {
                addView(text("Логи ядра",19,Loft.INK).apply {isAccessibilityHeading=true},space(0,12))
                addView(logPreview,space(0,12))
                addView(button("Логи подключения",false).apply {
                    tag="dashboard-open-logs";setOnClickListener {navigate("Логи")}
                })
            },space(0,8))
            val context=applicationContext
            Thread({
                val entries=runCatching {
                    LogTimeline.build(LogEntries.read(ClientEvents.read(context)))
                        .asSequence().map {it.summary}
                        .filter {it.kind==LogEntries.Kind.ENGINE||it.kind==LogEntries.Kind.CONNECTION}
                        .take(3).map {it.message}.joinToString("\n")
                }
                runOnUiThread {
                    if(logPreview.isAttachedToWindow||preview)logPreview.text=entries.getOrElse {"Не удалось прочитать логи"}
                        .ifBlank {"Событий пока нет"}
                }
            },"mcrf-stats-log-preview").start()
        }
        val sessionClock=java.time.format.DateTimeFormatter.ofPattern("HH:mm",java.util.Locale.ROOT)
            .withZone(java.time.ZoneId.systemDefault())
        return@with {
            val value=TrafficState.current
            val connected=ConnectionPresentation.connected(McrfVpnService.status)
            val since=TrafficState.firstSampleAt
            session.visibility=if(since>0)View.VISIBLE else View.GONE
            if(session.visibility==View.VISIBLE) {
                val time=sessionClock.format(java.time.Instant.ofEpochMilli(since))
                session.text=if(connected)"Статистика с $time"else "Последний сеанс с $time"
            }
            val byDay=ServerUsage.recentDays(this)
            val sum=byDay.fold(ServerUsage.Totals()) {total,day->total+day.totals}
            val hasTotals=sum.bytes>0
            weekEmpty.text=if(byDay.isEmpty())"Учёт трафика выключен"else "Данных за неделю пока нет"
            weekTotal.visibility=if(hasTotals)View.VISIBLE else View.GONE
            if(hasTotals)weekTotal.text="Всего ${TrafficState.bytes(sum.bytes)}"
            week.visibility=if(hasTotals)View.VISIBLE else View.GONE
            weekEmpty.visibility=if(hasTotals)View.GONE else View.VISIBLE
            week.submit(byDay)
            download.text="Загрузка"+if(connected&&value.available)" ${TrafficState.bytes(value.download)}/с"else""
            upload.text="Отдача"+if(connected&&value.available)" ${TrafficState.bytes(value.upload)}/с"else""
            total.text=if(value.countersSupported)"Всего ${TrafficState.bytes(value.received+value.sent)}"else "—"
            val points=TrafficState.rateHistory()
            chart.visibility=if(points.size>=2)View.VISIBLE else View.GONE
            empty.visibility=if(points.size>=2)View.GONE else View.VISIBLE
            empty.text=when {
                !connected->"Подключитесь, чтобы увидеть график"
                !value.countersSupported->"Движок не передаёт счётчики трафика"
                else->"Собираем данные о трафике…"
            }
            peak.text="Пик ${TrafficState.bytes(points.maxOfOrNull {maxOf(it.downloaded,it.uploaded)}?:0L)}/с"
            chart.submit(points)
            if(!preview)link.sync()
            drawLink()
        }
    }

    private class LossChart(private val activity:MainActivity):View(activity) {
        private var samples=emptyList<LinkProbeHistory.Sample>()
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        fun submit(value:List<LinkProbeHistory.Sample>) {
            if(samples==value)return
            samples=value
            contentDescription="Успешных проверок: ${value.count {!it.missed}}. Неудачных: ${value.count {it.missed}}."
            invalidate()
        }
        override fun onDraw(canvas:Canvas) {
            if(samples.isEmpty())return
            val right=samples.last().at+7500
            val left=right-LinkProbeHistory.WINDOW_MS
            val baseline=height-activity.dp(2).toFloat()
            val bar=maxOf(activity.dp(2).toFloat(),width/110f)
            paint.color=Loft.LINE
            paint.strokeWidth=activity.dp(1).toFloat()
            canvas.drawLine(0f,baseline,width.toFloat(),baseline,paint)
            for(sample in samples) {
                if(sample.at<left)continue
                val x=(width*(sample.at-left).toDouble()/LinkProbeHistory.WINDOW_MS).toFloat()
                val top=if(sample.missed)activity.dp(4).toFloat() else baseline-activity.dp(4)
                paint.color=if(sample.missed)Loft.ERROR else Loft.MUTED
                canvas.drawRoundRect(x-bar/2,top,x+bar/2,baseline,bar/2,bar/2,paint)
            }
        }
    }

    private class WeekChart(private val activity:MainActivity,private val uploadColor:Int):View(activity) {
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        private val bar=Path()
        private var days=emptyList<ServerUsage.Period>()
        private val weekday=java.time.format.DateTimeFormatter.ofPattern("EE",java.util.Locale.forLanguageTag("ru"))
        fun submit(value:List<ServerUsage.Period>) {
            if(days==value)return
            days=value
            contentDescription=days.joinToString(". ") {
                "${it.start.format(weekday)}: загрузка ${TrafficState.bytes(it.totals.received)}, отдача ${TrafficState.bytes(it.totals.sent)}"
            }
            invalidate()
        }
        override fun onDraw(canvas:Canvas) {
            super.onDraw(canvas)
            if(days.isEmpty())return
            val baseline=(height-activity.dp(16)).toFloat()
            val slot=width.toFloat()/days.size
            val scale=days.maxOf {it.totals.received.toDouble()+it.totals.sent}.coerceAtLeast(1.0)
            paint.textSize=android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,11f,resources.displayMetrics)
            paint.typeface=AppTypography.active
            paint.textAlign=Paint.Align.CENTER
            for((index,day) in days.withIndex()) {
                val x=slot*(index+.5f)
                val down=(baseline*day.totals.received/scale).toFloat()
                val up=(baseline*day.totals.sent/scale).toFloat()
                val w=slot*.29f
                val gap=if(down>0f&&up>0f)activity.dp(1).toFloat() else 0f
                val radius=activity.dp(4).toFloat()
                fun segment(top:Float,bottom:Float,color:Int,roundTop:Float,roundBottom:Float) {
                    if(bottom<=top)return
                    paint.color=color
                    bar.rewind()
                    bar.addRoundRect(x-w,top,x+w,bottom,floatArrayOf(roundTop,roundTop,roundTop,roundTop,
                        roundBottom,roundBottom,roundBottom,roundBottom),Path.Direction.CW)
                    canvas.drawPath(bar,paint)
                }
                segment(baseline-down,baseline,Loft.ACCENT,if(up>0f)0f else radius,radius)
                segment(baseline-down-up,baseline-down-gap,uploadColor,radius,if(down>0f)0f else radius)
                paint.color=if(index==days.lastIndex)Loft.INK else Loft.MUTED
                canvas.drawText(day.start.format(weekday),x,(height-activity.dp(4)).toFloat(),paint)
            }
        }
    }

    private class RateChart(private val activity:MainActivity,private val uploadColor:Int):View(activity) {
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply {style=Paint.Style.STROKE;strokeCap=Paint.Cap.ROUND}
        private val download=Path()
        private val upload=Path()
        private val fill=Path()
        private val fillPaint=Paint(Paint.ANTI_ALIAS_FLAG)
        private var points=emptyList<TrafficState.RatePoint>()
        private val inset=activity.dp(8).toFloat()

        init {importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO}

        fun submit(samples:List<TrafficState.RatePoint>) {
            if(points==samples)return
            points=samples
            updatePaths()
            invalidate()
        }

        override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
            super.onSizeChanged(w,h,oldw,oldh)
            if(h>2*inset) {
                val accent=Loft.ACCENT and 0xffffff
                fillPaint.shader=LinearGradient(0f,inset,0f,h-inset,accent or (71 shl 24),
                    accent or (10 shl 24),Shader.TileMode.CLAMP)
            }
            updatePaths()
        }

        private fun updatePaths() {
            download.rewind();upload.rewind();fill.rewind()
            if(points.size<2||width<=2*inset||height<=2*inset)return
            val chartWidth=width-2*inset
            val chartHeight=height-2*inset
            val latest=points.last().at
            val maxRate=points.maxOf {maxOf(it.uploaded,it.downloaded)}
            val headroom=(maxRate*1.15).coerceAtLeast(1.0)
            val decade=10.0.pow(ceil(log10(headroom))-1)
            val scale=when {
                headroom<=decade->decade
                headroom<=2*decade->2*decade
                headroom<=5*decade->5*decade
                else->10*decade
            }
            fun x(index:Int):Float {
                val age=(latest-points[index].at).coerceIn(0L,TrafficState.RATE_WINDOW_MS)
                return inset+chartWidth*(1f-age.toFloat()/TrafficState.RATE_WINDOW_MS)
            }
            fun y(rate:Long)=inset+chartHeight*(1.0-rate/scale).toFloat()
            fun curve(path:Path,rate:(TrafficState.RatePoint)->Long) {
                val positions=FloatArray(points.size,::x)
                val values=FloatArray(points.size) { y(rate(points[it])) }
                val slopes=FloatArray(points.lastIndex) { index ->
                    val span=positions[index+1]-positions[index]
                    if(span>0f)(values[index+1]-values[index])/span else 0f
                }
                fun tangent(index:Int):Float {
                    if(index==0)return slopes.first()
                    if(index==values.lastIndex)return slopes.last()
                    val before=slopes[index-1];val after=slopes[index]
                    return if(before*after>0f)2f*before*after/(before+after) else 0f
                }
                path.moveTo(positions[0],values[0])
                for(index in 0 until points.lastIndex) {
                    val next=index+1
                    val startX=positions[index];val endX=positions[next]
                    val startY=values[index];val endY=values[next]
                    val low=minOf(startY,endY);val high=maxOf(startY,endY)
                    val step=(endX-startX)/3
                    path.cubicTo(startX+step,(startY+tangent(index)*step).coerceIn(low,high),
                        endX-step,(endY-tangent(next)*step).coerceIn(low,high),endX,endY)
                }
            }
            curve(download) {it.downloaded}
            curve(upload) {it.uploaded}
            fill.set(download)
            fill.lineTo(x(points.lastIndex),height-inset)
            fill.lineTo(x(0),height-inset)
            fill.close()
        }

        override fun onDraw(canvas:Canvas) {
            super.onDraw(canvas)
            if(download.isEmpty)return
            paint.strokeWidth=activity.dp(1).toFloat()
            paint.color=Loft.LINE
            paint.alpha=115
            for(line in 0..2) {
                val y=inset+(height-2*inset)*line/2
                canvas.drawLine(inset,y,width-inset,y,paint)
            }
            canvas.drawPath(fill,fillPaint)
            paint.strokeWidth=activity.dp(2).toFloat()
            paint.color=Loft.ACCENT
            canvas.drawPath(download,paint)
            paint.color=uploadColor
            canvas.drawPath(upload,paint)
        }
    }
}
