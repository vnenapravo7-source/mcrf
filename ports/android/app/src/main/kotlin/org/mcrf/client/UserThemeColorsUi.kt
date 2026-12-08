package org.mcrf.client

import android.graphics.drawable.GradientDrawable
import android.widget.LinearLayout

object UserThemeColorsUi {
    private fun connection(activity:MainActivity,onChanged:()->Unit):LinearLayout=with(activity) {
        AppearanceSettingsUi.block(this,"Оформление подключения","appearance-connection") {
            LinearLayout(this).apply {
                orientation=LinearLayout.VERTICAL
                if(!TvUi.enabled(this@with)){
                    if(!orbitEnabled())addView(ConnectionAppearanceUi.unifiedScreen(this@with,onChanged),space(0,8))
                    if(HomeUiTheme.concept==null)addView(ConnectionAppearanceUi.editor(this@with,onChanged),space(0,8))
                }
                if(!ConnectionIndicator.supported(HomeUiTheme.concept))return@apply
                val label="Индикатор подключения"
                addView(text(label,14,Loft.INK),space(0,4))
                addView(AppearanceSettingsUi.choiceButton(this@with,label,
                    ConnectionIndicator.selected(this@with).label,"appearance-connection-indicator") {
                    ConnectionIndicator.choose(this@with)
                },space(0,12))
                if(HomeUiTheme.concept==null&&!TvUi.enabled(this@with))addView(AppearanceMotion.settings(this@with))
            }
        }
    }

    private fun automatic(activity:MainActivity):LinearLayout=with(activity) {
        AppearanceSettingsUi.block(this,"Случайное оформление","appearance-random-card") {
            LinearLayout(this).apply {
                orientation=LinearLayout.VERTICAL
                addView(android.widget.Switch(this@with).apply {
                    text="Рандомное оформление каждый раз";tag="random-appearance-on-open"
                    tune(this)
                    isChecked=prefs.getBoolean(RandomAppearance.KEY,false)
                    setOnCheckedChangeListener {_,checked->prefs.edit().putBoolean(RandomAppearance.KEY,checked).apply()}
                },space(0,8))
                addView(button("Применить рандомное оформление",false).apply {
                    tag="random-appearance-now"
                    setOnClickListener {
                        if(!working())runAfterSuccess({applyRandom(this@with);""},false,Runnable {applyUserThemeColors()})
                    }
                })
            }
        }
    }
    private fun applyRandom(activity:MainActivity) {
        val keys=UserThemeColors.keys+listOf(PatternWallpaper.KEY,ConnectionAppearance.STYLE,ConnectionAppearance.EXIT,
            BottomNavigationStyle.KEY,BottomNavigationStyle.POSITION)
        val current=keys.associateWith {activity.prefs.getString(it,"").orEmpty()}.toMutableMap()
        for (scope in AppTypography.Scope.entries) current[scope.key]=AppTypography.selected(activity,scope)
        current[PatternWallpaper.KEY]=WallpaperCombinations.canonical(current[PatternWallpaper.KEY].orEmpty())
        current[ConnectionAppearance.STYLE]=ConnectionAppearanceUi.style(activity)
        current[ConnectionAppearance.EXIT]=ConnectionAppearance.exit(current[ConnectionAppearance.EXIT])
        current[BottomNavigationStyle.KEY]=BottomNavigationStyle.resolve(current[BottomNavigationStyle.KEY],current[BottomNavigationStyle.POSITION])
        val edit=activity.prefs.edit()
        for ((key,value) in RandomAppearance.changes(current,PatternWallpaper.choices.keys.filter {it!="none"},amoled=activity.orbitEnabled())) {
            if (key==AppearanceMotion.MATH||key==AppearanceMotion.MATH_BODY) edit.putBoolean(key,value.toBooleanStrict())
            else edit.putString(key,value)
        }
        check(edit.commit()) {"Не удалось сохранить случайное оформление."}
    }
    fun randomizeForeground(activity:MainActivity):Boolean {
        if(TvUi.enabled(activity)||activity.dashboardLayout()||HomeUiTheme.mode(activity.prefs).family.concept!=null)return false
        if(!RandomAppearance.foreground.enter(activity.prefs.getBoolean(RandomAppearance.KEY,false)))return false
        applyRandom(activity)
        return true
    }
    fun configure(activity:android.content.Context) {
        val preferences=activity.getSharedPreferences("MainActivity",android.content.Context.MODE_PRIVATE)
        AppearanceSettings.removeRetiredPreferences(preferences)
        fun choice(first:String,second:String)=runCatching {UserThemeColors.choice(preferences.getString(first,null),preferences.getString(second,null))}.getOrNull()
        HomeUiTheme.configure(choice(UserThemeColors.keys[0],UserThemeColors.keys[1]),choice(UserThemeColors.keys[2],UserThemeColors.keys[3]))
        PatternWallpaper.configure(activity,preferences.getString(PatternWallpaper.KEY,"none").orEmpty())
    }
    fun view(activity:MainActivity,onUnifiedChanged:()->Unit={activity.render()}):LinearLayout=with(activity) {
        val tv=TvUi.enabled(activity)
        val expressive=dashboardLayout()
        val classic2=HomeUiTheme.concept!=null
        LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL;tag="appearance-settings"
            if(!tv){
                val theme=AppearanceSettingsUi.theme(this@with)
                val mode=card().apply {
                    tag="appearance-mode-card"
                    addView(AppearanceSettingsUi.interfaceMode(this@with,onUnifiedChanged))
                }
                if(expressive) {
                    addView(ExpressiveSettingsGroup(this@with,"expressive-theme-settings").apply {
                        addRow(theme)
                        addRow(SettingsUiNodes(this@with).actionRow("Цвета темы","Светлая и тёмная темы", "arrow","Цвета темы") {
                            if(!working())expressiveColors(this@with)
                        }.apply {tag="theme-colors-settings"})
                        addRow(mode)
                        updateRows()
                    },space(0,16))
                    addView(AppearanceSettingsUi.expressiveWallpaper(this@with),space(0,16))
                    addView(AppearanceSettingsUi.expressiveNavigation(this@with),space(0,16))
                }else {
                    addView(theme,space(0,12))
                    addView(mode,space(0,12))
                }
            }
            if(tv&&!TvUi.detected(activity))addView(card().apply {
                tag="appearance-mode-card"
                addView(AppearanceSettingsUi.interfaceMode(this@with,onUnifiedChanged))
            },space(0,12))
            if(!expressive)addView(connection(this@with,onUnifiedChanged),space(0,12))
            if(!tv&&!expressive){
                addView(AppearanceSettingsUi.block(this@with,"Навигация","appearance-navigation") {
                    AppearanceSettingsUi.navigation(this@with)
                },space(0,12))
                if(!classic2)addView(automatic(this@with),space(0,12))
                addView(card().apply {
                    addView(android.widget.Switch(this@with).apply {
                        text="Анимация запуска Swarm";tag="cold-launch-swarm"
                        tune(this)
                        isChecked=prefs.getBoolean(ColdLaunchSwarm.KEY,false)
                        setOnCheckedChangeListener {_,enabled->prefs.edit().putBoolean(ColdLaunchSwarm.KEY,enabled).apply()}
                    })
                    addView(text("При каждом холодном запуске приложения. Возврат из фона не повторяет анимацию; системное отключение анимаций учитывается.",12,Loft.MUTED))
                },space(0,12))
            }
            addView(card().apply {
                tag="appearance-fonts"
                fun fontRow(scope:AppTypography.Scope,title:String,tagName:String,glitchKey:String){
                    val choices=(AppTypography.choices(this@with,scope)+mapOf(AppTypography.CUSTOM to "Свой файл TTF/OTF…")).entries.toList()
                    val selected=choices.indexOfFirst {it.key==AppTypography.selected(this@with,scope)}.coerceAtLeast(0)
                    val custom=choices[selected].key==AppTypography.CUSTOM
                    fun importFont(){
                        startActivityForResult(android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(android.content.Intent.CATEGORY_OPENABLE).setType("*/*"),
                            scope.request)
                    }
                    addView(text(title,14,Loft.INK).apply {isAccessibilityHeading=true},space(0,6))
                    addView(button(if(custom)"Свой шрифт" else choices[selected].value,false).apply {
                        tag=tagName
                        contentDescription="$title. ${choices[selected].value}"
                        setOnClickListener {
                            DropdownPopup.show(this@with,this,title,choices.map {DropdownPopup.Item(it.value)},selected) {index->
                                val key=choices[index].key
                                if(key==AppTypography.CUSTOM&&!AppTypography.hasFile(this@with,scope,key))importFont() else {
                                    prefs.edit().putString(scope.key,key).apply()
                                    applyUserThemeColors()
                                }
                            }
                        }
                    },space(0,8))
                    if(custom)addView(button("Заменить файл…",false).apply {
                        setOnClickListener {importFont()}
                    },space(0,8))
                    if(!tv)addView(android.widget.Switch(this@with).apply {
                        tag=glitchKey
                        text="Glitch effect"
                        isChecked=prefs.getBoolean(glitchKey,false)
                        tune(this)
                        setOnCheckedChangeListener {_,enabled->
                            prefs.edit().putBoolean(glitchKey,enabled).apply()
                            render()
                        }
                    },space(0,0))
                }
                fontRow(AppTypography.Scope.INTERFACE,"Шрифт интерфейса","appearance-interface-font",AppearanceMotion.MATH_BODY)
                divider(this,4,12)
                fontRow(AppTypography.Scope.DISPLAY,"Шрифт акцентов","appearance-display-font",AppearanceMotion.MATH)
                val sample=text("VPN подключён · 42 мс",14,Loft.MUTED).apply {
                    tag="display-font-sample"
                    contentDescription="Образец шрифта. VPN подключён. 42 миллисекунды"
                }
                if(!tv){
                    fun speedText(percent:Int)=String.format(java.util.Locale.getDefault(),"Скорость Glitch · %.1f×",percent/100.0)
                    val current=GlitchAnimationSpeed.normalized(prefs.getInt(GlitchAnimationSpeed.KEY,GlitchAnimationSpeed.DEFAULT))
                    val speedLabel=text(speedText(current),14,Loft.INK).apply {labelFor=android.view.View.generateViewId()}
                    addView(speedLabel,space(0,4))
                    addView(android.widget.SeekBar(this@with).apply {
                        id=speedLabel.labelFor;tag="appearance-glitch-speed"
                        min=0;max=(GlitchAnimationSpeed.MAX-GlitchAnimationSpeed.MIN)/10
                        progress=(current-GlitchAnimationSpeed.MIN)/10
                        minimumHeight=dp(48);contentDescription="Скорость Glitch для шрифта интерфейса и акцентов"
                        progressTintList=android.content.res.ColorStateList.valueOf(Loft.ACCENT)
                        thumbTintList=android.content.res.ColorStateList.valueOf(Loft.ACCENT)
                        setOnSeekBarChangeListener(object:android.widget.SeekBar.OnSeekBarChangeListener {
                            override fun onStartTrackingTouch(bar:android.widget.SeekBar)=Unit
                            override fun onProgressChanged(bar:android.widget.SeekBar,value:Int,fromUser:Boolean){
                                val percent=GlitchAnimationSpeed.MIN+value*10
                                speedLabel.text=speedText(percent)
                                if(fromUser)prefs.edit().putInt(GlitchAnimationSpeed.KEY,percent).apply()
                            }
                            override fun onStopTrackingTouch(bar:android.widget.SeekBar){
                                if(prefs.getBoolean(AppearanceMotion.MATH,false)||prefs.getBoolean(AppearanceMotion.MATH_BODY,false))MathTextMotion.bind(sample)
                            }
                        })
                    },space(0,4))
                    addView(text("0,5× — медленнее · 2× — быстрее. Для обоих эффектов.",11,Loft.MUTED),space(0,8))
                }
                addView(sample,space(0,0))
            },space(0,12))
            if(!tv)addView(UsageFeaturesUi.settings(this@with,"Отображение функционала"),space(0,12))
            if(!tv)addView(AppearanceSettingsUi.block(this@with,"Настройки бокового меню","appearance-edge") {EdgePanelAppearance.view(this@with)},space(0,12))
            if(!tv&&!expressive&&!orbitEnabled()&&!classic2)addView(colorsAndWallpaper(this@with) {applyUserThemeColors()},space(0,12))
            if(!tv&&canEditInterface())addView(SettingsUiNodes(this@with).actionRow("Конструктор интерфейса","Порядок и видимость элементов","arrow","Открыть конструктор интерфейса"){
                openInterfaceConstructor()
            }.apply {tag="open-layout-constructor"},space(0,12))
        }
    }

    private fun expressiveColors(activity:MainActivity)=with(activity) {
        val body=EditorLayout.body(this)
        val dialog=ThemedDialogBuilder(this).setTitle("Цвета темы")
            .setView(CompactUi.scroll(this,body)).setNegativeButton("Готово",null).create()
        listOf(Loft.dark,!Loft.dark).forEach {dark->
            val palette=DashboardUi.palette(this,dark,customColors=false)
            val keys=DashboardUi.themeColorKeys(dark)
            val defaults=listOf(palette.accent,palette.selected)
            val labels=listOf("Акцент", "Дополнительный")
            body.addView(text(if(dark)"Тёмная тема"else"Светлая тема",16,Loft.INK).apply {
                isAccessibilityHeading=true
            },space(0,8))
            body.addView(LinearLayout(this).apply {
                keys.forEachIndexed {index,key->
                    val saved=runCatching {UserThemeColors.parse(prefs.getString(key,"").orEmpty())}.getOrDefault(defaults[index])
                    addView(ColorButton(this@with,labels[index]).apply {
                        tag=key
                        value=UserThemeColors.hex(saved)
                        text=labels[index]
                        setOnClickListener {
                            DashboardUi.selectionFeedback(this)
                            UserColorPicker.show(this@with,value) {chosen->
                                if(chosen!=value){
                                    prefs.edit().putString(key,chosen).apply()
                                    value=chosen
                                    applyUserThemeColors()
                                }
                            }
                        }
                    },LinearLayout.LayoutParams(0,dp(56),1f).apply {if(index==0)marginEnd=dp(8)})
                }
            },space(0,12))
        }
        val keys=DashboardUi.themeColorKeys(true)+DashboardUi.themeColorKeys(false)
        if(keys.any {!prefs.getString(it,"").isNullOrBlank()})body.addView(button("Системные цвета",false).apply {
            tag="theme-colors-reset"
            setOnClickListener {
                val edit=prefs.edit()
                keys.forEach(edit::remove)
                edit.apply()
                dialog.dismiss()
                applyUserThemeColors()
            }
        })
        dialog.show()
    }
    private fun colorsAndWallpaper(activity:MainActivity,onApplied:()->Unit):LinearLayout=with(activity) {
        fun save(key:String,value:String) {
            if(prefs.getString(key,null)==value)return
            prefs.edit().putString(key,value).apply()
            onApplied()
        }
        card().apply {
            tag="theme-colors-settings"
            addView(text("Фоновый узор",18,Loft.INK),space(0,8))
            val openedWallpaper=WallpaperCombinations.canonical(prefs.getString(PatternWallpaper.KEY,"none").orEmpty())
            val wallpaper=picker(PatternWallpaper.choices.values.toTypedArray(),PatternWallpaper.choices.keys.indexOf(openedWallpaper).coerceAtLeast(0))
            var previousWallpaper=wallpaper.selectedItemPosition
            wallpaper.tag="manual-wallpaper"
            wallpaper.onItemSelectedListener=selectedListener {position->
                if(position!=previousWallpaper) {
                    if(working())wallpaper.setSelection(previousWallpaper)
                    else {previousWallpaper=position;save(PatternWallpaper.KEY,PatternWallpaper.choices.keys.elementAt(position))}
                }
            }
            addView(wallpaper,space(0,8))
            addView(text("Два цвета оформления",18,Loft.INK),space(0,8))
            addView(text("Первый — акценты и начало градиента, второй — его конец и подсветка. Отдельно для каждой темы. Яркость кнопок подстраивается для читаемости.",12,Loft.MUTED),space(0,16))
            fun pair(title:String,keys:List<String>,defaults:List<String>) {
                divider(this,0,12);addView(text(title,16,Loft.INK),space(0,8))
                val row=LinearLayout(this@with)
                keys.forEachIndexed {index,key->
                    val control=ColorButton(this@with,if(index==0)"Первый цвет"else"Второй цвет").apply {
                        tag=key;value=prefs.getString(key,"").orEmpty().ifBlank {defaults[index]}
                        setOnClickListener {if(!working())UserColorPicker.show(this@with,value){chosen->save(key,chosen)}}
                    }
                    row.addView(control,LinearLayout.LayoutParams(0,dp(56),1f).apply {if(index==0)rightMargin=dp(4)else leftMargin=dp(4)})
                }
                addView(row,space(0,12))
            }
            fun night()=pair("Тёмная тема"+(if(Loft.dark)" · текущая"else""),UserThemeColors.keys.take(2),listOf("#B8A3D2","#373040"))
            fun day()=pair("Светлая тема"+(if(!Loft.dark)" · текущая"else""),UserThemeColors.keys.drop(2),listOf("#006467","#CFE5DD"))
            if(Loft.dark){night();day()}else{day();night()}
            divider(this,0,12)
            addView(button("Стандартные цвета",false).apply {tag="theme-colors-reset";setOnClickListener {
                if(UserThemeColors.keys.none {prefs.contains(it)}){toast("Уже используются стандартные цвета");return@setOnClickListener}
                if(!working())this@with.runAfterSuccess({
                    val edit=prefs.edit();UserThemeColors.keys.forEach(edit::remove)
                    check(edit.commit()){"Не удалось восстановить цвета."};""
                },false,Runnable(onApplied))
            }},space(0,0))
        }
    }
    class ColorButton(private val activity:MainActivity,private val label:String):android.widget.Button(activity){
        var value:String="#000000"
            set(value){
                val color=UserThemeColors.parse(value);field=UserThemeColors.hex(color)
                contentDescription="$label · $field"
                background=GradientDrawable().apply {setColor(color);cornerRadius=activity.dp(14).toFloat();setStroke(activity.dp(1),Loft.LINE)}
                setTextColor(if(UserThemeColors.contrast(color,android.graphics.Color.BLACK)>UserThemeColors.contrast(color,android.graphics.Color.WHITE))android.graphics.Color.BLACK else android.graphics.Color.WHITE)
            }
        init {backgroundTintList=null;stateListAnimator=null;elevation=0f;text="";contentDescription=label;isAllCaps=false;minHeight=activity.dp(56);minimumHeight=activity.dp(56);setPadding(0,0,0,0)}
    }
}
